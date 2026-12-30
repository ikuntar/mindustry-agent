import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const childEnv = Object.fromEntries(
  Object.entries(process.env).filter((entry): entry is [string, string] => entry[1] !== undefined),
);

const transport = new StdioClientTransport({
  command: process.execPath,
  args: ["dist/src/index.js"],
  cwd: process.cwd(),
  env: childEnv,
  stderr: "inherit",
});

const client = new Client({ name: "mindustry-writer-harness", version: "0.2.0" });

function parse(result: unknown): { data: any; isError: boolean } {
  const r = result as { content?: { type: string; text?: string }[]; isError?: boolean };
  const text = (r.content ?? []).find((item) => item.type === "text")?.text ?? "";
  return { data: JSON.parse(text), isError: Boolean(r.isError) };
}

async function main(): Promise<void> {
  await client.connect(transport);
  const context = parse(await client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
  if (context.isError) throw new Error(`get_context failed: ${JSON.stringify(context.data)}`);
  const assistant = context.data.assistant;
  const move = parse(
    await client.callTool({
      name: "move_to",
      arguments: { x: assistant.x + 3, y: assistant.y, arriveRadius: 1, waitMs: 3000 },
    }),
  );
  if (move.isError) throw new Error(`move_to failed: ${JSON.stringify(move.data)}`);
  const result = parse(
    await client.callTool({
      name: "get_action_status",
      arguments: { opId: move.data.opId, waitMs: 3000 },
    }),
  );
  console.log(
    JSON.stringify({
      ok: !result.isError && (result.data.status === "done" || result.data.status === "running"),
      map: context.data.map,
      opId: move.data.opId,
      status: result.data.status,
    }),
  );
  if (result.isError || (result.data.status !== "done" && result.data.status !== "running")) process.exitCode = 1;
}

main()
  .catch((error) => {
    console.error(error);
    process.exitCode = 1;
  })
  .finally(async () => {
    await client.close();
  });
