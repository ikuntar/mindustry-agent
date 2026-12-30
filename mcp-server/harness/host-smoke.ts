import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const root = new URL("../..", import.meta.url).pathname;
const childEnv = {
  ...Object.fromEntries(
    Object.entries(process.env).filter((entry): entry is [string, string] => entry[1] !== undefined),
  ),
  MINDUSTRY_AI_ADAPTER: process.env.MINDUSTRY_AI_ADAPTER ?? "mock",
};

function parse(result: unknown): { data: any; isError: boolean } {
  const r = result as { content?: { type: string; text?: string }[]; isError?: boolean };
  const text = (r.content ?? []).find((item) => item.type === "text")?.text;
  if (!text) throw new Error("tool result has no text content");
  return { data: JSON.parse(text), isError: Boolean(r.isError) };
}

const transport = new StdioClientTransport({
  command: `${root}/scripts/mindustry-mcp`,
  cwd: root,
  env: childEnv,
  stderr: "inherit",
});
const client = new Client({ name: "mindustry-host-smoke", version: "0.2.0" });

try {
  await client.connect(transport);
  const listed = await client.listTools();
  if (listed.tools.length !== 32) throw new Error(`expected 32 tools, got ${listed.tools.length}`);
  const context = parse(await client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
  if (context.isError) throw new Error(`get_context failed: ${JSON.stringify(context.data)}`);
  const assistant = context.data?.assistant;
  const target = assistant ? { x: Number(assistant.x) + 3, y: Number(assistant.y), waitMs: 3000 } : { x: 24, y: 20, waitMs: 3000 };
  const moved = parse(await client.callTool({ name: "move_to", arguments: target }));
  if (moved.isError) throw new Error(`move_to failed: ${JSON.stringify(moved.data)}`);
  let finalStatus = moved.data?.status;
  if (finalStatus === "running" || finalStatus === "queued") {
    const polled = parse(
      await client.callTool({ name: "get_action_status", arguments: { opId: moved.data.opId, waitMs: 3000 } }),
    );
    finalStatus = polled.data?.status;
  }
  if (finalStatus !== "done") throw new Error(`move did not finish: ${JSON.stringify({ moved, finalStatus })}`);
  console.log(JSON.stringify({
    ok: true,
    tools: listed.tools.length,
    adapter: childEnv.MINDUSTRY_AI_ADAPTER,
    moveStatus: finalStatus,
  }));
} finally {
  await client.close();
}
