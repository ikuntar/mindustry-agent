import fs from "node:fs";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";

const info = JSON.parse(fs.readFileSync("/tmp/mindustry-agent-probe/bridge-info.json", "utf8"));
const base = `http://127.0.0.1:${info.sessionPort}`;

async function openSession(): Promise<string> {
  const response = await fetch(base + "/session", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      authorization: `Bearer ${info.sessionBootstrapToken}`,
    },
  });
  if (response.status !== 200) throw new Error(`session ${response.status}`);
  return ((await response.json()) as { sessionToken: string }).sessionToken;
}

const token = await openSession();
const transport = new StreamableHTTPClientTransport(new URL(base + "/mcp"), {
  requestInit: { headers: { authorization: `Bearer ${token}` } },
});
const client = new Client({ name: "mindustry-sdk-smoke", version: "0.2.0" });

try {
  await client.connect(transport);
  const tools = await client.listTools();
  console.log("sdk tools", tools.tools.length);
  if (tools.tools.length !== 32) process.exitCode = 1;

  const resources = await client.listResources();
  console.log("sdk resources", resources.resources.length);
  if (resources.resources.length !== 4) process.exitCode = 1;

  const quickstart = await client.readResource({ uri: "mindustry://guide/quickstart" });
  const firstContent = quickstart.contents?.[0];
  const guideText = firstContent && "text" in firstContent ? firstContent.text : undefined;
  console.log("sdk quickstart", typeof guideText === "string" && guideText.startsWith("# Mindustry Agent Quickstart"));
  if (typeof guideText !== "string" || !guideText.startsWith("# Mindustry Agent Quickstart")) process.exitCode = 1;

  const prompts = await client.listPrompts();
  console.log("sdk prompts", prompts.prompts.length);
  if (prompts.prompts.length !== 3) process.exitCode = 1;

  const prompt = await client.getPrompt({ name: "defend-core" });
  const promptMessage = prompt.messages?.[0];
  const promptText = promptMessage && "content" in promptMessage && promptMessage.content.type === "text"
    ? promptMessage.content.text
    : undefined;
  console.log("sdk prompt text", typeof promptText === "string" && promptText.includes("Defend the team core"));
  if (typeof promptText !== "string" || !promptText.includes("Defend the team core")) process.exitCode = 1;

  const context = (await client.callTool({
    name: "get_context",
    arguments: { detail: "summary" },
  })) as { content?: Array<{ type: string; text?: string }>; isError?: boolean };
  const text = context.content?.find((item) => item.type === "text")?.text ?? "";
  const parsed = JSON.parse(text) as { map?: string; assistant?: { x: number; y: number } };
  console.log("sdk context", parsed.map, parsed.assistant?.x, parsed.assistant?.y);

  const caps = (await client.callTool({
    name: "get_capabilities",
    arguments: {},
  })) as { content?: Array<{ type: string; text?: string }>; isError?: boolean };
  console.log("sdk capabilities", !caps.isError);
  if (caps.isError) process.exitCode = 1;

  const move = (await client.callTool({
    name: "move_to",
    arguments: { x: Number(parsed.assistant?.x ?? 0) + 3, y: Number(parsed.assistant?.y ?? 0), waitMs: 3000 },
  })) as { content?: Array<{ type: string; text?: string }>; isError?: boolean };
  const moveText = move.content?.find((item) => item.type === "text")?.text ?? "";
  const moveData = JSON.parse(moveText) as { opId?: string; status?: string; async?: boolean };
  console.log("sdk move", moveData.opId, moveData.status, moveData.async);
  if (!moveData.opId || moveData.async !== true) process.exitCode = 1;
} finally {
  await client.close();
}
