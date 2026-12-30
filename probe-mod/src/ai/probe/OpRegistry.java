package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

import arc.util.serialization.Jval;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single source of truth for probe/session op metadata.
 *
 * <p>Every op name appears exactly once here, with its read-only / debug /
 * session-allowlist / live-op-capacity classification and, for session tools,
 * the JSON schema returned by {@code /tools}. Adding an op means adding one
 * entry; the pause gate, debug gate, session allowlist and tool catalog all
 * derive from this table.
 */
final class OpRegistry {
    static final int READONLY = 1;
    static final int DEBUG = 2;
    static final int SESSION = 4;
    static final int CAPACITY = 8;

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

    private static void add(Jval tool, int flags) {
        String name = tool.getString("name", "");
        SPECS.put(name, new Spec(name, flags, tool));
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

    static Jval toolsJson() {
        Jval tools = Jval.newArray();
        for (Spec spec : SPECS.values()) {
            if (spec.schema != null) tools.add(spec.schema);
        }
        return Jval.newObject().put("apiVersion", 1).put("tools", tools);
    }

    private static Jval property(String type) {
        return Jval.newObject().put("type", type);
    }

    private static Jval inputSchema(Jval properties, Jval required) {
        return Jval.newObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", required);
    }

    private static Jval tool(String name, String description, Jval schema) {
        return Jval.newObject()
                .put("name", name)
                .put("description", description)
                .put("inputSchema", schema);
    }

    static {
        Jval target = Jval.newObject()
                .put("type", "object")
                .put("properties", Jval.newObject()
                        .put("unitId", property("integer"))
                        .put("buildingId", property("integer"))
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y")));
        Jval transfer = Jval.newObject()
                .put("type", "object")
                .put("properties", Jval.newObject()
                        .put("buildingId", property("integer"))
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y")));

        add(tool("get_context",
                "Read a compact game context. All coordinates are tile units; radius is tiles.",
                inputSchema(Jval.newObject()
                        .put("detail", property("string").put("enum", Jval.newArray().add("summary").add("full")))
                        .put("radius", property("number").put("description", "radius in tiles"))
                        .put("since", property("integer"))
                        .put("includeEnemies", property("boolean"))
                        .put("maxUnits", property("integer").put("maximum", 64))
                        .put("maxBytes", property("integer").put("maximum", 65536)),
                        Jval.newArray())), READONLY | SESSION);
        add(tool("get_area",
                "Read a bounded window around tile coordinates; radius, x/y, returned tiles and coverage.next are all tile units. maxTiles truncates row-major and coverage.next gives the first unreturned tile. Pass cursor={x,y} in tile coordinates from coverage.next to resume without skipping earlier cells.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("radius", property("number").put("maximum", 24))
                        .put("maxTiles", property("integer").put("maximum", 512))
                        .put("cursor", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("x", property("integer").put("description", "tile x"))
                                        .put("y", property("integer").put("description", "tile y")))),
                        Jval.newArray().add("x").add("y").add("radius"))), READONLY | SESSION);
        add(tool("get_tile",
                "Read one tile in tile coordinates, including terrain/floor/liquid, block, team, drop, health, rotation, items, config, and nearby spawn/drop-zone status. `blockType`, `breakable`, `blockBreakable`, `replaceable`, `alwaysReplace` and `destructible` distinguish immutable terrain from removable props/buildings. Pass block/rotation to preflight placement (canPlace/placeReason).",
                inputSchema(Jval.newObject()
                        .put("x", property("integer").put("description", "tile x"))
                        .put("y", property("integer").put("description", "tile y"))
                        .put("block", property("string").put("description", "optional block to preflight"))
                        .put("rotation", property("integer")),
                        Jval.newArray().add("x").add("y"))), READONLY | SESSION);
        add(tool("get_spawns",
                "Read fixed wave spawn points from WaveSpawner. Returns tile x/y, wave team, dropZoneRadius/enemyCoreBuildRadius in tiles, polygonCoreProtection, showSpawns and per-point visibility. With fog enabled, hidden points are omitted unless rules.hideSpawns is false (minimap exposes them).",
                inputSchema(Jval.newObject(), Jval.newArray())), READONLY | SESSION);
        add(tool("query_area",
                "Read units and buildings within a radius in tile units. includeUnits/includeBuildings default true; includeEnemies defaults false. Buildings are capped by maxBuildings (default 64, max 256); when truncated, pass truncated.next as cursor to continue row-major without duplicates or gaps. Each row has entity; detail=full adds the unit/building sensor object.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("radius", property("number").put("description", "radius in tiles, capped at 32").put("maximum", 32))
                        .put("maxUnits", property("integer").put("maximum", 64))
                        .put("maxBuildings", property("integer").put("maximum", 256))
                        .put("cursor", property("object").put("description", "truncated.next from the previous query_area response; tile coordinates"))
                        .put("includeUnits", property("boolean"))
                        .put("includeBuildings", property("boolean"))
                        .put("includeEnemies", property("boolean"))
                        .put("detail", property("string").put("enum", Jval.newArray().add("summary").add("full"))),
                        Jval.newArray().add("x").add("y"))), READONLY | SESSION);
        add(tool("get_unit",
                "Read one unit by unitId, including controller and cargo.",
                inputSchema(Jval.newObject()
                        .put("unitId", property("integer")),
                        Jval.newArray().add("unitId"))), READONLY | SESSION);
        add(tool("list_unit_types",
                "List unit type names and ids available in this game.",
                inputSchema(Jval.newObject(), Jval.newArray())), READONLY | SESSION);
        add(tool("get_config_schema",
                "Read the configurable fields and legal values for a block type. UnitFactory returns selectable plan indexes.",
                inputSchema(Jval.newObject()
                        .put("block", property("string")),
                        Jval.newArray().add("block"))), READONLY | SESSION);
        add(tool("get_tech_tree",
                "Read a bounded branch or flat slice of the vanilla TechTree with parent/children, depth, planet/sector, costs, objectives, researched and blockedReason.",
                inputSchema(Jval.newObject()
                        .put("content", property("string").put("description", "block/unit name; omit for roots"))
                        .put("flat", property("boolean").put("description", "true to return a flat all-node slice"))
                        .put("offset", property("integer").put("minimum", 0))
                        .put("limit", property("integer").put("maximum", 500)),
                        Jval.newArray())), READONLY | SESSION);
        add(tool("move_to",
                "Move the assistant body to tile coordinates; returns an opId.",
                inputSchema(Jval.newObject()
                        .put("x", property("number").put("description", "tile x"))
                        .put("y", property("number").put("description", "tile y"))
                        .put("arriveRadius", property("number").put("description", "arrival radius in tiles (default 1)"))
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray().add("x").add("y"))), SESSION | CAPACITY);
        add(tool("attack",
                "Attack a unit, building, or position; returns an opId.",
                inputSchema(Jval.newObject()
                        .put("target", target)
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray().add("target"))), SESSION | CAPACITY);
        add(tool("mine",
                "Mine at a tile coordinate until at least untilAmount items (default 1) or untilFull; returns an opId.",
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
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray().add("x").add("y"))), SESSION | CAPACITY);
        add(tool("build_plan",
                "Queue placements and optional deconstructions.",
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
                                                .put("length", property("integer").put("description", "bridge length in tiles")))))
                        .put("deconstruct", Jval.newObject()
                                .put("type", "array")
                                .put("items", Jval.newObject()
                                        .put("type", "object")
                                        .put("properties", Jval.newObject()
                                                .put("x", property("integer"))
                                                .put("y", property("integer")))))
                        .put("allowPartial", property("boolean"))
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray())), SESSION);
        add(tool("get_queue",
                "Read the assistant build/deconstruct queue, paused state, per-entry progress/blocked state, and visible construction sites. Clear only removes plans; it does not silently remove half-built ConstructBlocks.",
                inputSchema(Jval.newObject(), Jval.newArray())), READONLY | SESSION);
        add(tool("get_flow",
                "Read rolling item flow for team/core or a visible building target {x,y}|{buildingId}. Building targets expose accepted in/out, conveyor inserted/delivered and drill production; first call starts a per-target sampler, so partial=true until the requested window has been observed.",
                inputSchema(Jval.newObject()
                        .put("target", Jval.newObject()
                                .put("description", "team, core, or a visible building target {x,y}|{buildingId}")
                                .put("type", Jval.newArray().add("string").add("object")))
                        .put("window", property("integer").put("minimum", 1).put("maximum", 60)),
                        Jval.newArray())), READONLY | SESSION);
        add(tool("pause_queue",
                "Pause the assistant build/deconstruct queue without pausing the game.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("resume_queue",
                "Resume the assistant build/deconstruct queue without resuming the game.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("clear_queue",
                "Clear queued build/deconstruct plans. Defaults to mode=all and leaves half-built construction sites in the world; use deconstruct to remove those explicitly.",
                inputSchema(Jval.newObject()
                        .put("mode", property("string").put("enum", Jval.newArray().add("all").add("build").add("deconstruct")))
                        .put("removePartial", property("boolean").put("description", "not allowed; use deconstruct for construction sites")),
                        Jval.newArray())), SESSION);
        add(tool("withdraw",
                "Withdraw items from a same-team building within 220 world units (~27.5 tiles); assistant carries one stack and returns the actual amount taken.",
                inputSchema(Jval.newObject()
                        .put("target", transfer)
                        .put("item", property("string"))
                        .put("amount", property("integer")),
                        Jval.newArray().add("target").add("item").add("amount"))), SESSION);
        add(tool("deposit",
                "Deposit carried items into a same-team building within 220 world units (~27.5 tiles); a building may partially accept, and amount is the actual moved amount.",
                inputSchema(Jval.newObject()
                        .put("target", transfer)
                        .put("item", property("string"))
                        .put("amount", property("integer")),
                        Jval.newArray().add("target").add("item").add("amount"))), SESSION);
        add(tool("configure",
                "Configure a same-team building.",
                inputSchema(Jval.newObject()
                        .put("x", property("integer"))
                        .put("y", property("integer"))
                        .put("value", Jval.newObject()),
                        Jval.newArray().add("x").add("y").add("value"))), SESSION);
        add(tool("research",
                "Research a locked block or unit using the team's core resources.",
                inputSchema(Jval.newObject()
                        .put("content", property("string").put("description", "block/unit name"))
                        .put("block", property("string"))
                        .put("unit", property("string")),
                        Jval.newArray().add("content"))), SESSION);
        add(tool("deconstruct",
                "Deconstruct buildings or game-allowed breakable static props at tile coordinates; returns an opId. With allowPartial=true, missing/unbreakable targets are skipped and reported in data.skipped.",
                inputSchema(Jval.newObject()
                        .put("targets", Jval.newObject()
                                .put("type", "array")
                                .put("items", Jval.newObject()
                                        .put("type", "object")
                                        .put("properties", Jval.newObject()
                                                .put("x", property("integer"))
                                                .put("y", property("integer")))))
                        .put("area", Jval.newObject()
                                .put("description", "select game-allowed breakable tiles in a tile-space rectangle")
                                .put("properties", Jval.newObject()
                                        .put("x", property("integer"))
                                        .put("y", property("integer"))
                                        .put("w", property("integer"))
                                        .put("h", property("integer"))))
                        .put("allowPartial", property("boolean"))
                        .put("skipMissing", property("boolean"))
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray())), SESSION | CAPACITY);
        add(tool("repair",
                "Repair a same-team damaged building by buildingId or tile coordinates. Requires a body with a healing weapon (UnitType.canHeal); Alpha/Beta/Gamma builders on Serpulo cannot repair.",
                inputSchema(Jval.newObject()
                        .put("buildingId", property("integer"))
                        .put("x", property("integer"))
                        .put("y", property("integer"))
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray())), SESSION | CAPACITY);
        add(tool("set_stance",
                "Set a UnitStance on same-team CommandAI units.",
                inputSchema(Jval.newObject()
                        .put("stance", property("string"))
                        .put("unitIds", Jval.newObject()
                                .put("type", "array")
                                .put("items", property("integer"))),
                        Jval.newArray().add("stance").add("unitIds"))), SESSION);
        add(tool("command_units",
                "Issue a player-like unit command to same-team CommandAI units. Commands are not reserved: later commands overwrite earlier ones.",
                inputSchema(Jval.newObject()
                        .put("command", property("string"))
                        .put("unitIds", Jval.newObject()
                                .put("type", "array")
                                .put("items", property("integer")))
                        .put("target", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("unitId", property("integer"))
                                        .put("buildingId", property("integer"))
                                        .put("x", property("number"))
                                        .put("y", property("number"))))
                        .put("queue", property("boolean")),
                        Jval.newArray().add("command").add("unitIds"))), SESSION);
        add(tool("release",
                "Release a possessed body; it returns to its AI controller and a new home body spawns at a core.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("control_building",
                "Control a same-team player-controllable ControlBlock building (for example a player-controllable turret). This is building control, not unit possession.",
                inputSchema(Jval.newObject()
                        .put("buildingId", property("integer"))
                        .put("x", property("integer"))
                        .put("y", property("integer")),
                        Jval.newArray())), SESSION);
        add(tool("release_building",
                "Release a controlled building and clear its AI target; this does not despawn the building.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("boost",
                "Enable or disable boosting on a body whose UnitType canBoost; requires the body to support boost.",
                inputSchema(Jval.newObject()
                        .put("enabled", property("boolean")),
                        Jval.newArray())), SESSION);
        add(tool("pickup_payload",
                "Pick up a same-team payload building or unit with a payload-capable body.",
                inputSchema(Jval.newObject()
                        .put("target", Jval.newObject()
                                .put("type", "object")
                                .put("properties", Jval.newObject()
                                        .put("unitId", property("integer"))
                                        .put("buildingId", property("integer"))
                                        .put("x", property("number"))
                                        .put("y", property("number")))),
                        Jval.newArray().add("target"))), SESSION);
        add(tool("drop_payload",
                "Drop the carried payload at the assistant's current position; payload conveyors accept it through their normal building rules.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("possess",
                "Possess a same-team player-controllable AI unit. The assistant home body is removed and the borrowed body becomes the assistant body; release restores its controller.",
                inputSchema(Jval.newObject()
                        .put("unitId", property("integer")),
                        Jval.newArray().add("unitId"))), SESSION);
        add(tool("respawn",
                "Respawn the assistant at a same-team core by coreId; unit type follows the core, not a requested unit type. Only valid while the assistant is dead.",
                inputSchema(Jval.newObject()
                        .put("coreId", property("integer").put("description", "core building id; omit for team core")),
                        Jval.newArray())), SESSION);
        add(tool("pause",
                "Pause the game if the current rules allow it. Fails when Rules.pauseDisabled is set.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("resume",
                "Resume a paused game if the current rules allow it. This is the only write action allowed while paused.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);
        add(tool("follow",
                "Follow a unit by unitId at an optional distance in tiles.",
                inputSchema(Jval.newObject()
                        .put("unitId", property("integer"))
                        .put("distance", property("number").put("description", "distance in tiles (default 6)"))
                        .put("timeoutTicks", property("integer").put("maximum", 1200)),
                        Jval.newArray().add("unitId"))), SESSION | CAPACITY);
        add(tool("get_action_result",
                "Get or briefly wait for an action result by opId.",
                inputSchema(Jval.newObject()
                        .put("opId", property("string"))
                        .put("waitMs", property("integer").put("maximum", 5000)),
                        Jval.newArray().add("opId"))), READONLY | SESSION);
        add(tool("cancel",
                "Cancel a running/queued action by opId, or all actions if opId is omitted.",
                inputSchema(Jval.newObject()
                        .put("opId", property("string")),
                        Jval.newArray())), SESSION);
        add(tool("stop",
                "Stop movement/attack/follow/mining/building and cancel all running actions.",
                inputSchema(Jval.newObject(), Jval.newArray())), SESSION);

        // Raw-socket read ops that are not session tools.
        add("hello", READONLY);
        add("ping", READONLY);
        add("get_capabilities", READONLY);
        add("get_content", READONLY);
        add("get_map_manifest", READONLY);
        add("get_events", READONLY);
        add("get_action_log", READONLY);
        add("list_controllable_blocks", READONLY);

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
