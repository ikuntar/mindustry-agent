#!/usr/bin/env node
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";

import { MockGameAdapter } from "./adapters/MockGameAdapter.js";
import { ProbeMcpProxy } from "./adapters/ProbeMcpProxy.js";
import { createMcpServer, createProxyMcpServer } from "./server.js";

const adapterMode = (process.env.MINDUSTRY_AI_ADAPTER ?? "mock").toLowerCase();
const useProxy = adapterMode === "probe" || Boolean(process.env.MINDUSTRY_SESSION_URL);
const transport = new StdioServerTransport();

if (useProxy) {
  const proxy = new ProbeMcpProxy({
    host: process.env.PROBE_HOST,
    port: process.env.PROBE_PORT ? Number(process.env.PROBE_PORT) : undefined,
  });
  const server = createProxyMcpServer(proxy);
  await server.connect(transport);

  const shutdown = async (): Promise<void> => {
    try {
      await server.close();
    } finally {
      await proxy.close();
      process.exit(0);
    }
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
} else {
  const adapter = new MockGameAdapter({ autoTick: true });
  const server = createMcpServer(adapter);
  await server.connect(transport);

  const shutdown = async (): Promise<void> => {
    try {
      await server.close();
    } finally {
      await adapter.close();
      process.exit(0);
    }
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
}
