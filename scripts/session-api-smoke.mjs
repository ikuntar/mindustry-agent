import fs from "node:fs";
import net from "node:net";

const discoveryPath = "/tmp/mindustry-agent-probe/bridge-info.json";
const info = JSON.parse(fs.readFileSync(discoveryPath, "utf8"));
const base = `http://127.0.0.1:${info.sessionPort}`;
const headers = { "content-type": "application/json" };

async function call(path, options = {}) {
  const response = await fetch(base + path, options);
  const text = await response.text();
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    body = text;
  }
  return { status: response.status, body, headers: Object.fromEntries(response.headers.entries()) };
}

function assert(cond, msg) {
  if (!cond) {
    console.error("FAIL:", msg);
    process.exit(1);
  }
}

async function rawProbe(payload) {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ host: "127.0.0.1", port: info.port });
    let buffer = "";
    const timer = setTimeout(() => {
      socket.destroy();
      reject(new Error("raw probe timeout"));
    }, 3000);
    socket.on("connect", () => {
      socket.write(JSON.stringify({ id: 9001, token: info.token, ...payload }) + "\n");
    });
    socket.on("data", (chunk) => {
      buffer += chunk.toString("utf8");
      const newline = buffer.indexOf("\n");
      if (newline < 0) return;
      clearTimeout(timer);
      const line = buffer.slice(0, newline);
      socket.end();
      resolve(JSON.parse(line));
    });
    socket.on("error", reject);
  });
}

const bootstrap = info.sessionBootstrapToken;
const bootstrapHeaders = { ...headers, authorization: `Bearer ${bootstrap}` };

const bootstrapGuide = await call("/guide", { headers: bootstrapHeaders });
const bootstrapTools = await call("/tools", { headers: bootstrapHeaders });
assert(bootstrapGuide.status === 200 && bootstrapTools.status === 200, "bootstrap read failed");

const first = await call("/session", { method: "POST", headers: bootstrapHeaders });
console.log("session", first.status, Boolean(first.body?.sessionToken), first.body?.guideVersion);
assert(first.status === 200 && Boolean(first.body?.sessionToken), "POST /session failed");
assert(first.body.guideFallback === false && first.body.guideVersion === 3, "guide metadata mismatch");

const second = await call("/session", { method: "POST", headers: bootstrapHeaders });
console.log("reused bootstrap", second.status);
assert(second.status === 401, "reused bootstrap must return 401");

const auth = { ...headers, authorization: `Bearer ${first.body.sessionToken}` };
const dataAuth = { ...headers, authorization: `Bearer ${first.body.dataToken}` };

const health = await call("/health", { headers: auth });
assert(health.status === 200 && typeof health.body?.tick === "number", "/health failed");

const index = await call("/", { headers: auth });
assert(index.status === 200 && index.body?.apiVersion === 2, "/ index apiVersion must be 2");
assert(index.body.data?.includes("/data/buildings/latest"), "/ index missing /data/buildings/latest");
assert(index.body.data?.includes("/data/units/latest"), "/ index missing /data/units/latest");
assert(index.body.data?.includes("/data/content"), "/ index missing /data/content");

const tools = await call("/tools", { headers: auth });
const expectedTools = [
  "get_context", "get_capabilities", "get_content", "get_wave_info", "get_tech_tree",
  "get_events", "get_map_summary", "find_resources", "list_buildings", "get_tiles",
  "get_tile", "scan_entities", "get_unit", "get_config_schema", "get_flow", "get_action_status",
  "move_to", "attack", "follow", "mine", "build_plan", "deconstruct", "repair",
  "stop_action", "build_queue", "transfer_items", "configure", "research",
  "command_units", "unit_ability", "control", "set_game_paused",
];
const toolNames = new Set((tools.body?.tools ?? []).map((t) => t.name));
const missing = expectedTools.filter((n) => !toolNames.has(n));
console.log("tools", tools.status, tools.body?.apiVersion, tools.body?.tools?.length, "missing", missing.join(",") || "none");
assert(tools.status === 200 && tools.body?.tools?.length === 32 && missing.length === 0, "expected exact 32 v2 tools");

for (const oldName of ["get_spawns", "get_area", "query_area", "get_action_result", "pause", "resume", "get_queue", "list_unit_types"]) {
  const denied = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: oldName }) });
  assert(denied.status === 403 && denied.body?.code === "forbidden" && denied.body?.category === "rule", `old tool ${oldName} should return 403 forbidden`);
}
console.log("legacy names rejected 403 OK");

// Tiered get_context
const ctxSummary = await call("/context?detail=summary", { headers: auth });
assert(ctxSummary.status === 200 && ctxSummary.body.detail === "summary", "context summary failed");
assert("players" in ctxSummary.body && "unitCap" in ctxSummary.body && "unitCountsByType" in ctxSummary.body && "enemyCores" in ctxSummary.body, "context summary missing new fields");
assert(!("logic" in ctxSummary.body) && !("units" in ctxSummary.body) && !("threats" in ctxSummary.body) && !("rules" in ctxSummary.body), "context summary leaked full fields");
if (ctxSummary.body.power?.length) {
  assert("producedPerSecond" in ctxSummary.body.power[0] && !("buildings" in ctxSummary.body.power[0]), "summary power should be per-second without buildings[]");
}
const ctxFull = await call("/context?detail=full", { headers: auth });
assert(ctxFull.status === 200 && ctxFull.body.detail === "full" && "logic" in ctxFull.body && "rules" in ctxFull.body && Array.isArray(ctxFull.body.rules?.researched), "context full missing fields");
console.log("context tiered", ctxSummary.body.bytes, "vs", ctxFull.body.bytes);

// New read endpoints
const waveInfo = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_wave_info", count: 5, includeRawGroups: true }) });
assert(waveInfo.status === 200 && Array.isArray(waveInfo.body.spawns) && Array.isArray(waveInfo.body.upcomingWaves) && waveInfo.body.upcomingWaves.length === 5 && Array.isArray(waveInfo.body.rawGroups), "get_wave_info failed");
console.log("wave info", waveInfo.body.spawns.length, "spawns,", waveInfo.body.upcomingWaves.length, "waves");

const resources = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "find_resources", maxClusters: 10 }) });
assert(resources.status === 200 && Array.isArray(resources.body.presentOres) && Array.isArray(resources.body.clusters), "find_resources failed");
console.log("find_resources ores:", resources.body.presentOres.join(","), "clusters:", resources.body.clusters.length);

const buildings = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "list_buildings", team: "ally", limit: 20 }) });
assert(buildings.status === 200 && Array.isArray(buildings.body.buildings) && buildings.body.total >= 1 && buildings.body.byBlock, "list_buildings failed");
console.log("list_buildings", buildings.body.total, "total");

const core = ctxSummary.body.cores?.[0];
assert(Boolean(core), "missing ally core");
const cx = Math.floor(core.x);
const cy = Math.floor(core.y);

// get_tiles formats: tiles, dense, grid
const tilesFmt = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_tiles", x: cx, y: cy, radius: 4, format: "tiles", maxTiles: 5 }) });
assert(tilesFmt.status === 200 && tilesFmt.body.tiles?.length === 5 && tilesFmt.body.coverage?.next, "get_tiles tiles pagination failed");
const tilesPage2 = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_tiles", x: cx, y: cy, radius: 4, format: "tiles", maxTiles: 5, cursor: tilesFmt.body.coverage.next }) });
assert(tilesPage2.status === 200 && tilesPage2.body.tiles?.length > 0, "get_tiles cursor failed");
const denseFmt = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_tiles", x: cx, y: cy, radius: 4, format: "dense" }) });
assert(denseFmt.status === 200 && denseFmt.body.format === "dense" && Array.isArray(denseFmt.body.rows) && denseFmt.body.dicts?.blocks, "get_tiles dense failed");
const gridFmt = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_tiles", x: cx, y: cy, radius: 4, format: "grid" }) });
assert(gridFmt.status === 200 && gridFmt.body.format === "grid" && Array.isArray(gridFmt.body.grid) && gridFmt.body.legend, "get_tiles grid failed");
console.log("get_tiles formats OK (tiles/dense/grid)");

// Content enrichment checks
const combGen = await call("/content?type=blocks&query=combustion-generator&limit=1", { headers: auth });
assert(combGen.status === 200 && combGen.body.blocks?.[0]?.parameters?.inputs?.some((i) => i.kind === "flammable_item"), "combustion-generator missing flammable_item consumer");
const lancer = await call("/content?type=blocks&query=lancer&limit=1", { headers: auth });
assert(lancer.status === 200 && lancer.body.blocks?.[0]?.parameters?.turret?.ammoTypes?.some((a) => a.energy === "power" && a.damage > 0), "lancer missing energy shootType damage");
const drill = await call("/content?type=blocks&query=mechanical-drill&limit=1", { headers: auth });
assert(drill.status === 200 && drill.body.blocks?.[0]?.parameters?.drillSpeeds?.length > 0, "mechanical-drill missing drillSpeeds");
const contentRole = await call("/content?type=blocks&role=turret&offset=0&limit=5", { headers: auth });
assert(contentRole.status === 200 && contentRole.body.blocks?.length > 0 && "nextOffset" in contentRole.body, "content role/offset failed");
console.log("content enrichments OK");

// Dynamic get_config_schema
const invSorter = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_config_schema", block: "inverted-sorter" }) });
assert(invSorter.status === 200 && invSorter.body.configurable === true, "inverted-sorter must be configurable");
const proc = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_config_schema", block: "micro-processor" }) });
assert(proc.status === 200 && proc.body.configurable === true && proc.body.fields?.some((f) => f.key === "code") && proc.body.fields?.some((f) => f.key === "links"), "micro-processor schema missing code/links");
console.log("config schemas OK");

// Queue, flow, scan_entities, get_unit, get_tile
const queue = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "build_queue", action: "get" }) });
assert(queue.status === 200 && typeof queue.body.paused === "boolean" && queue.body.async === false, "build_queue get failed");
const flow = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_flow", target: "team", window: 5 }) });
assert(flow.status === 200 && flow.body.items, "get_flow failed");
const scan = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "scan_entities", x: cx, y: cy, radius: 100 }) });
assert(scan.status === 200 && scan.body.radius === 32 && scan.body.truncated?.radius === true, "scan_entities cap failed");
const unit = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_unit", unitId: ctxSummary.body.assistant.id }) });
assert(unit.status === 200 && Array.isArray(unit.body.statuses), "get_unit missing statuses");
const tile = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_tile", x: cx, y: cy, block: "conveyor", rotation: 0 }) });
assert(tile.status === 200 && tile.body.floorAttributes && "canPlace" in tile.body, "get_tile missing floorAttributes/canPlace");
const badPlan = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "build_plan", placements: [{ block: "conveyor", x: -1, y: -1 }] }) });
assert(badPlan.status === 200 && badPlan.body.status === "failed" && badPlan.body.data?.results?.[0]?.error?.category === "input", "build_plan bad placement error missing category");
console.log("queue/flow/scan/unit/tile/badPlan OK");

// Async move_to + get_action_status + timeoutTicks
const moved = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "move_to", x: Number(ctxSummary.body.assistant.x) + 3, y: Number(ctxSummary.body.assistant.y), waitMs: 3000 }) });
assert(moved.status === 200 && moved.body.async === true && moved.body.opId && moved.body.status === "done", `move_to waitMs failed: ${JSON.stringify(moved.body)}`);
const statusList = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_action_status", limit: 5 }) });
assert(statusList.status === 200 && Array.isArray(statusList.body.actions) && statusList.body.actions.length >= 1, "get_action_status log failed");
const timeoutMove = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "move_to", x: Number(ctxSummary.body.assistant.x) + 25, y: Number(ctxSummary.body.assistant.y), timeoutTicks: 1, waitMs: 2000 }) });
assert(timeoutMove.status === 200 && timeoutMove.body.status === "failed" && timeoutMove.body.data?.code === "timeout", "timeout move failed");
console.log("move_to/waitMs/timeout OK");

// set_game_paused & pause gate
const paused = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "set_game_paused", paused: true }) });
assert(paused.status === 200 && paused.body.paused === true, "set_game_paused true failed");
const blocked = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "move_to", x: cx + 1, y: cy }) });
assert(blocked.status === 400 && blocked.body.code === "game_paused" && blocked.body.retryable === true, "pause gate failed");
const queueWhilePaused = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "build_queue", action: "get" }) });
assert(queueWhilePaused.status === 200, "build_queue get should be allowed while paused");
const resumed = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "set_game_paused", paused: false }) });
assert(resumed.status === 200 && resumed.body.paused === false, "set_game_paused false failed");
console.log("set_game_paused & pause gate OK");

// events/wait + get_events waitMs
const since = Number(ctxSummary.body.eventsSince ?? 0);
const waitPromise = call(`/events/wait?since=${since}&timeoutMs=3000&types=test`, { headers: auth });
await new Promise((r) => setTimeout(r, 100));
await rawProbe({ op: "emit_event", type: "test", data: { source: "smoke" } });
const waited = await waitPromise;
assert(waited.status === 200 && waited.body.events?.length >= 1 && waited.body.timedOut === false, "events/wait failed");

// Map summary + raw-v3 / raw-v1 data plane + new /data endpoints
const mapSummary = await call("/actions", { method: "POST", headers: auth, body: JSON.stringify({ kind: "get_map_summary", format: "raw-v3", refresh: true }) });
assert(mapSummary.status === 200 && mapSummary.body.format === "raw-v3" && mapSummary.body.schema?.floorMeta && mapSummary.body.schema?.blockMeta && mapSummary.body.endpoints?.buildings, "get_map_summary failed");

const mapV3 = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: dataAuth });
const mapV3Bytes = Buffer.from(await mapV3.arrayBuffer());
assert(mapV3.status === 200 && mapV3Bytes.subarray(0, 4).toString("ascii") === "MND3", "data map raw-v3 failed");
const mapV3Etag = mapV3.headers.get("etag");
const map304 = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: { ...dataAuth, "if-none-match": mapV3Etag } });
assert(map304.status === 304, "data map ETag 304 failed");
const range = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: { ...dataAuth, range: "bytes=0-15" } });
assert(range.status === 206 && (await range.arrayBuffer()).byteLength === 16, "data map Range 206 failed");
const mapV1 = await fetch(`${base}/data/map/latest?format=raw-v1`, { headers: dataAuth });
assert(mapV1.status === 200 && Buffer.from(await mapV1.arrayBuffer()).subarray(0, 4).toString("ascii") === "MND1", "data map raw-v1 compat failed");
const sessionDataDenied = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: auth });
assert(sessionDataDenied.status === 401, "session token must not read /data");

const buildingsData = await fetch(`${base}/data/buildings/latest`, { headers: dataAuth });
assert(buildingsData.status === 200 && (await buildingsData.text()).trim().length > 0, "/data/buildings/latest failed");
const unitsData = await fetch(`${base}/data/units/latest`, { headers: dataAuth });
assert(unitsData.status === 200 && (await unitsData.text()).trim().length > 0, "/data/units/latest failed");
const contentData = await fetch(`${base}/data/content`, { headers: dataAuth });
assert(contentData.status === 200 && Array.isArray((await contentData.json()).blocks), "/data/content failed");

// Token rotation
const refreshed = await call("/session/data-token", { method: "POST", headers: auth, body: "{}" });
assert(refreshed.status === 200 && Boolean(refreshed.body.dataToken), "data-token rotation failed");
const oldData = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: dataAuth });
assert(oldData.status === 401, "old data token should return 401");
const freshData = await fetch(`${base}/data/map/latest?format=raw-v3`, { headers: { authorization: `Bearer ${refreshed.body.dataToken}` } });
assert(freshData.status === 200, "rotated data token should return 200");

console.log("SESSION API V2 SMOKE PASS");
