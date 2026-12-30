import { Server } from "@modelcontextprotocol/sdk/server/index.js";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import {
  CallToolRequestSchema,
  GetPromptRequestSchema,
  ListPromptsRequestSchema,
  ListResourcesRequestSchema,
  ListToolsRequestSchema,
  ReadResourceRequestSchema,
  type CallToolResult,
} from "@modelcontextprotocol/sdk/types.js";
import { z } from "zod";

import { ProbeMcpProxy } from "./adapters/ProbeMcpProxy.js";
import { classifyError, structuredError } from "./errors.js";
import { ConfigValue, GameAdapter, GameError } from "./types.js";

const detailSchema = z.enum(["summary", "normal", "full"]);
const contentSchema = z.enum(["all", "blocks", "units", "items", "liquids"]);
const commandSchema = z.enum([
  "move",
  "attack",
  "repair",
  "rebuild",
  "assist",
  "mine",
  "enterPayload",
  "loadUnits",
  "loadBlocks",
  "unloadPayload",
  "loopPayload",
]);
const stanceSchema = z.enum([
  "stop",
  "holdFire",
  "pursueTarget",
  "patrol",
  "ram",
  "boost",
  "holdPosition",
  "mineAuto",
]);

const configValueSchema = z.union([
  z.string(),
  z.number(),
  z.boolean(),
  z.null(),
  z.object({ item: z.string() }),
  z.object({ liquid: z.string() }),
  z.object({ block: z.string() }),
  z.object({ unit: z.string() }),
  z.object({ x: z.number(), y: z.number() }),
]);

const pointSchema = z.object({
  x: z.number().int().describe("tile x"),
  y: z.number().int().describe("tile y"),
});

const targetSchema = z.object({
  unitId: z.number().int().optional(),
  buildingId: z.number().int().optional(),
  x: z.number().describe("tile x").optional(),
  y: z.number().describe("tile y").optional(),
});

const placementSchema = z.object({
  block: z.string(),
  x: z.number().int().describe("tile x"),
  y: z.number().int().describe("tile y"),
  rotation: z.number().int().optional(),
  length: z.number().int().optional(),
  config: configValueSchema.optional(),
});

const MCP_INSTRUCTIONS = [
  "Mindustry co-op assistant MCP interface. You control the assistant unit/team (not the human player).",
  "Units: all coordinates, radii, distances, and weapon ranges are TILE units (1 tile = 8 internal px). Power, flow, and production rates are PER SECOND (/s). Rotation is counter-clockwise: 0=east, 1=north, 2=west, 3=south.",
  'Start: call get_context({detail:"summary"}) and get_capabilities. Use get_content for recipes/turrets/drills/floors, get_wave_info for spawns/upcoming waves, find_resources / list_buildings for map-wide queries, get_events for deltas (optional waitMs), and get_map_summary for the read-only /data plane.',
  "Actions: 7 long actions (move_to, attack, follow, mine, build_plan, deconstruct, repair) return {async:true, opId} and accept optional waitMs (0..5000); poll get_action_status until done/failed if still running. 9 instant actions (stop_action, build_queue, transfer_items, configure, research, command_units, unit_ability, control, set_game_paused) return {async:false} immediately.",
  "Write tools accept optional idempotencyKey. No default retreat, idle targeting, or auto-fire. Do not attack your own team.",
  "On-demand resources: mindustry://guide/quickstart, mindustry://guide/mechanics, mindustry://guide/logic, mindustry://docs/data-contract.",
].join("\n");

function getToolFilters(): { allowed: string[]; denied: string[]; writeLimit: number } {
  const allowed = (process.env.MCP_ALLOWED_TOOLS ?? "")
    .split(",")
    .map((name) => name.trim())
    .filter(Boolean);
  const denied = (process.env.MCP_DENIED_TOOLS ?? "")
    .split(",")
    .map((name) => name.trim())
    .filter(Boolean);
  const writeLimit = Number(process.env.MCP_WRITE_RATE_LIMIT ?? 0);
  return { allowed, denied, writeLimit };
}

function isToolEnabled(name: string, allowed: string[], denied: string[]): boolean {
  if (allowed.length && !allowed.includes(name)) return false;
  if (denied.includes(name)) return false;
  return true;
}

function textResult(value: unknown, isError = false): CallToolResult {
  return {
    content: [{ type: "text", text: JSON.stringify(value) }],
    isError,
  };
}

async function run<T>(fn: () => Promise<T>): Promise<CallToolResult> {
  try {
    return textResult(await fn(), false);
  } catch (error) {
    const code = error instanceof GameError ? error.code : "internal_error";
    const message = error instanceof Error ? error.message : String(error);
    const meta = classifyError(code);
    return textResult({ code, message, ...meta }, true);
  }
}

async function waitIfRequested(
  adapter: GameAdapter,
  result: { opId?: string; status?: string; async?: boolean },
  waitMs?: number,
): Promise<unknown> {
  const bounded = Math.max(0, Math.min(5000, waitMs ?? 0));
  if (bounded > 0 && result.opId && (result.status === "queued" || result.status === "running")) {
    const polled = await adapter.getActionResult(result.opId, bounded);
    return { async: true, ...polled };
  }
  return { async: true, ...result };
}

/**
 * Lossless stdio <-> Mod MCP proxy server (real-game path).
 */
export function createProxyMcpServer(proxy: ProbeMcpProxy): Server {
  const { allowed, denied, writeLimit } = getToolFilters();
  const writeTimes: number[] = [];
  let cachedReadOnly = new Map<string, boolean>();

  const server = new Server(
    { name: "mindustry-agent", version: "0.8.0" },
    {
      capabilities: {
        tools: {},
        resources: {},
        prompts: {},
      },
      instructions: MCP_INSTRUCTIONS,
    },
  );

  server.setRequestHandler(ListToolsRequestSchema, async () => {
    const meta = await proxy.getMeta();
    cachedReadOnly = new Map(meta.tools.map((t) => [t.name, t.annotations?.readOnlyHint === true]));
    const tools = meta.tools.filter((tool) => isToolEnabled(tool.name, allowed, denied));
    return { tools };
  });

  server.setRequestHandler(CallToolRequestSchema, async (request) => {
    const name = request.params.name;
    const args = (request.params.arguments ?? {}) as Record<string, unknown>;
    if (!isToolEnabled(name, allowed, denied)) {
      return textResult(structuredError("forbidden", `Tool is not allowed: ${name}`), true);
    }
    if (!cachedReadOnly.has(name)) {
      try {
        const meta = await proxy.getMeta();
        cachedReadOnly = new Map(meta.tools.map((t) => [t.name, t.annotations?.readOnlyHint === true]));
      } catch {
        // Proceed and let the mod enforce authorization/unknown-tool errors.
      }
    }
    if (writeLimit > 0 && cachedReadOnly.get(name) === false) {
      const now = Date.now();
      while (writeTimes.length && now - writeTimes[0] >= 1000) writeTimes.shift();
      if (writeTimes.length >= writeLimit) {
        return textResult(structuredError("rate_limited", "Too many write actions"), true);
      }
      writeTimes.push(now);
    }
    return await proxy.callTool(name, args);
  });

  server.setRequestHandler(ListResourcesRequestSchema, async () => {
    const meta = await proxy.getMeta();
    return { resources: meta.resources };
  });

  server.setRequestHandler(ReadResourceRequestSchema, async (request) => {
    return await proxy.readResource(request.params.uri);
  });

  server.setRequestHandler(ListPromptsRequestSchema, async () => {
    const meta = await proxy.getMeta();
    return { prompts: meta.prompts };
  });

  server.setRequestHandler(GetPromptRequestSchema, async (request) => {
    return await proxy.getPrompt(request.params.name);
  });

  return server;
}

const readOnly = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false } as const;
const asyncWrite = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false } as const;
const destructiveWrite = { readOnlyHint: false, destructiveHint: true, idempotentHint: false, openWorldHint: false } as const;
const syncWrite = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false } as const;
const syncIdempotentWrite = { readOnlyHint: false, destructiveHint: false, idempotentHint: true, openWorldHint: false } as const;

/**
 * Offline MockGameAdapter MCP server exposing the exact 32 v2 tools.
 */
export function createMcpServer(adapter: GameAdapter): McpServer {
  const server = new McpServer(
    { name: "mindustry-agent", version: "0.8.0" },
    {
      maxToolInputElements: 4096,
      instructions: MCP_INSTRUCTIONS,
    },
  );

  const idempotencyCache = new Map<string, CallToolResult>();
  const { allowed, denied, writeLimit } = getToolFilters();
  const writeTimes: number[] = [];
  const registerTool = server.registerTool.bind(server);

  (server as any).registerTool = (name: string, config: any, handler: any) => {
    if (!isToolEnabled(name, allowed, denied)) return;
    const isRead = config.annotations?.readOnlyHint === true;
    const inputSchema = isRead
      ? { ...(config.inputSchema ?? {}) }
      : { ...(config.inputSchema ?? {}), idempotencyKey: z.string().max(128).optional() };
    return (registerTool as any)(
      name,
      { ...config, inputSchema },
      async (args: any, extra: any) => {
        if (writeLimit > 0 && !isRead) {
          const now = Date.now();
          while (writeTimes.length && now - writeTimes[0] >= 1000) writeTimes.shift();
          if (writeTimes.length >= writeLimit) {
            return textResult(structuredError("rate_limited", "Too many write actions"), true);
          }
          writeTimes.push(now);
        }
        const key = !isRead && typeof args?.idempotencyKey === "string" ? args.idempotencyKey : "";
        if (!key) return handler(args, extra);
        const cacheKey = `${name}:${key}`;
        const cached = idempotencyCache.get(cacheKey);
        if (cached) return cached;
        const result = await handler(args, extra);
        if (!result?.isError) {
          idempotencyCache.set(cacheKey, result);
          if (idempotencyCache.size > 256) {
            idempotencyCache.delete(idempotencyCache.keys().next().value as string);
          }
        }
        return result;
      },
    );
  };

  // ============================================================ 16 Read tools

  server.registerTool(
    "get_context",
    {
      description: "Read game context (assistant, players, resources, unitCap, cores, enemyCores, power/s, wave, objectives, eventSummary). All coordinates/radii are tiles; power is per second.",
      inputSchema: {
        detail: detailSchema.optional(),
        radius: z.number().positive().optional(),
        since: z.number().int().nonnegative().optional(),
        includeEnemies: z.boolean().optional(),
        maxUnits: z.number().int().positive().max(64).optional(),
        maxBytes: z.number().int().nonnegative().max(65536).optional(),
      },
      annotations: readOnly,
    },
    async (args) => run(() => adapter.getContext(args)),
  );

  server.registerTool(
    "get_capabilities",
    {
      description: "Read the current assistant body capabilities: ranges (tiles), speed (tiles/s), capacities, weapons, commands.",
      inputSchema: {},
      annotations: readOnly,
    },
    async () => run(() => adapter.getCapabilities()),
  );

  server.registerTool(
    "get_content",
    {
      description: "Read the content registry for blocks, units, items, or liquids.",
      inputSchema: {
        type: contentSchema.optional(),
        query: z.string().max(64).optional(),
        role: z.string().max(64).optional(),
        unlockedOnly: z.boolean().optional(),
        offset: z.number().int().nonnegative().optional(),
        limit: z.number().int().nonnegative().max(2000).optional(),
      },
      annotations: readOnly,
    },
    async (args) => run(() => adapter.getContent(args.type, args.query, args.limit)),
  );

  server.registerTool(
    "get_wave_info",
    {
      description: "Read fixed wave spawn points, protection radii (tiles), and upcoming wave enemy compositions.",
      inputSchema: {
        fromWave: z.number().int().positive().optional(),
        count: z.number().int().positive().max(20).optional(),
        includeRawGroups: z.boolean().optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const ctx = await adapter.getContext({ detail: "summary" });
        const fromWave = args.fromWave ?? ctx.wave;
        const count = args.count ?? 5;
        return {
          currentWave: ctx.wave,
          waveTimer: true,
          waveSeconds: 30,
          spawns: [],
          dropZoneRadius: 15,
          enemyCoreBuildRadius: 40,
          polygonCoreProtection: false,
          upcomingWaves: Array.from({ length: count }, (_, idx) => ({
            wave: fromWave + idx,
            totalUnits: 0,
            hasAir: false,
            hasGround: false,
            hasGuardian: false,
            groups: [],
          })),
          ...(args.includeRawGroups ? { rawGroups: [] } : {}),
        };
      }),
  );

  server.registerTool(
    "get_tech_tree",
    {
      description: "Read a bounded branch or flat slice of the TechTree.",
      inputSchema: {
        content: z.string().optional(),
        flat: z.boolean().optional(),
        offset: z.number().int().nonnegative().optional(),
        limit: z.number().int().positive().max(500).optional(),
      },
      annotations: readOnly,
    },
    async () => run(async () => ({ nodes: [], count: 0, returned: 0, total: 0, offset: 0, nextOffset: -1, truncated: false })),
  );

  server.registerTool(
    "get_events",
    {
      description: "Read buffered game events after a sequence number. Supports optional waitMs and summary mode.",
      inputSchema: {
        since: z.number().int().nonnegative().optional(),
        limit: z.number().int().positive().max(200).optional(),
        summary: z.boolean().optional(),
        types: z.array(z.string()).max(32).optional(),
        waitMs: z.number().int().nonnegative().max(10000).optional(),
      },
      annotations: readOnly,
    },
    async (args) => run(() => adapter.getEvents(args.since ?? 0, args.limit ?? 50, args.summary ?? false, args.types)),
  );

  server.registerTool(
    "get_map_summary",
    {
      description: "Read the map DatasetRef, schema, and /data endpoint URLs without tile bytes.",
      inputSchema: {
        format: z.enum(["raw-v3", "raw-v2", "raw-v1"]).optional(),
        refresh: z.boolean().optional(),
      },
      annotations: readOnly,
    },
    async () => run(() => adapter.getMapSummary()),
  );

  server.registerTool(
    "find_resources",
    {
      description: "Find discovered ore veins, wall ores, liquid pools, or floor attributes clustered in 8x8 buckets.",
      inputSchema: {
        item: z.string().optional(),
        liquid: z.string().optional(),
        attribute: z.string().optional(),
        x: z.number().optional(),
        y: z.number().optional(),
        maxClusters: z.number().int().positive().max(128).optional(),
        includeWallOre: z.boolean().optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const ctx = await adapter.getContext({ detail: "summary" });
        const area = await adapter.getArea({ x: args.x ?? ctx.assistant.x, y: args.y ?? ctx.assistant.y, radius: 16 });
        const ores = area.tiles.filter((t) => t.drop && (!args.item || t.drop === args.item));
        const presentOres = [...new Set(area.tiles.map((t) => t.drop).filter(Boolean))];
        return {
          reference: { x: args.x ?? ctx.assistant.x, y: args.y ?? ctx.assistant.y },
          presentOres,
          presentLiquids: [],
          presentAttributes: [],
          totalClusters: ores.length ? 1 : 0,
          clusters: ores.length
            ? [
                {
                  kind: "ore",
                  resource: ores[0].drop,
                  center: { x: ores[0].x, y: ores[0].y },
                  sampleTile: { x: ores[0].x, y: ores[0].y },
                  totalTiles: ores.length,
                  drillableTiles: ores.length,
                  distance: 0,
                },
              ]
            : [],
        };
      }),
  );

  server.registerTool(
    "list_buildings",
    {
      description: "List visible buildings filtered by team, block, role, or status.",
      inputSchema: {
        team: z.enum(["ally", "enemy", "all"]).optional(),
        block: z.string().optional(),
        role: z.string().optional(),
        filter: z.enum(["all", "damaged", "low_ammo", "stalled", "constructing"]).optional(),
        x: z.number().optional(),
        y: z.number().optional(),
        offset: z.number().int().nonnegative().optional(),
        limit: z.number().int().positive().max(500).optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const area = await adapter.queryArea({ x: 32, y: 32, radius: 32, includeUnits: false, includeBuildings: true, includeEnemies: args.team !== "ally" });
        const buildings = area.buildings.filter((b) => !args.block || b.block.includes(args.block));
        const offset = args.offset ?? 0;
        const limit = args.limit ?? 100;
        const slice = buildings.slice(offset, offset + limit);
        const byBlock: Record<string, number> = {};
        for (const b of buildings) byBlock[b.block] = (byBlock[b.block] ?? 0) + 1;
        return {
          buildings: slice,
          count: slice.length,
          total: buildings.length,
          offset,
          nextOffset: offset + slice.length < buildings.length ? offset + slice.length : -1,
          truncated: offset + slice.length < buildings.length,
          byBlock,
        };
      }),
  );

  server.registerTool(
    "get_tiles",
    {
      description: "Read a bounded tile window (radius <= 24). format='tiles' (default), 'dense', or 'grid'.",
      inputSchema: {
        x: z.number(),
        y: z.number(),
        radius: z.number().int().positive().max(24),
        format: z.enum(["tiles", "dense", "grid"]).optional(),
        maxTiles: z.number().int().positive().max(512).optional(),
        cursor: pointSchema.optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const res = await adapter.getArea({ x: args.x, y: args.y, radius: args.radius, maxTiles: args.maxTiles });
        if (args.format === "dense") {
          return {
            format: "dense",
            x: res.x,
            y: res.y,
            radius: res.radius,
            columns: ["x", "y", "block", "team", "drop", "solid"],
            rows: res.tiles.map((t) => [t.x, t.y, t.block, t.team, t.drop ?? "", t.solid ? 1 : 0]),
            truncated: res.truncated,
          };
        }
        if (args.format === "grid") {
          const lines = res.tiles.map((t) => (t.solid ? "#" : t.drop ? t.drop[0] : "."));
          return {
            format: "grid",
            origin: { x: Math.floor(args.x - args.radius), y: Math.floor(args.y - args.radius) },
            legend: { ".": "air", "#": "solid" },
            grid: [lines.join("")],
            ores: [],
            buildings: [],
            truncated: res.truncated,
          };
        }
        return res;
      }),
  );

  server.registerTool(
    "get_tile",
    {
      description: "Read one tile with optional block/rotation placement preflight.",
      inputSchema: {
        x: z.number().int(),
        y: z.number().int(),
        block: z.string().optional(),
        rotation: z.number().int().optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const area = await adapter.getArea({ x: args.x, y: args.y, radius: 1, maxTiles: 9 });
        const tile = area.tiles.find((t) => t.x === args.x && t.y === args.y);
        if (!tile) throw new GameError("out_of_bounds", "Tile is outside the map");
        return {
          ...tile,
          discovered: true,
          hidden: false,
          floorAttributes: {},
          ...(args.block ? { canPlace: tile.block === "air" && !tile.solid, placeReason: tile.block === "air" && !tile.solid ? "" : "occupied" } : {}),
        };
      }),
  );

  server.registerTool(
    "scan_entities",
    {
      description: "Scan units and buildings in a circular area around a tile coordinate (radius <= 32).",
      inputSchema: {
        x: z.number(),
        y: z.number(),
        radius: z.number().positive().max(32).optional(),
        maxUnits: z.number().int().positive().max(64).optional(),
        maxBuildings: z.number().int().positive().max(256).optional(),
        cursor: pointSchema.optional(),
        includeUnits: z.boolean().optional(),
        includeBuildings: z.boolean().optional(),
        includeEnemies: z.boolean().optional(),
        detail: z.enum(["summary", "full"]).optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(() =>
        adapter.queryArea({
          x: args.x,
          y: args.y,
          radius: args.radius ?? 20,
          includeUnits: args.includeUnits,
          includeBuildings: args.includeBuildings,
          includeEnemies: args.includeEnemies,
        }),
      ),
  );

  server.registerTool(
    "get_unit",
    {
      description: "Read one visible unit by unitId, including controller, cargo, statuses, and commandAI.",
      inputSchema: { unitId: z.number().int() },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => {
        const ctx = await adapter.getContext({ detail: "full", includeEnemies: true });
        if (ctx.assistant.id === args.unitId) return { ...ctx.assistant, statuses: [] };
        const found = [...(ctx.nearby?.units ?? []), ...(ctx.threats ?? [])].find((u) => u.id === args.unitId);
        if (!found) throw new GameError("unit_not_found", `Unit ${args.unitId} not found`);
        return { ...found, statuses: [] };
      }),
  );

  server.registerTool(
    "get_config_schema",
    {
      description: "Read the dynamic configuration schema for a block type.",
      inputSchema: { block: z.string() },
      annotations: readOnly,
    },
    async (args) => run(() => adapter.getConfigSchema(args.block)),
  );

  server.registerTool(
    "get_flow",
    {
      description: "Read rolling item flow (items/s) for team/core or a building target.",
      inputSchema: {
        target: z.union([z.string(), targetSchema]).optional(),
        window: z.number().int().positive().max(60).optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run(async () => ({
        target: args.target ?? "team",
        windowSeconds: args.window ?? 5,
        samples: 0,
        partial: true,
        items: {},
        saturated: [],
      })),
  );

  server.registerTool(
    "get_action_status",
    {
      description: "Get/wait for an action result by opId, or omit opId to list recent action logs.",
      inputSchema: {
        opId: z.string().optional(),
        waitMs: z.number().int().nonnegative().max(10000).optional(),
        limit: z.number().int().positive().max(128).optional(),
      },
      annotations: readOnly,
    },
    async (args) =>
      run<unknown>(() =>
        args.opId
          ? adapter.getActionResult(args.opId, args.waitMs ?? 0)
          : adapter.getActionLog(args.limit ?? 50),
      ),
  );

  // ============================================================ 7 Async long actions

  server.registerTool(
    "move_to",
    {
      description: "Async: move the assistant body to tile coordinates. Supports optional waitMs.",
      inputSchema: {
        x: z.number(),
        y: z.number(),
        arriveRadius: z.number().positive().optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.moveTo(args.x, args.y, args.arriveRadius, args.timeoutTicks), args.waitMs)),
  );

  server.registerTool(
    "attack",
    {
      description: "Async: attack a unit, building, or tile position.",
      inputSchema: {
        target: targetSchema,
        durationTicks: z.number().int().min(1).max(1200).optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.attack(args.target, args.timeoutTicks), args.waitMs)),
  );

  server.registerTool(
    "follow",
    {
      description: "Async: follow a unit at an optional distance in tiles.",
      inputSchema: {
        unitId: z.number().int(),
        distance: z.number().positive().optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.follow(args.unitId, args.distance, args.timeoutTicks), args.waitMs)),
  );

  server.registerTool(
    "mine",
    {
      description: "Async: mine at a tile coordinate.",
      inputSchema: {
        x: z.number(),
        y: z.number(),
        untilAmount: z.number().int().positive().optional(),
        untilFull: z.boolean().optional(),
        until: z.object({ item: z.string().optional(), amount: z.number().int().positive().optional() }).optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.mine(args.x, args.y, args.timeoutTicks), args.waitMs)),
  );

  server.registerTool(
    "build_plan",
    {
      description: "Async: queue deconstructions and block placements.",
      inputSchema: {
        placements: z.array(placementSchema).max(256).optional(),
        deconstruct: z.array(pointSchema).max(256).optional(),
        allowPartial: z.boolean().optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) =>
      run(async () =>
        waitIfRequested(
          adapter,
          await adapter.buildPlan({
            placements: args.placements ?? [],
            deconstruct: args.deconstruct,
            allowPartial: args.allowPartial,
          }),
          args.waitMs,
        ),
      ),
  );

  server.registerTool(
    "deconstruct",
    {
      description: "Async: deconstruct buildings at tile coordinates.",
      inputSchema: {
        targets: z.array(pointSchema).max(256).optional(),
        area: z.object({ x: z.number().int(), y: z.number().int(), w: z.number().int().positive(), h: z.number().int().positive() }).optional(),
        allowPartial: z.boolean().optional(),
        skipMissing: z.boolean().optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: destructiveWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.deconstruct(args.targets ?? [], args.timeoutTicks), args.waitMs)),
  );

  server.registerTool(
    "repair",
    {
      description: "Async: repair a same-team damaged building (requires UnitType.canHeal).",
      inputSchema: {
        buildingId: z.number().int().optional(),
        x: z.number().optional(),
        y: z.number().optional(),
        timeoutTicks: z.number().int().min(0).max(1200).optional(),
        waitMs: z.number().int().min(0).max(5000).optional(),
      },
      annotations: asyncWrite,
    },
    async (args) => run(async () => waitIfRequested(adapter, await adapter.repair({ x: args.x ?? 0, y: args.y ?? 0 }, args.timeoutTicks), args.waitMs)),
  );

  // ============================================================ 9 Sync instant actions

  server.registerTool(
    "stop_action",
    {
      description: "Sync: cancel an action by opId, or omit opId to stop all actions.",
      inputSchema: { opId: z.string().optional() },
      annotations: { readOnlyHint: false, destructiveHint: true, idempotentHint: true, openWorldHint: false },
    },
    async (args) => run(async () => ({ async: false, ...(args.opId ? await adapter.cancel(args.opId) : await adapter.stop()) })),
  );

  server.registerTool(
    "build_queue",
    {
      description: "Sync: inspect or manage the assistant build/deconstruct queue.",
      inputSchema: {
        action: z.enum(["get", "pause", "resume", "clear"]),
        mode: z.enum(["all", "build", "deconstruct"]).optional(),
      },
      annotations: destructiveWrite,
    },
    async (args) => run(async () => ({ async: false, action: args.action, paused: args.action === "pause", build: [], deconstruct: [], constructionSites: [] })),
  );

  server.registerTool(
    "transfer_items",
    {
      description: "Sync: withdraw or deposit items between the assistant body and a same-team building.",
      inputSchema: {
        direction: z.enum(["withdraw", "deposit"]),
        target: z.object({ buildingId: z.number().int().optional(), x: z.number().optional(), y: z.number().optional() }),
        item: z.string(),
        amount: z.number().int().positive(),
      },
      annotations: syncWrite,
    },
    async (args) =>
      run(async () => {
        const res =
          args.direction === "withdraw"
            ? await adapter.withdraw(args.target, args.item, args.amount)
            : await adapter.deposit(args.target, args.item, args.amount);
        return { async: false, ...res };
      }),
  );

  server.registerTool(
    "configure",
    {
      description: "Sync: configure a same-team building using absolute tile coords for links.",
      inputSchema: {
        x: z.number().int(),
        y: z.number().int(),
        value: configValueSchema.optional(),
        links: z.object({
          add: z.array(pointSchema).optional(),
          remove: z.array(pointSchema).optional(),
          set: z.array(pointSchema).optional(),
        }).optional(),
      },
      annotations: syncIdempotentWrite,
    },
    async (args) => run(async () => ({ async: false, ...(await adapter.configure(args.x, args.y, (args.value ?? null) as ConfigValue)) })),
  );

  server.registerTool(
    "research",
    {
      description: "Sync: research a single locked block or unit node.",
      inputSchema: { content: z.string() },
      annotations: syncWrite,
    },
    async (args) => run(async () => ({ async: false, content: args.content, researched: true })),
  );

  server.registerTool(
    "command_units",
    {
      description: "Sync: issue a unit command and/or stance to same-team CommandAI units.",
      inputSchema: {
        unitIds: z.array(z.number().int()).max(256),
        command: commandSchema.optional(),
        target: targetSchema.optional(),
        queue: z.boolean().optional(),
        stance: stanceSchema.optional(),
      },
      annotations: syncWrite,
    },
    async (args) =>
      run(async () => {
        if (!args.command && !args.stance) {
          throw new GameError("bad_request", "command_units requires command, stance, or both");
        }
        if (args.command) {
          const res = await adapter.commandUnits({
            unitIds: args.unitIds,
            command: args.command,
            target: args.target,
            queue: args.queue,
            stance: args.stance,
          });
          if (args.stance) await adapter.setStance(args.unitIds, args.stance);
          return { async: false, ...res };
        }
        return { async: false, ...(await adapter.setStance(args.unitIds, args.stance!)) };
      }),
  );

  server.registerTool(
    "unit_ability",
    {
      description: "Sync: activate unit abilities (boost, pickup_payload, drop_payload).",
      inputSchema: {
        action: z.enum(["boost", "pickup_payload", "drop_payload"]),
        enabled: z.boolean().optional(),
        target: targetSchema.optional(),
      },
      annotations: syncWrite,
    },
    async (args) => run(async () => ({ async: false, action: args.action, ok: true })),
  );

  server.registerTool(
    "control",
    {
      description: "Sync: manage body/building control lifecycle.",
      inputSchema: {
        action: z.enum(["possess", "release", "respawn", "control_building", "release_building"]),
        unitId: z.number().int().optional(),
        coreId: z.number().int().optional(),
        buildingId: z.number().int().optional(),
        x: z.number().int().optional(),
        y: z.number().int().optional(),
      },
      annotations: syncWrite,
    },
    async (args) =>
      run(async () => {
        if (args.action === "possess") {
          if (args.unitId == null) throw new GameError("bad_request", "control possess requires unitId");
          return { async: false, ...(await adapter.possess(args.unitId)) };
        }
        if (args.action === "release") {
          return { async: false, ...(await adapter.release()) };
        }
        if (args.action === "respawn") {
          return { async: false, ...(await adapter.respawn(args.coreId)) };
        }
        return { async: false, action: args.action };
      }),
  );

  server.registerTool(
    "set_game_paused",
    {
      description: "Sync: pause or resume the game when rules allow.",
      inputSchema: { paused: z.boolean() },
      annotations: syncIdempotentWrite,
    },
    async (args) => run(async () => ({ async: false, paused: args.paused, changed: true })),
  );

  return server;
}
