#!/usr/bin/env node
import fs from "node:fs";

const read = (path) => fs.readFileSync(path, "utf8");
const guide = read("docs/GAME-GUIDE.md");
const contract = read("docs/API-DATA-CONTRACT.md");
const session = read("docs/SESSION-API.md");
const protocol = read("docs/MCP-PROTOCOL.md");
const harness = read("docs/HARNESS-INTEGRATION.md");
const readme = read("README.md");
const readmeZh = read("README.zh-CN.md");
const mcpReadme = read("mcp-server/README.md");
const mcpReadmeZh = read("mcp-server/README.zh-CN.md");
const registry = read("probe-mod/src/ai/probe/OpRegistry.java");

const expectedTools = [
  // Read (16)
  "get_context",
  "get_capabilities",
  "get_content",
  "get_wave_info",
  "get_tech_tree",
  "get_events",
  "get_map_summary",
  "find_resources",
  "list_buildings",
  "get_tiles",
  "get_tile",
  "scan_entities",
  "get_unit",
  "get_config_schema",
  "get_flow",
  "get_action_status",
  // Async write (7)
  "move_to",
  "attack",
  "follow",
  "mine",
  "build_plan",
  "deconstruct",
  "repair",
  // Sync write (9)
  "stop_action",
  "build_queue",
  "transfer_items",
  "configure",
  "research",
  "command_units",
  "unit_ability",
  "control",
  "set_game_paused",
];

const checks = [];
function check(ok, message) {
  checks.push({ ok: Boolean(ok), message });
}

const toolNames = [...registry.matchAll(/addTool\("([^"]+)"/g)].map((m) => m[1]);
check(toolNames.length === 32, `OpRegistry exposes exactly 32 tools (found ${toolNames.length})`);
check(
  JSON.stringify(toolNames) === JSON.stringify(expectedTools),
  "OpRegistry tool names exactly match the 32-tool v2 contract (no legacy aliases)",
);
for (const name of expectedTools) {
  check(session.includes(name), `SESSION-API lists tool ${name}`);
}

// Guide and field contract checks
check(guide.includes("## 目录"), "GAME-GUIDE has a table of contents");
check(guide.includes("/docs/API-DATA-CONTRACT.md"), "GAME-GUIDE points to the field contract");
for (const endpoint of ["/context", "/tools", "/content", "/actions", "/data"]) {
  check(guide.includes(endpoint), `GAME-GUIDE mentions ${endpoint}`);
}
check(
  guide.includes("data.results") && guide.includes("opId"),
  "GAME-GUIDE describes build_plan initial results/opId",
);
check(
  expectedTools.every((name) => guide.includes(name)),
  "GAME-GUIDE quickref lists all 32 v2 tools",
);
check(
  guide.includes("raw-v3") && guide.includes("MND3") && guide.includes("floorMeta"),
  "GAME-GUIDE documents raw-v3/MND3/floorMeta",
);
check(guide.includes("tile") && guide.includes("每秒") && guide.includes("绝对 tile"), "GAME-GUIDE documents unified tile / per-second / absolute-tile units");

check(contract.includes("counts") && contract.includes("truncated"), "API contract documents content counts/truncation");
check(contract.includes("manifest.schema.blocks"), "API contract documents block_id mapping");
check(contract.includes("configure") && contract.includes('{"item":"copper"}'), "API contract documents configure write shape");
check(
  contract.includes("enemy_core_build_radius") && contract.includes("spawnZone"),
  "API contract documents spawn protection fields",
);
check(
  contract.includes("raw-v3") && contract.includes("MND3") && contract.includes("MNC3") &&
    contract.includes("floorMeta") && contract.includes("blockMeta") && contract.includes("?refresh=1"),
  "API contract documents raw-v3 map format and refresh",
);
check(
  contract.includes("/data/buildings/latest") &&
    contract.includes("/data/units/latest") &&
    contract.includes("/data/content"),
  "API contract documents new /data entity/content endpoints",
);
check(
  contract.includes("category") && contract.includes("retryable") && contract.includes("ErrorCatalog"),
  "API contract documents unified error catalog fields",
);

// SESSION-API v2 feature checks
check(session.includes("guideVersion") && session.includes("guideTopics"), "SESSION-API documents guide version/topics");
check(session.includes("ETag") && session.includes("HEAD"), "SESSION-API documents control-plane cache/HEAD behavior");
check(!/Accept-Ranges: bytes/.test(session) || session.includes("不再声明"), "SESSION-API does not falsely promise control-plane ranges");
check(
  session.includes("initialize.instructions") && /1\.5\s*KB/.test(session),
  "SESSION-API documents concise initialize.instructions (<1.5 KB)",
);
for (const uri of [
  "mindustry://guide/quickstart",
  "mindustry://guide/mechanics",
  "mindustry://guide/logic",
  "mindustry://docs/data-contract",
]) {
  check(session.includes(uri), `SESSION-API documents resource ${uri}`);
}
check(session.includes("DELETE /mcp"), "SESSION-API documents DELETE /mcp");
check(
  session.includes("2025-03-26") && session.includes("2024-11-05"),
  "SESSION-API documents MCP protocol negotiation versions",
);
check(session.includes("annotations"), "SESSION-API documents MCP tool annotations");
check(session.includes("idempotencyKey"), "SESSION-API documents write-only idempotencyKey");
check(
  session.includes("ErrorCatalog") && session.includes("category") && session.includes("retryable"),
  "SESSION-API documents unified ErrorCatalog error response",
);
check(
  /async["']?\s*:\s*true/.test(session) && /async["']?\s*:\s*false/.test(session),
  "SESSION-API documents async:true and async:false write contracts",
);
check(
  session.includes("raw-v3") &&
    session.includes("MND3") &&
    session.includes("MNC3") &&
    session.includes("rotation") &&
    session.includes("floorMeta") &&
    session.includes("blockMeta") &&
    session.includes("?refresh=1"),
  "SESSION-API documents raw-v3 7-layer map format and refresh",
);
check(
  session.includes("/data/buildings/latest") &&
    session.includes("/data/units/latest") &&
    session.includes("/data/content"),
  "SESSION-API documents /data buildings/units/content endpoints",
);
check(
  session.includes("绝对 tile") && session.includes("/s") && session.includes("tile"),
  "SESSION-API documents unified tile/per-second/absolute-tile conventions",
);
check(
  session.includes("不保留旧工具名别名") && session.includes("get_spawns") && session.includes("get_wave_info"),
  "SESSION-API documents clean-break migration from legacy tool names",
);
check(
  session.includes("MockGameAdapter") && session.includes("mcp-server") && session.includes("薄"),
  "SESSION-API documents thin mcp-server proxy and MockGameAdapter",
);

// Protocol and integration docs
check(
  expectedTools.every((name) => protocol.includes(name)) && protocol.includes("DELETE /mcp"),
  "MCP-PROTOCOL lists all 32 v2 tools and DELETE /mcp",
);
check(
  protocol.includes("ProbeMcpProxy") && protocol.includes("raw-v3") &&
    protocol.includes("/data/buildings/latest"),
  "MCP-PROTOCOL documents thin proxy and data plane",
);
check(
  harness.includes("32") && harness.includes("薄 stdio 代理") && harness.includes("get_action_status"),
  "HARNESS-INTEGRATION documents 32 tools, thin proxy, get_action_status",
);
for (const [name, text] of [
  ["README.md", readme],
  ["README.zh-CN.md", readmeZh],
  ["mcp-server/README.md", mcpReadme],
  ["mcp-server/README.zh-CN.md", mcpReadmeZh],
]) {
  check(
    text.includes("32") && text.includes("raw-v3") && text.includes("/data/buildings/latest"),
    `${name} documents 32 tools, raw-v3 and new /data endpoints`,
  );
}

for (const item of checks) {
  console.log(`${item.ok ? "PASS" : "FAIL"} ${item.message}`);
}
if (checks.some((item) => !item.ok)) process.exit(1);
console.log(`DOC PASS (${checks.length} checks, ${toolNames.length} tools)`);
