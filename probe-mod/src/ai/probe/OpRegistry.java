package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

import arc.util.serialization.Jval;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single source of truth for probe/session/MCP op metadata.
 *
 * <p>Exposes exactly 32 session/MCP tools (16 read + 7 async long actions +
 * 9 sync instant actions) with no legacy aliases. The pause gate, debug gate,
 * session allowlist, tool annotations and MCP tool catalog all derive from this
 * table.</p>
 */
final class OpRegistry {
    static final int READONLY = 1;
    static final int DEBUG = 2;
    static final int SESSION = 4;
    static final int CAPACITY = 8;
    static final int ASYNC = 16;

    static final class Spec {
        final String name;
        final int flags;
        final Jval schema;

        Spec(String name, int flags, Jval schema) {
            this.name = name;
            this.flags = flags;
            this.schema = schema;
        }
    }

    private static final Map<String, Spec> SPECS = new LinkedHashMap<>();

    private OpRegistry() {
    }

    private static void add(String name, int flags) {
        SPECS.put(name, new Spec(name, flags, null));
    }

    static boolean isReadOnly(String op) {
        Spec spec = SPECS.get(op);
        return spec != null && (spec.flags & READONLY) != 0;
    }

    static boolean isDebug(String op) {
        Spec spec = SPECS.get(op);
        return spec != null && (spec.flags & DEBUG) != 0;
    }

    static boolean sessionAllowed(String op) {
        Spec spec = SPECS.get(op);
        return spec != null && (spec.flags & SESSION) != 0;
    }

    static boolean needsCapacity(String op) {
        Spec spec = SPECS.get(op);
        return spec != null && (spec.flags & CAPACITY) != 0;
    }

    static boolean isAsync(String op) {
        Spec spec = SPECS.get(op);
        return spec != null && (spec.flags & ASYNC) != 0;
    }

    static Jval toolsJson() {
        Jval tools = Jval.newArray();
        for (Spec spec : SPECS.values()) {
            if (spec.schema != null) tools.add(spec.schema);
        }
        return Jval.newObject().put("apiVersion", 2).put("tools", tools);
    }

    private static Jval property(String type) {
        return Jval.newObject().put("type", type);
    }

    private static Jval enumProp(String... values) {
        Jval arr = Jval.newArray();
        for (String v : values) arr.add(v);
        return property("string").put("enum", arr);
    }

    private static Jval inputSchema(Jval properties, Jval required) {
        return Jval.newObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", required);
    }

    private static Jval annotations(boolean readOnly, boolean destructive, boolean idempotent) {
        return Jval.newObject()
                .put("readOnlyHint", readOnly)
                .put("destructiveHint", destructive)
                .put("idempotentHint", idempotent)
                .put("openWorldHint", false);
    }

    private static void addTool(String name, String description, Jval schema, int flags, boolean destructive, boolean idempotent) {
        Jval props = schema.get("properties");
        if ((flags & ASYNC) != 0 && props != null && props.isObject() && props.get("waitMs") == null) {
            props.put("waitMs", property("integer").put("minimum", 0).put("maximum", 5000)
                    .put("description", "Optional wait up to 5000ms for completion before returning"));
        }
        if ((flags & READONLY) == 0 && props != null && props.isObject() && props.get("idempotencyKey") == null) {
            props.put("idempotencyKey", property("string")
                    .put("description", "Optional 1..128 char idempotency key to prevent duplicate execution on retry"));
        }
        Jval tool = Jval.newObject()
                .put("name", name)
                .put("description", description)
                .put("inputSchema", schema)
                .put("annotations", annotations((flags & READONLY) != 0, destructive, idempotent));
        SPECS.put(name, new Spec(name, flags, tool));
    }

    private static Jval req(String... names) {
        Jval arr = Jval.newArray();
        for (String n : names) arr.add(n);
        return arr;
    }

    static {
        Jval target = Jval.newObject()
                .put("type", "object")
                .put("properties", Jval.newObject()
                        .put("unitId", property("integer"))
                        .put("buildingId", property("integer"))
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y")));
        Jval transferTarget = Jval.newObject()
                .put("type", "object")
                .put("properties", Jval.newObject()
                        .put("buildingId", property("integer"))
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y")));
        Jval pointObj = Jval.newObject()
                .put("type", "object")
                .put("properties", Jval.newObject()
                        .put("x", property("integer").put("description", "tile x"))
                        .put("y", property("integer").put("description", "tile y")));

        // ============================================================ 16 Read tools

        addTool("get_context",
                "Read game context (assistant, players, resources, unitCap, cores, enemyCores, power/s, wave, objectives, eventSummary). All coordinates/radii are tiles; power is per second.",
                inputSchema(Jval.newObject()
                        .put("detail", enumProp("summary", "normal", "full"))
                        .put("radius", property("number").put("description", "radius in tiles"))
                        .put("since", property("integer").put("minimum", 0))
                        .put("includeEnemies", property("boolean"))
                        .put("maxUnits", property("integer").put("minimum", 1).put("maximum", 64))
                        .put("maxBytes", property("integer").put("minimum", 0).put("maximum", 65536)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_capabilities",
                "Read the current assistant body capabilities: build/mine/transfer/attack ranges (tiles), speed (tiles/s), capacities, weapons, abilities, commands.",
                inputSchema(Jval.newObject(), req()),
                READONLY | SESSION, false, true);

        addTool("get_content",
                "Read the full content registry (blocks, floors, units, items, liquids) including costs, consumers (fuel/coolant), turret ammo/energy damage, drill speeds, projectors, walls, heat, and unit stats. limit=0 returns all.",
                inputSchema(Jval.newObject()
                        .put("type", enumProp("all", "blocks", "units", "items", "liquids"))
                        .put("query", property("string"))
                        .put("role", property("string").put("description", "Filter blocks by role (drill,pump,turret,core,unit-factory,factory,power,conveyor,distribution,liquid,storage,wall,logic,effect,block)"))
                        .put("unlockedOnly", property("boolean"))
                        .put("offset", property("integer").put("minimum", 0))
                        .put("limit", property("integer").put("minimum", 0).put("maximum", 2000)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_wave_info",
                "Read fixed wave spawn points, drop/build protection radii (tiles), visibility, and upcoming wave enemy compositions (air/ground/guardian/shields). Set includeRawGroups=true for script analysis.",
                inputSchema(Jval.newObject()
                        .put("fromWave", property("integer").put("minimum", 1))
                        .put("count", property("integer").put("minimum", 1).put("maximum", 20))
                        .put("includeRawGroups", property("boolean")),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_tech_tree",
                "Read a bounded branch or flat slice of the TechTree with parent/children, depth, planet/sector, costs, objectives, researched, unlocked, and blockedReason.",
                inputSchema(Jval.newObject()
                        .put("content", property("string").put("description", "block/unit name; omit for roots"))
                        .put("flat", property("boolean"))
                        .put("offset", property("integer").put("minimum", 0))
                        .put("limit", property("integer").put("minimum", 1).put("maximum", 500)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_events",
                "Read buffered game events after a sequence number. Supports optional waitMs (0..10000) long-poll and summary mode.",
                inputSchema(Jval.newObject()
                        .put("since", property("integer").put("minimum", 0))
                        .put("limit", property("integer").put("minimum", 1).put("maximum", 200))
                        .put("summary", property("boolean"))
                        .put("types", Jval.newObject().put("type", "array").put("items", property("string")))
                        .put("waitMs", property("integer").put("minimum", 0).put("maximum", 10000)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_map_summary",
                "Read the map DatasetRef, schema (floorMeta/blockMeta for raw-v3), exploredRatio, presentOres, and /data endpoint URLs without tile bytes. Use refresh=true to recapture if stale.",
                inputSchema(Jval.newObject()
                        .put("format", enumProp("raw-v3", "raw-v2", "raw-v1"))
                        .put("refresh", property("boolean")),
                        req()),
                READONLY | SESSION, false, true);

        addTool("find_resources",
                "Find discovered ore veins, wall ores, liquid pools, or floor attributes clustered in 8x8 buckets across the entire map, sorted by distance. Omit filters for an overview.",
                inputSchema(Jval.newObject()
                        .put("item", property("string"))
                        .put("liquid", property("string"))
                        .put("attribute", property("string").put("description", "e.g. heat, water, oil, spores, steam"))
                        .put("x", property("number").put("description", "reference tile x"))
                        .put("y", property("number").put("description", "reference tile y"))
                        .put("maxClusters", property("integer").put("minimum", 1).put("maximum", 128))
                        .put("includeWallOre", property("boolean")),
                        req()),
                READONLY | SESSION, false, true);

        addTool("list_buildings",
                "List visible buildings across the map filtered by team, block, role, or status (damaged, low_ammo, stalled, constructing), with pagination and byBlock summary.",
                inputSchema(Jval.newObject()
                        .put("team", enumProp("ally", "enemy", "all"))
                        .put("block", property("string"))
                        .put("role", property("string"))
                        .put("filter", enumProp("all", "damaged", "low_ammo", "stalled", "constructing"))
                        .put("x", property("number").put("description", "optional reference tile x for distance sort"))
                        .put("y", property("number").put("description", "optional reference tile y for distance sort"))
                        .put("offset", property("integer").put("minimum", 0))
                        .put("limit", property("integer").put("minimum", 1).put("maximum", 500)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_tiles",
                "Read a bounded tile window around tile coordinates (radius <= 24). format='tiles' (default, lossless objects), 'dense' (compact columnar arrays + dicts for scripts), or 'grid' (2D ASCII map + legend + sparse lists).",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("radius", property("integer").put("minimum", 1).put("maximum", 24))
                        .put("format", enumProp("tiles", "dense", "grid"))
                        .put("maxTiles", property("integer").put("minimum", 1).put("maximum", 512))
                        .put("cursor", pointObj),
                        req("x", "y", "radius")),
                READONLY | SESSION, false, true);

        addTool("get_tile",
                "Read one tile including floor/attributes/overlay/liquid/drop, block, rotation, items, liquids, powerNetId, plaintext logic code/links, factory status, bridge linkTile, spawnZone, and optional placement preflight (block/rotation).",
                inputSchema(Jval.newObject()
                        .put("x", property("integer").put("description", "tile x"))
                        .put("y", property("integer").put("description", "tile y"))
                        .put("block", property("string").put("description", "optional block to preflight"))
                        .put("rotation", property("integer")),
                        req("x", "y")),
                READONLY | SESSION, false, true);

        addTool("scan_entities",
                "Scan units and buildings in a circular area (radius <= 32 tiles). includeEnemies defaults false. Pass truncated.next as cursor to continue building pagination.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("radius", property("number").put("description", "radius in tiles (max 32)").put("maximum", 32))
                        .put("maxUnits", property("integer").put("minimum", 1).put("maximum", 64))
                        .put("maxBuildings", property("integer").put("minimum", 1).put("maximum", 256))
                        .put("cursor", pointObj)
                        .put("includeUnits", property("boolean"))
                        .put("includeBuildings", property("boolean"))
                        .put("includeEnemies", property("boolean"))
                        .put("detail", enumProp("summary", "full")),
                        req("x", "y")),
                READONLY | SESSION, false, true);

        addTool("get_unit",
                "Read one visible unit by unitId, including controller, cargo, statuses, commandAI (command, target, queueLength, stances), and LAccess sensors.",
                inputSchema(Jval.newObject().put("unitId", property("integer")), req("unitId")),
                READONLY | SESSION, false, true);

        addTool("get_config_schema",
                "Read dynamic configuration schema for any block type (uses block.configurable). Covers sorters, unloaders, sources, switches, messages, logic processors, power nodes, bridges, mass drivers, and unit factories.",
                inputSchema(Jval.newObject().put("block", property("string")), req("block")),
                READONLY | SESSION, false, true);

        addTool("get_flow",
                "Read rolling item flow (items/s) for team/core or a visible building {x,y}|{buildingId}. Building targets sample accepted in/out, conveyor insert/deliver, drill output, and bridge state.",
                inputSchema(Jval.newObject()
                        .put("target", Jval.newObject()
                                .put("description", "team, core, or a visible building target {x,y}|{buildingId}")
                                .put("type", Jval.newArray().add("string").add("object")))
                        .put("window", property("integer").put("minimum", 1).put("maximum", 60)),
                        req()),
                READONLY | SESSION, false, true);

        addTool("get_action_status",
                "Get/wait for a specific async action by opId (with optional waitMs 0..10000), or omit opId to list recent action audit entries.",
                inputSchema(Jval.newObject()
                        .put("opId", property("string"))
                        .put("waitMs", property("integer").put("minimum", 0).put("maximum", 10000))
                        .put("limit", property("integer").put("minimum", 1).put("maximum", 128)),
                        req()),
                READONLY | SESSION, false, true);

        // ============================================================ 7 Async long actions

        addTool("move_to",
                "Async: move the assistant body to tile coordinates. Returns {async:true, opId, status}; supports optional waitMs.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("arriveRadius", property("number").put("description", "arrival radius in tiles (default 1)"))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req("x", "y")),
                SESSION | CAPACITY | ASYNC, false, false);

        addTool("attack",
                "Async: attack a unit, building, or tile position. Position attacks sustain fire for durationTicks (default 180) once in range.",
                inputSchema(Jval.newObject()
                        .put("target", target)
                        .put("durationTicks", property("integer").put("minimum", 1).put("maximum", 1200))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req("target")),
                SESSION | CAPACITY | ASYNC, false, false);

        addTool("follow",
                "Async: follow a unit at an optional distance in tiles.",
                inputSchema(Jval.newObject()
                        .put("unitId", property("integer"))
                        .put("distance", property("number").put("description", "distance in tiles (default 6)"))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req("unitId")),
                SESSION | CAPACITY | ASYNC, false, false);

        addTool("mine",
                "Async: mine at a tile coordinate until untilAmount (default 1), untilFull, or until {item,amount}. Must be within mineRange.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("untilAmount", property("integer").put("minimum", 1))
                        .put("untilFull", property("boolean"))
                        .put("until", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("item", property("string"))
                                        .put("amount", property("integer").put("minimum", 1))))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req("x", "y")),
                SESSION | CAPACITY | ASYNC, false, false);

        addTool("build_plan",
                "Async: queue deconstructions (executed first) and block placements (with optional rotation, length for bridges, or config). Returns a plan-level opId.",
                inputSchema(Jval.newObject()
                        .put("placements", Jval.newObject()
                                .put("type", "array")
                                .put("items", Jval.newObject()
                                        .put("type", "object")
                                        .put("properties", Jval.newObject()
                                                .put("block", property("string"))
                                                .put("x", property("integer"))
                                                .put("y", property("integer"))
                                                .put("rotation", property("integer"))
                                                .put("length", property("integer").put("description", "bridge length in tiles"))
                                                .put("config", Jval.newObject().put("description", "optional initial block config")))
                                        .put("required", req("block", "x", "y"))))
                        .put("deconstruct", Jval.newObject()
                                .put("type", "array")
                                .put("items", pointObj))
                        .put("allowPartial", property("boolean"))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req()),
                SESSION | ASYNC, false, false);

        addTool("deconstruct",
                "Async: deconstruct buildings or breakable props at targets[] or within area {x,y,w,h}.",
                inputSchema(Jval.newObject()
                        .put("targets", Jval.newObject().put("type", "array").put("items", pointObj))
                        .put("area", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("x", property("integer"))
                                        .put("y", property("integer"))
                                        .put("w", property("integer"))
                                        .put("h", property("integer"))))
                        .put("allowPartial", property("boolean"))
                        .put("skipMissing", property("boolean"))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req()),
                SESSION | CAPACITY | ASYNC, true, false);

        addTool("repair",
                "Async: repair a same-team damaged building. Requires a body with healing weapons (UnitType.canHeal).",
                inputSchema(Jval.newObject()
                        .put("buildingId", property("integer"))
                        .put("x", property("integer"))
                        .put("y", property("integer"))
                        .put("timeoutTicks", property("integer").put("minimum", 0).put("maximum", 1200)),
                        req()),
                SESSION | CAPACITY | ASYNC, false, false);

        // ============================================================ 9 Sync instant actions

        addTool("stop_action",
                "Sync: cancel a specific running/queued action by opId, or omit opId to stop all movement, weapons, mining, and queued actions.",
                inputSchema(Jval.newObject().put("opId", property("string")), req()),
                SESSION, true, true);

        addTool("build_queue",
                "Sync: inspect or manage the assistant build/deconstruct queue without pausing the game. clear leaves half-built ConstructBlocks; use deconstruct to remove them.",
                inputSchema(Jval.newObject()
                        .put("action", enumProp("get", "pause", "resume", "clear"))
                        .put("mode", enumProp("all", "build", "deconstruct")),
                        req("action")),
                SESSION, true, false);

        addTool("transfer_items",
                "Sync: withdraw or deposit items between the assistant body and a same-team building within transfer range (tiles).",
                inputSchema(Jval.newObject()
                        .put("direction", enumProp("withdraw", "deposit"))
                        .put("target", transferTarget)
                        .put("item", property("string"))
                        .put("amount", property("integer").put("minimum", 1)),
                        req("direction", "target", "item", "amount")),
                SESSION, false, false);

        addTool("configure",
                "Sync: configure a same-team building. Power nodes, item bridges, and mass drivers use absolute tile coords {x,y}. Logic processors support plaintext value/code and links:{add,remove,set}.",
                inputSchema(Jval.newObject()
                        .put("x", property("integer"))
                        .put("y", property("integer"))
                        .put("value", Jval.newObject().put("description", "Config value; see get_config_schema"))
                        .put("links", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("add", Jval.newObject().put("type", "array").put("items", pointObj))
                                        .put("remove", Jval.newObject().put("type", "array").put("items", pointObj))
                                        .put("set", Jval.newObject().put("type", "array").put("items", pointObj)))),
                        req("x", "y")),
                SESSION, false, true);

        addTool("research",
                "Sync: research a single locked block or unit node using team core resources.",
                inputSchema(Jval.newObject().put("content", property("string")), req("content")),
                SESSION, false, false);

        addTool("command_units",
                "Sync: issue a unit command and/or stance to same-team CommandAI units. Provide command, stance, or both.",
                inputSchema(Jval.newObject()
                        .put("unitIds", Jval.newObject().put("type", "array").put("items", property("integer")))
                        .put("command", enumProp(
                                "move", "attack", "repair", "rebuild", "assist", "mine",
                                "enterPayload", "loadUnits", "loadBlocks", "unloadPayload", "loopPayload"))
                        .put("target", target)
                        .put("queue", property("boolean"))
                        .put("stance", enumProp(
                                "stop", "holdFire", "pursueTarget", "patrol",
                                "ram", "boost", "holdPosition", "mineAuto")),
                        req("unitIds")),
                SESSION, false, false);

        addTool("unit_ability",
                "Sync: activate unit-specific abilities (boost, pickup_payload, drop_payload) supported by the current assistant body.",
                inputSchema(Jval.newObject()
                        .put("action", enumProp("boost", "pickup_payload", "drop_payload"))
                        .put("enabled", property("boolean").put("description", "for action=boost"))
                        .put("target", target),
                        req("action")),
                SESSION, false, false);

        addTool("control",
                "Sync: manage body/building control lifecycle (possess unit, release unit, respawn at core, control_building, release_building).",
                inputSchema(Jval.newObject()
                        .put("action", enumProp("possess", "release", "respawn", "control_building", "release_building"))
                        .put("unitId", property("integer").put("description", "required for possess"))
                        .put("coreId", property("integer").put("description", "optional core for respawn"))
                        .put("buildingId", property("integer").put("description", "target building for control_building"))
                        .put("x", property("integer").put("description", "tile x for control_building"))
                        .put("y", property("integer").put("description", "tile y for control_building")),
                        req("action")),
                SESSION, false, false);

        addTool("set_game_paused",
                "Sync: pause or resume the game when Rules.pauseDisabled is false. paused=false is allowed while paused.",
                inputSchema(Jval.newObject().put("paused", property("boolean")), req("paused")),
                SESSION, false, true);

        // ============================================================ Raw-socket internal ops

        add("hello", READONLY);
        add("ping", READONLY);
        add("list_controllable_blocks", READONLY);
        add("mcp_meta", READONLY);
        add("mcp_call", 0);
        add("mcp_read_resource", READONLY);
        add("mcp_get_prompt", READONLY);

        // Internal control ops (session-layer only; not raw dispatch verbs).
        add("build", CAPACITY);
        add("claim_writer", 0);
        add("release_writer", 0);
        add("renew_writer", 0);
        add("rotate_data_token", 0);

        // Debug/test fixtures; gated by PROBE_ENABLE_DEBUG_OPS.
        add("damage_building", DEBUG);
        add("destroy_core", DEBUG);
        add("emit_event", DEBUG);
        add("get_build_state", DEBUG);
        add("give", DEBUG);
        add("kill_assistant", DEBUG);
        add("remove_unit", DEBUG);
        add("set_core_items", DEBUG);
        add("set_floor", DEBUG);
        add("set_health", DEBUG);
        add("set_pause_disabled", DEBUG);
        add("set_paused", DEBUG);
        add("set_possession_allowed", DEBUG);
        add("set_require_writer", DEBUG);
        add("set_type_player_controllable", DEBUG);
        add("set_writes_enabled", DEBUG);
        add("spawn_ally", DEBUG);
        add("spawn_ally_building", DEBUG);
        add("spawn_ally_core", DEBUG);
        add("spawn_enemy", DEBUG);
        add("spawn_enemy_building", DEBUG);
        add("start_wave", DEBUG);
    }
}
