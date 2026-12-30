import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";

import { structuredError } from "../errors.js";
import { GameError } from "../types.js";

interface ProbeResponse {
  id?: number;
  ok: boolean;
  data?: any;
  error?: { code?: string; message?: string; category?: string; retryable?: boolean; hint?: string; detail?: unknown };
}

interface Pending {
  resolve: (value: any) => void;
  reject: (error: Error) => void;
  timer: NodeJS.Timeout;
}

export interface McpToolDef {
  name: string;
  description?: string;
  inputSchema: Record<string, unknown>;
  annotations?: {
    readOnlyHint?: boolean;
    destructiveHint?: boolean;
    idempotentHint?: boolean;
    openWorldHint?: boolean;
  };
}

export interface McpResourceDef {
  uri: string;
  name: string;
  description?: string;
  mimeType?: string;
}

export interface McpPromptDef {
  name: string;
  description?: string;
  arguments?: Array<{ name: string; description?: string; required?: boolean }>;
}

export interface McpMeta {
  protocolVersion: string;
  serverInfo: { name: string; version: string };
  instructions: string;
  tools: McpToolDef[];
  resources: McpResourceDef[];
  prompts: McpPromptDef[];
}

export interface ProbeMcpProxyOptions {
  host?: string;
  port?: number;
  timeoutMs?: number;
  token?: string;
  heartbeatMs?: number;
  sessionUrl?: string;
  sessionToken?: string;
  bootstrapToken?: string;
}

/**
 * Thin lossless proxy from Node stdio MCP to probe-mod.
 *
 * - If `sessionUrl` is set (HTTP mode), forwards directly to `POST /mcp`
 *   (and `DELETE /mcp` on close).
 * - Otherwise (default raw-socket mode), discovers the local probe TCP port,
 *   performs `hello` (+ optional writer lease + heartbeat + reconnect), and
 *   forwards `mcp_meta`, `mcp_call`, `mcp_read_resource`, and `mcp_get_prompt`
 *   verbatim without re-mapping or dropping fields.
 */
export class ProbeMcpProxy {
  private readonly host: string;
  private readonly port: number;
  private readonly timeoutMs: number;
  private readonly token?: string;
  private readonly heartbeatMs: number;
  private readonly sessionUrl?: string;
  private sessionToken?: string;
  private readonly bootstrapToken?: string;
  private mcpSessionId?: string;
  private socket?: net.Socket;
  private buffer = "";
  private nextId = 1;
  private handshaken = false;
  private writerToken?: string;
  private writerExpires = 0;
  private heartbeat?: NodeJS.Timeout;
  private pending = new Map<number, Pending>();

  constructor(options: ProbeMcpProxyOptions = {}) {
    let discovery: { port?: number; token?: string } | undefined;
    try {
      const discoveryPath =
        process.env.PROBE_DISCOVERY ?? path.join(os.tmpdir(), "mindustry-agent-probe", "bridge-info.json");
      discovery = JSON.parse(fs.readFileSync(discoveryPath, "utf8"));
    } catch {
      discovery = undefined;
    }
    this.host = options.host ?? process.env.PROBE_HOST ?? "127.0.0.1";
    this.port = options.port ?? Number(process.env.PROBE_PORT ?? discovery?.port ?? 46500);
    this.timeoutMs = options.timeoutMs ?? Number(process.env.PROBE_TIMEOUT_MS ?? 16000);
    this.token = options.token ?? process.env.PROBE_TOKEN ?? discovery?.token;
    this.heartbeatMs = options.heartbeatMs ?? Number(process.env.PROBE_HEARTBEAT_MS ?? 15000);
    this.sessionUrl = options.sessionUrl ?? process.env.MINDUSTRY_SESSION_URL;
    this.sessionToken = options.sessionToken ?? process.env.MINDUSTRY_SESSION_TOKEN;
    this.bootstrapToken = options.bootstrapToken ?? process.env.MINDUSTRY_BOOTSTRAP_TOKEN;
  }

  private get httpMode(): boolean {
    return Boolean(this.sessionUrl);
  }

  // ---------------------------------------------------------------- HTTP mode

  private async ensureHttpSession(): Promise<string> {
    if (this.sessionToken) return this.sessionToken;
    if (!this.sessionUrl || !this.bootstrapToken) {
      throw new GameError("unauthorized", "MINDUSTRY_SESSION_TOKEN or MINDUSTRY_BOOTSTRAP_TOKEN is required");
    }
    const resp = await fetch(`${this.sessionUrl.replace(/\/$/, "")}/session`, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        authorization: `Bearer ${this.bootstrapToken}`,
      },
      body: "{}",
    });
    if (!resp.ok) {
      throw new GameError("unauthorized", `Failed to open session: HTTP ${resp.status}`);
    }
    const body = (await resp.json()) as { sessionToken?: string };
    if (!body.sessionToken) throw new GameError("unauthorized", "Missing sessionToken in /session response");
    this.sessionToken = body.sessionToken;
    return this.sessionToken;
  }

  private async httpRpc(method: string, params?: Record<string, unknown>): Promise<any> {
    const token = await this.ensureHttpSession();
    const url = `${this.sessionUrl!.replace(/\/$/, "")}/mcp`;
    const headers: Record<string, string> = {
      "content-type": "application/json",
      authorization: `Bearer ${token}`,
    };
    if (this.mcpSessionId) headers["mcp-session-id"] = this.mcpSessionId;
    const resp = await fetch(url, {
      method: "POST",
      headers,
      body: JSON.stringify({ jsonrpc: "2.0", id: this.nextId++, method, ...(params ? { params } : {}) }),
    });
    const sessionHeader = resp.headers.get("mcp-session-id");
    if (sessionHeader) this.mcpSessionId = sessionHeader;
    if (!resp.ok) {
      throw new GameError("probe_unavailable", `HTTP /mcp returned ${resp.status}`);
    }
    const json = (await resp.json()) as { result?: any; error?: { code?: number; message?: string; data?: any } };
    if (json.error) {
      throw new GameError(json.error.data?.code ?? "probe_error", json.error.message ?? "MCP error");
    }
    return json.result;
  }

  // ---------------------------------------------------------------- raw TCP mode

  private connect(): Promise<void> {
    if (this.socket && !this.socket.destroyed) return Promise.resolve();
    return new Promise((resolve, reject) => {
      const socket = net.createConnection({ host: this.host, port: this.port });
      const timer = setTimeout(() => {
        socket.destroy();
        reject(new GameError("probe_unavailable", `Timed out connecting to ${this.host}:${this.port}`));
      }, this.timeoutMs);

      socket.once("connect", () => {
        clearTimeout(timer);
        this.socket = socket;
        resolve();
      });
      socket.once("error", (error) => {
        clearTimeout(timer);
        reject(new GameError("probe_unavailable", `Probe connection failed: ${error.message}`));
      });
      socket.on("data", (chunk) => this.handleData(chunk));
      socket.on("close", () => {
        this.socket = undefined;
        this.handshaken = false;
        this.stopHeartbeat();
        this.rejectAll(new GameError("probe_closed", "Probe socket closed"));
      });
    });
  }

  private async connectWithRetry(): Promise<void> {
    let lastError: unknown;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        await this.connect();
        return;
      } catch (error) {
        lastError = error;
        await new Promise((resolve) => setTimeout(resolve, 100 * (attempt + 1)));
      }
    }
    throw lastError instanceof Error
      ? lastError
      : new GameError("probe_unavailable", "Probe connection failed");
  }

  private startHeartbeat(): void {
    this.stopHeartbeat();
    if (this.heartbeatMs <= 0) return;
    this.heartbeat = setInterval(() => {
      this.send("ping", {}).catch(() => {
        this.socket?.destroy();
      });
      if (this.writerToken) {
        this.send("renew_writer", { writerToken: this.writerToken, ttlMs: 30000 })
          .then((renewed) => {
            this.writerExpires = Number(renewed?.expires ?? this.writerExpires);
          })
          .catch(() => {
            // Surfaces on the next protected write.
          });
      }
    }, this.heartbeatMs);
    this.heartbeat.unref?.();
  }

  private stopHeartbeat(): void {
    if (this.heartbeat) {
      clearInterval(this.heartbeat);
      this.heartbeat = undefined;
    }
  }

  private handleData(chunk: Buffer): void {
    this.buffer += chunk.toString("utf8");
    let index: number;
    while ((index = this.buffer.indexOf("\n")) >= 0) {
      const line = this.buffer.slice(0, index).trim();
      this.buffer = this.buffer.slice(index + 1);
      if (!line) continue;
      let response: ProbeResponse;
      try {
        response = JSON.parse(line) as ProbeResponse;
      } catch {
        continue;
      }
      const id = response.id;
      if (id == null) continue;
      const pending = this.pending.get(id);
      if (!pending) continue;
      this.pending.delete(id);
      clearTimeout(pending.timer);
      if (!response.ok) {
        pending.reject(
          new GameError(response.error?.code ?? "probe_error", response.error?.message ?? "Probe request failed"),
        );
      } else {
        pending.resolve(response.data);
      }
    }
  }

  private rejectAll(error: Error): void {
    for (const [id, pending] of this.pending) {
      clearTimeout(pending.timer);
      pending.reject(error);
      this.pending.delete(id);
    }
  }

  async call(op: string, args: Record<string, unknown> = {}): Promise<any> {
    await this.connectWithRetry();
    if (!this.handshaken) {
      const hello = await this.send("hello", { token: this.token });
      if (Number(hello?.protocol ?? 0) !== 1) {
        this.socket?.destroy();
        throw new GameError("probe_incompatible", `Unsupported probe protocol: ${String(hello?.protocol)}`);
      }
      if (hello?.requireWriter) {
        const claimed = await this.send("claim_writer", {
          clientId: `mcp-${process.pid}-${Date.now()}`,
        });
        this.writerToken = String(claimed?.writerToken ?? "");
        this.writerExpires = Number(claimed?.expires ?? 0);
      }
      this.handshaken = true;
      this.startHeartbeat();
    }
    return await this.send(op, args);
  }

  private async send(op: string, args: Record<string, unknown> = {}): Promise<any> {
    const socket = this.socket;
    if (!socket || socket.destroyed) throw new GameError("probe_unavailable", "Probe socket is not connected");
    const id = this.nextId++;
    const payload = {
      id,
      op,
      ...args,
      ...(this.token ? { token: this.token } : {}),
      ...(this.writerToken ? { writerToken: this.writerToken } : {}),
    };
    return await new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new GameError("probe_timeout", `Probe request timed out: ${op}`));
      }, this.timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      socket.write(JSON.stringify(payload) + "\n");
    });
  }

  // ---------------------------------------------------------------- MCP proxy API

  async getMeta(): Promise<McpMeta> {
    if (this.httpMode) {
      const init = await this.httpRpc("initialize", {
        protocolVersion: "2025-03-26",
        capabilities: {},
        clientInfo: { name: "mindustry-agent-mcp-proxy", version: "0.8.0" },
      });
      const tools = await this.httpRpc("tools/list");
      const resources = await this.httpRpc("resources/list");
      const prompts = await this.httpRpc("prompts/list");
      return {
        protocolVersion: init.protocolVersion ?? "2025-03-26",
        serverInfo: init.serverInfo ?? { name: "mindustry-agent", version: "0.8.0" },
        instructions: init.instructions ?? "",
        tools: tools.tools ?? [],
        resources: resources.resources ?? [],
        prompts: prompts.prompts ?? [],
      };
    }
    return (await this.call("mcp_meta")) as McpMeta;
  }

  async callTool(name: string, args: Record<string, unknown> = {}): Promise<{ content: Array<{ type: "text"; text: string }>; isError: boolean }> {
    try {
      if (this.httpMode) {
        return await this.httpRpc("tools/call", { name, arguments: args });
      }
      return await this.call("mcp_call", { name, arguments: args });
    } catch (error) {
      const code = error instanceof GameError ? error.code : "internal_error";
      const message = error instanceof Error ? error.message : String(error);
      return {
        content: [{ type: "text", text: JSON.stringify(structuredError(code, message)) }],
        isError: true,
      };
    }
  }

  async readResource(uri: string): Promise<{ contents: Array<{ uri: string; mimeType?: string; text: string }> }> {
    if (this.httpMode) {
      return await this.httpRpc("resources/read", { uri });
    }
    return await this.call("mcp_read_resource", { uri });
  }

  async getPrompt(name: string): Promise<any> {
    if (this.httpMode) {
      return await this.httpRpc("prompts/get", { name });
    }
    return await this.call("mcp_get_prompt", { name });
  }

  async close(): Promise<void> {
    if (this.httpMode && this.sessionToken && this.mcpSessionId) {
      try {
        await fetch(`${this.sessionUrl!.replace(/\/$/, "")}/mcp`, {
          method: "DELETE",
          headers: {
            authorization: `Bearer ${this.sessionToken}`,
            "mcp-session-id": this.mcpSessionId,
          },
        });
      } catch {
        // Best-effort cleanup.
      }
      this.mcpSessionId = undefined;
    }
    if (this.writerToken) {
      try {
        await this.send("release_writer", { writerToken: this.writerToken });
      } catch {
        // Lease has a TTL; release is best effort.
      }
      this.writerToken = undefined;
    }
    this.stopHeartbeat();
    this.rejectAll(new GameError("probe_closed", "Probe proxy closed"));
    this.socket?.destroy();
    this.socket = undefined;
  }
}
