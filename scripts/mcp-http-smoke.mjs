import fs from "node:fs";

const info = JSON.parse(fs.readFileSync("/tmp/mindustry-agent-probe/bridge-info.json", "utf8"));
const base = `http://127.0.0.1:${info.sessionPort}`;
const headers = { "content-type": "application/json" };

function assert(cond, msg) {
  if (!cond) {
    console.error("FAIL:", msg);
    process.exit(1);
  }
}

async function post(path, body, token, extra = {}) {
  const response = await fetch(base + path, {
    method: "POST",
    headers: {
      ...headers,
      ...(token ? { authorization: `Bearer ${token}` } : {}),
      ...extra,
    },
    body: JSON.stringify(body),
  });
  const text = await response.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    json = text;
  }
  return { status: response.status, headers: response.headers, body: json };
}

const session = await post("/session", {}, info.sessionBootstrapToken);
assert(session.status === 200 && session.body?.sessionToken, `session ${session.status}`);
const token = session.body.sessionToken;

const init = await post("/mcp", {
  jsonrpc: "2.0",
  id: 1,
  method: "initialize",
  params: {
    protocolVersion: "2025-03-26",
    capabilities: {},
    clientInfo: { name: "mindustry-http-smoke", version: "0.2.0" },
  },
}, token);
assert(init.status === 200 && init.body.result, "initialize failed");
assert(init.body.result.protocolVersion === "2025-03-26", "protocol negotiation failed");
const instrBytes = Buffer.byteLength(init.body.result.instructions ?? "", "utf8");
console.log("initialize", init.status, init.body.result.protocolVersion, "instructionsBytes=", instrBytes);
assert(instrBytes > 0 && instrBytes < 2000, `instructions too large: ${instrBytes}`);
const sessionId = init.headers.get("mcp-session-id");
assert(Boolean(sessionId), "missing Mcp-Session-Id header");

const notice = await post("/mcp", { jsonrpc: "2.0", method: "notifications/initialized" }, token, {
  "mcp-session-id": sessionId,
});
assert(notice.status === 202, `initialized notification ${notice.status}`);

const listed = await post("/mcp", { jsonrpc: "2.0", id: 2, method: "tools/list" }, token, {
  "mcp-session-id": sessionId,
});
const tools = listed.body.result?.tools ?? [];
console.log("tools/list", listed.status, tools.length);
assert(listed.status === 200 && tools.length === 32, `expected 32 tools, got ${tools.length}`);
for (const t of tools) {
  assert(typeof t.annotations?.readOnlyHint === "boolean", `tool ${t.name} missing annotations.readOnlyHint`);
}

const resources = await post("/mcp", { jsonrpc: "2.0", id: 3, method: "resources/list" }, token, {
  "mcp-session-id": sessionId,
});
const resUris = (resources.body.result?.resources ?? []).map((r) => r.uri);
console.log("resources/list", resUris.join(", "));
assert(resUris.length === 4 && resUris.includes("mindustry://guide/quickstart") && resUris.includes("mindustry://docs/data-contract"), "expected 4 MCP resources");

const prompts = await post("/mcp", { jsonrpc: "2.0", id: 4, method: "prompts/list" }, token, {
  "mcp-session-id": sessionId,
});
assert((prompts.body.result?.prompts ?? []).length === 3, "expected 3 MCP prompts");

// Read tools previously missing from /mcp
for (const [name, args] of [
  ["get_context", { detail: "summary" }],
  ["get_capabilities", {}],
  ["get_content", { type: "items", limit: 3 }],
  ["get_events", { since: 0, limit: 5 }],
  ["get_map_summary", { format: "raw-v3" }],
]) {
  const res = await post("/mcp", { jsonrpc: "2.0", id: 10, method: "tools/call", params: { name, arguments: args } }, token, { "mcp-session-id": sessionId });
  assert(res.status === 200 && res.body.result?.isError === false, `tools/call ${name} failed: ${JSON.stringify(res.body)}`);
}
const ctxCall = await post("/mcp", { jsonrpc: "2.0", id: 11, method: "tools/call", params: { name: "get_context", arguments: { detail: "summary" } } }, token, { "mcp-session-id": sessionId });
const ctx = JSON.parse(ctxCall.body.result.content[0].text);

// Idempotency key on write tool
const idemKey = `smoke-move-${Date.now()}`;
const move1 = await post("/mcp", {
  jsonrpc: "2.0",
  id: 12,
  method: "tools/call",
  params: {
    name: "move_to",
    arguments: { x: Number(ctx.assistant.x) + 3, y: Number(ctx.assistant.y), idempotencyKey: idemKey, waitMs: 3000 },
  },
}, token, { "mcp-session-id": sessionId });
const m1 = JSON.parse(move1.body.result.content[0].text);
assert(move1.status === 200 && move1.body.result.isError === false && m1.opId && m1.async === true, `move1 failed: ${JSON.stringify(move1.body)}`);
const move2 = await post("/mcp", {
  jsonrpc: "2.0",
  id: 13,
  method: "tools/call",
  params: {
    name: "move_to",
    arguments: { x: Number(ctx.assistant.x) + 3, y: Number(ctx.assistant.y), idempotencyKey: idemKey, waitMs: 3000 },
  },
}, token, { "mcp-session-id": sessionId });
const m2 = JSON.parse(move2.body.result.content[0].text);
assert(m1.opId === m2.opId, `idempotencyKey returned different opIds: ${m1.opId} vs ${m2.opId}`);
console.log("move_to + idempotency OK:", m1.opId, m1.status);

const unknown = await post("/mcp", { jsonrpc: "2.0", id: 14, method: "does/not/exist" }, token, {
  "mcp-session-id": sessionId,
});
assert(unknown.status === 200 && unknown.body.error?.code === -32601, "unknown method should return -32601");

const del = await fetch(base + "/mcp", {
  method: "DELETE",
  headers: { authorization: `Bearer ${token}`, "mcp-session-id": sessionId },
});
assert(del.status === 204, `DELETE /mcp expected 204, got ${del.status}`);
console.log("MCP HTTP V2 SMOKE PASS");
