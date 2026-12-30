package ai.probe;

import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.struct.Seq;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.TechTree;
import mindustry.ctype.UnlockableContent;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.type.UnitType;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.distribution.MassDriver;
import mindustry.world.blocks.distribution.Sorter;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.logic.MessageBlock;
import mindustry.world.blocks.logic.SwitchBlock;
import mindustry.world.blocks.power.PowerNode;
import mindustry.world.blocks.sandbox.ItemSource;
import mindustry.world.blocks.sandbox.LiquidSource;
import mindustry.world.blocks.storage.Unloader;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.meta.Attribute;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Action handlers split out of the probe command dispatch. */
final class ReadActions {
    private final ProbeMod mod;

    ReadActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleGetMapSummary(ProbeMod.Command command, Jval request, String op) {
        handleGetMapManifest(command, request, op);
    }

    void handleGetActionStatus(ProbeMod.Command command, Jval request, String op) {
        String opId = request.getString("opId", "");
        if (!opId.isEmpty()) {
            handleGetActionResult(command, request, "get_action_result");
        } else {
            handleGetActionLog(command, request, "get_action_log");
        }
    }

    void handleScanEntities(ProbeMod.Command command, Jval request, String op) {
        handleQueryArea(command, request, "query_area");
    }

    void handleGetTiles(ProbeMod.Command command, Jval request, String op) {
        String format = request.getString("format", "tiles");
        if (!"tiles".equals(format) && !"dense".equals(format) && !"grid".equals(format)) {
            mod.replyError(command, "bad_request", "get_tiles format must be tiles, dense, or grid");
            return;
        }
        if ("tiles".equals(format)) {
            handleGetArea(command, request, "get_area");
            return;
        }
        if (request.get("x") == null || !request.get("x").isNumber()
                || request.get("y") == null || !request.get("y").isNumber()) {
            mod.replyError(command, "bad_request", "get_tiles requires numeric top-level x/y in tile units");
            return;
        }
        float x = request.getFloat("x", 0f);
        float y = request.getFloat("y", 0f);
        int radius = Math.max(1, Math.min(24, request.getInt("radius", 6)));
        int tileX = Vars.world.toTile(mod.worldOf(x));
        int tileY = Vars.world.toTile(mod.worldOf(y));
        int maxTiles = Math.max(1, Math.min(512, request.getInt("maxTiles", "grid".equals(format) ? 512 : 256)));
        int x0 = Math.max(0, tileX - radius);
        int y0 = Math.max(0, tileY - radius);
        int x1 = Math.min(Vars.world.width() - 1, tileX + radius);
        int y1 = Math.min(Vars.world.height() - 1, tileY + radius);
        if ("dense".equals(format)) {
            Jval floorDict = Jval.newArray();
            Map<String, Integer> floorIds = new LinkedHashMap<>();
            Jval overlayDict = Jval.newArray();
            Map<String, Integer> overlayIds = new LinkedHashMap<>();
            Jval blockDict = Jval.newArray();
            Map<String, Integer> blockIds = new LinkedHashMap<>();
            Jval dropDict = Jval.newArray();
            Map<String, Integer> dropIds = new LinkedHashMap<>();
            floorDict.add("hidden"); floorIds.put("hidden", 0);
            overlayDict.add("none"); overlayIds.put("none", 0);
            blockDict.add("hidden"); blockIds.put("hidden", 0);
            dropDict.add(""); dropIds.put("", 0);
            Jval rows = Jval.newArray();
            boolean truncated = false;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
            outer:
            for (int ty = y0; ty <= y1; ty++) {
                for (int tx = x0; tx <= x1; tx++) {
                    if (rows.asArray().size >= maxTiles) {
                        truncated = true;
                        break outer;
                    }
                    Tile tile = Vars.world.tile(tx, ty);
                    if (tile == null) continue;
                    boolean discovered = mod.tileDiscovered(tx, ty);
                    boolean visible = mod.tileVisible(tx, ty);
                    int fId = 0, oId = 0, bId = 0, dId = 0, teamId = -1, rot = -1, flags = 0;
                    if (discovered) {
                        flags |= 32;
                        String fn = tile.floor().name;
                        fId = floorIds.computeIfAbsent(fn, k -> { floorDict.add(k); return floorDict.asArray().size - 1; });
                        String on = tile.overlay() == null ? "none" : tile.overlay().name;
                        oId = overlayIds.computeIfAbsent(on, k -> { overlayDict.add(k); return overlayDict.asArray().size - 1; });
                        Item drop = tile.drop();
                        String dn = drop == null ? "" : drop.name;
                        dId = dropIds.computeIfAbsent(dn, k -> { dropDict.add(k); return dropDict.asArray().size - 1; });
                        if (visible) {
                            String bn = tile.block().name;
                            bId = blockIds.computeIfAbsent(bn, k -> { blockDict.add(k); return blockDict.asArray().size - 1; });
                            teamId = tile.team().id;
                            rot = tile.build == null ? -1 : Math.floorMod(tile.build.rotation, 4);
                            if (tile.solid()) flags |= 1;
                            if (tile.passable()) flags |= 2;
                            if (tile.synthetic()) flags |= 4;
                            if (tile.breakable()) flags |= 8;
                            if (tile.build instanceof ConstructBlock.ConstructBuild) flags |= 16;
                        }
                    }
                    rows.add(Jval.newArray().add(tx).add(ty).add(fId).add(oId).add(bId).add(teamId).add(rot).add(dId).add(flags));
                    minX = Math.min(minX, tx); minY = Math.min(minY, ty);
                    maxX = Math.max(maxX, tx); maxY = Math.max(maxY, ty);
                }
            }
            mod.reply(command, Jval.newObject()
                    .put("format", "dense")
                    .put("x", x).put("y", y).put("radius", radius)
                    .put("columns", Jval.newArray().add("x").add("y").add("floorIdx").add("overlayIdx").add("blockIdx").add("team").add("rotation").add("dropIdx").add("flags"))
                    .put("flagsNote", "bit0=solid, bit1=passable, bit2=synthetic, bit3=breakable, bit4=construction, bit5=discovered")
                    .put("dicts", Jval.newObject().put("floors", floorDict).put("overlays", overlayDict).put("blocks", blockDict).put("drops", dropDict))
                    .put("rows", rows)
                    .put("truncated", truncated)
                    .put("coverage", Jval.newObject()
                            .put("x0", minX == Integer.MAX_VALUE ? x0 : minX)
                            .put("y0", minY == Integer.MAX_VALUE ? y0 : minY)
                            .put("x1", maxX == Integer.MIN_VALUE ? x1 : maxX)
                            .put("y1", maxY == Integer.MIN_VALUE ? y1 : maxY)));
            return;
        }
        // format == "grid": compact 2D ASCII view (top row is highest y).
        int gridRadius = Math.min(radius, 12);
        int gx0 = Math.max(0, tileX - gridRadius);
        int gy0 = Math.max(0, tileY - gridRadius);
        int gx1 = Math.min(Vars.world.width() - 1, tileX + gridRadius);
        int gy1 = Math.min(Vars.world.height() - 1, tileY + gridRadius);
        Jval legend = Jval.newObject()
                .put(".", "air/passable")
                .put("#", "solid terrain/wall")
                .put("~", "liquid floor")
                .put("?", "fog/undiscovered")
                .put("C", "core")
                .put("D", "drill")
                .put("T", "turret")
                .put("F", "factory")
                .put("P", "power")
                .put(">", "conveyor east (0)")
                .put("^", "conveyor north (1)")
                .put("<", "conveyor west (2)")
                .put("v", "conveyor south (3)")
                .put("B", "other building")
                .put("*", "construction site");
        Jval gridRows = Jval.newArray();
        Map<String, double[]> oreStats = new LinkedHashMap<>();
        Jval buildings = Jval.newArray();
        Set<Integer> seenBuildings = new HashSet<>();
        for (int ty = gy1; ty >= gy0; ty--) {
            StringBuilder line = new StringBuilder();
            for (int tx = gx0; tx <= gx1; tx++) {
                Tile tile = Vars.world.tile(tx, ty);
                if (tile == null || !mod.tileDiscovered(tx, ty)) {
                    line.append('?');
                    continue;
                }
                boolean visible = mod.tileVisible(tx, ty);
                Item drop = tile.drop();
                if (drop != null) {
                    double[] st = oreStats.computeIfAbsent(drop.name, k -> new double[]{0, 0, 0, 0, drop.hardness});
                    st[0] += 1;
                    if (visible && tile.block() == Blocks.air) st[1] += 1;
                    st[2] += tx;
                    st[3] += ty;
                }
                if (!visible) {
                    line.append('?');
                    continue;
                }
                if (tile.build != null) {
                    Building b = tile.build;
                    if (seenBuildings.add(b.id) && buildings.asArray().size < 64) {
                        buildings.add(Jval.newObject()
                                .put("id", b.id)
                                .put("block", b.block.name)
                                .put("team", b.team.id)
                                .put("x", b.tile.x)
                                .put("y", b.tile.y)
                                .put("rotation", Math.floorMod(b.rotation, 4))
                                .put("efficiency", b.efficiency));
                    }
                    if (b instanceof ConstructBlock.ConstructBuild) {
                        line.append('*');
                    } else {
                        String role = ProbeMod.blockRoleStatic(b.block);
                        if ("core".equals(role)) line.append('C');
                        else if ("drill".equals(role)) line.append('D');
                        else if ("turret".equals(role)) line.append('T');
                        else if ("factory".equals(role) || "unit-factory".equals(role)) line.append('F');
                        else if ("power".equals(role)) line.append('P');
                        else if ("conveyor".equals(role)) {
                            int r = Math.floorMod(b.rotation, 4);
                            line.append(r == 0 ? '>' : r == 1 ? '^' : r == 2 ? '<' : 'v');
                        } else if ("wall".equals(role)) line.append('#');
                        else line.append('B');
                    }
                } else if (tile.solid()) {
                    line.append('#');
                } else if (tile.floor().liquidDrop != null) {
                    line.append('~');
                } else if (drop != null) {
                    char ch = Character.toLowerCase(drop.name.charAt(0));
                    line.append(ch);
                    legend.put(String.valueOf(ch), "ore:" + drop.name);
                } else {
                    line.append('.');
                }
            }
            gridRows.add("y=" + ty + ": " + line);
        }
        Jval ores = Jval.newArray();
        for (Map.Entry<String, double[]> e : oreStats.entrySet()) {
            double[] st = e.getValue();
            ores.add(Jval.newObject()
                    .put("item", e.getKey())
                    .put("hardness", (int) st[4])
                    .put("tiles", (int) st[0])
                    .put("drillableTiles", (int) st[1])
                    .put("center", Jval.newObject()
                            .put("x", Math.round((st[2] / st[0]) * 10.0) / 10.0)
                            .put("y", Math.round((st[3] / st[0]) * 10.0) / 10.0)));
        }
        mod.reply(command, Jval.newObject()
                .put("format", "grid")
                .put("origin", Jval.newObject().put("x", gx0).put("y", gy0))
                .put("width", gx1 - gx0 + 1)
                .put("height", gy1 - gy0 + 1)
                .put("legend", legend)
                .put("grid", gridRows)
                .put("ores", ores)
                .put("buildings", buildings)
                .put("truncated", radius > gridRadius));
    }

    void handleGetMapManifest(ProbeMod.Command command, Jval request, String op) {
        boolean refresh = request.getBool("refresh", false);
        String format = request.getString("format", "raw-v3");
        if (refresh) {
            mod.refreshMapSnapshotIfStale(10L);
        } else if (mod.mapRevision == 0) {
            mod.captureMapSnapshot((long) Vars.state.tick);
        }
        MapSnapshot snapshot = mod.findMapSnapshot(mod.mapRevision);
        if (snapshot == null) {
            mod.replyError(command, "map_not_ready", "Map snapshot is not ready");
            return;
        }
        String baseUrl = mod.dataBaseUrl;
        Jval manifest = "raw-v1".equals(format) || "v1".equals(format)
                ? snapshot.manifest(baseUrl)
                : "raw-v2".equals(format) || "v2".equals(format)
                ? snapshot.manifestV2(baseUrl)
                : snapshot.manifestV3(baseUrl);
        Jval presentOres = Jval.newArray();
        if (Vars.indexer != null) {
            for (Item ore : Vars.indexer.getAllPresentOres()) {
                if (ore != null) presentOres.add(ore.name);
            }
        }
        manifest.put("presentOres", presentOres);
        int totalTiles = Math.max(1, snapshot.width * snapshot.height);
        int discoveredTiles = 0;
        for (short f : snapshot.flags) {
            if ((f & 32) != 0) discoveredTiles++;
        }
        manifest.put("exploredRatio", discoveredTiles / (float) totalTiles);
        mod.reply(command, manifest);
        return;
    }

    void handleGetContext(ProbeMod.Command command, Jval request, String op) {
        String detail = request.getString("detail", "summary");
        if (!"summary".equals(detail) && !"normal".equals(detail) && !"full".equals(detail)) {
            mod.replyError(command, "bad_request", "detail must be summary, normal, or full");
            return;
        }
        int radius = Math.max(0, request.getInt("radius", 0));
        int since = Math.max(0, request.getInt("since", 0));
        boolean includeEnemies = request.getBool("includeEnemies", false);
        int maxUnits = Math.max(1, Math.min(64, request.getInt("maxUnits", 20)));
        int maxBytes = Math.max(0, Math.min(65536, request.getInt("maxBytes", 0)));
        mod.reply(command, mod.context(detail, radius, since, includeEnemies, maxUnits, maxBytes));
        return;
    }

    void handleGetActionResult(ProbeMod.Command command, Jval request, String op) {
        String opId = request.getString("opId", "");
        ProbeMod.Op result = mod.ops.get(opId);
        if (result == null) {
            mod.replyError(command, "op_not_found", "Unknown opId " + opId);
            return;
        }
        mod.refreshPlanOp(result);
        mod.reply(command, result.toJson().put("paused", mod.pausedState));
        return;
    }

    void handleGetActionLog(ProbeMod.Command command, Jval request, String op) {
        int limit = Math.max(1, Math.min(128, request.getInt("limit", 50)));
        Jval actions = Jval.newArray();
        int count = 0;
        for (ProbeMod.Op entry : mod.ops.values()) {
            if (count++ >= limit) break;
            actions.add(entry.toJson().put("createdTick", entry.createdTick));
        }
        mod.reply(command, Jval.newObject().put("actions", actions).put("count", mod.ops.size()));
        return;
    }

    void handleGetEvents(ProbeMod.Command command, Jval request, String op) {
        long since = request.getLong("since", 0L);
        int limit = Math.max(1, Math.min(200, request.getInt("limit", 50)));
        boolean summary = request.getBool("summary", false);
        Jval types = request.get("types");
        Jval events = Jval.newArray();
        Jval byType = Jval.newObject();
        int total = 0;
        long next = since;
        long oldest;
        boolean hasMore = false;
        synchronized (mod.eventLog) {
            oldest = mod.eventLog.isEmpty() ? 0L : mod.eventLog.first().getLong("id", 0L);
            for (Jval event : mod.eventLog) {
                long id = event.getLong("id", 0L);
                if (id <= since) continue;
                if (types != null && types.isArray()) {
                    String eventType = event.get("type") == null ? "" : event.get("type").asString();
                    boolean allowed = false;
                    for (Jval type : types.asArray()) {
                        if (eventType.equals(type.asString())) {
                            allowed = true;
                            break;
                        }
                    }
                    if (!allowed) continue;
                }
                if (summary) {
                    total++;
                    String eventType = event.get("type") == null ? "unknown" : event.get("type").asString();
                    Jval count = byType.get(eventType);
                    byType.put(eventType, (count == null ? 0 : count.asInt()) + 1);
                    next = id;
                } else {
                    if (events.asArray().size >= limit) {
                        hasMore = true;
                        break;
                    }
                    events.add(event);
                    next = id;
                }
            }
        }
        int dropped = since < oldest - 1 ? (int) (oldest - 1 - since) : 0;
        if (summary) {
            Jval data = Jval.newObject()
                    .put("summary", Jval.newObject().put("total", total).put("byType", byType))
                    .put("next", next)
                    .put("dropped", dropped)
                    .put("ref", "obs://events/rev/" + next)
                    .put("hasMore", false);
            data.put("bytes", data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length);
            mod.reply(command, data);
        } else {
            mod.reply(command, Jval.newObject()
                    .put("events", events)
                    .put("next", next)
                    .put("dropped", dropped)
                    .put("hasMore", hasMore));
        }
        return;
    }

    void handleGetContent(ProbeMod.Command command, Jval request, String op) {
        String type = request.getString("type", "all");
        String query = request.getString("query", "");
        String role = request.getString("role", "");
        boolean unlockedOnly = request.getBool("unlockedOnly", false);
        int offset = Math.max(0, request.getInt("offset", 0));
        int limit = Math.max(0, Math.min(2000, request.getInt("limit", 0)));
        if (!"all".equals(type) && !"blocks".equals(type) && !"units".equals(type)
                && !"items".equals(type) && !"liquids".equals(type)) {
            mod.replyError(command, "bad_request",
                    "Unknown content type '" + type + "'; expected all|blocks|units|items|liquids");
            return;
        }
        mod.reply(command, mod.contentJson(type, query, role, unlockedOnly, offset, limit));
        return;
    }

    void handleGetConfigSchema(ProbeMod.Command command, Jval request, String op) {
        String blockName = request.getString("block", "");
        Block block = Vars.content.block(blockName);
        if (block == null) {
            mod.replyError(command, "not_found", "Unknown block " + blockName);
            return;
        }
        Jval fields = Jval.newArray();
        Jval plans = Jval.newArray();
        String note = "";
        boolean configReadable = false;

        if (block instanceof Sorter || block instanceof Unloader || block instanceof ItemSource) {
            Jval values = Jval.newArray();
            for (Item item : Vars.content.items()) values.add(item.name);
            fields.add(Jval.newObject().put("key", "value").put("type", "item").put("values", values)
                    .put("writeShape", "{\"item\":\"<name>\"} or a plain item name, or null to clear"));
            configReadable = true;
        } else if (block instanceof LiquidSource) {
            Jval values = Jval.newArray();
            for (Liquid liquid : Vars.content.liquids()) values.add(liquid.name);
            fields.add(Jval.newObject().put("key", "value").put("type", "liquid").put("values", values)
                    .put("writeShape", "{\"liquid\":\"<name>\"} or null to clear"));
            configReadable = true;
        } else if (block instanceof SwitchBlock) {
            fields.add(Jval.newObject().put("key", "enabled").put("type", "boolean"));
            configReadable = true;
        } else if (block instanceof MessageBlock) {
            fields.add(Jval.newObject().put("key", "text").put("type", "string"));
            configReadable = true;
        } else if (block instanceof LogicBlock logicBlock) {
            fields.add(Jval.newObject().put("key", "code").put("type", "string")
                    .put("description", "Logic processor source code"));
            fields.add(Jval.newObject().put("key", "links").put("type", "object")
                    .put("description", "Optional link edits: {add?:[{x,y}], remove?:[{x,y}], set?:[{x,y}]} in absolute tile coordinates"));
            note = "Logic range is " + mod.tileOf(logicBlock.range) + " tiles. get_tile returns plaintext logic.code and logic.links.";
            configReadable = true;
        } else if (block instanceof PowerNode node) {
            fields.add(Jval.newObject().put("key", "value").put("type", "point")
                    .put("description", "Absolute tile {x,y} to toggle a link, or [{x,y},...] to replace all links"));
            note = "PowerNode laserRange is " + node.laserRange + " tiles, maxNodes=" + node.maxNodes + ". API converts absolute tile coords automatically.";
            configReadable = true;
        } else if (block instanceof ItemBridge bridge) {
            fields.add(Jval.newObject().put("key", "value").put("type", "point")
                    .put("description", "Absolute target tile {x,y} to link to, or null to unlink"));
            note = "ItemBridge max range is " + bridge.range + " tiles. API converts absolute tile coords automatically.";
            configReadable = true;
        } else if (block instanceof MassDriver driver) {
            fields.add(Jval.newObject().put("key", "value").put("type", "point")
                    .put("description", "Absolute target tile {x,y} to link to, or null to unlink"));
            note = "MassDriver max range is " + mod.tileOf(driver.range) + " tiles. API converts absolute tile coords automatically.";
            configReadable = true;
        } else if (block instanceof UnitFactory factory) {
            for (int i = 0; i < factory.plans.size; i++) {
                UnitFactory.UnitPlan plan = factory.plans.get(i);
                if (plan == null || plan.unit == null) continue;
                plans.add(Jval.newObject()
                        .put("index", i)
                        .put("unit", plan.unit.name)
                        .put("requirements", mod.stacksJson(plan.requirements))
                        .put("time", plan.time)
                        .put("available", plan.unit.unlockedNowHost() && !plan.unit.isBanned()));
            }
            fields.add(Jval.newObject()
                    .put("key", "value")
                    .put("type", "integer")
                    .put("description", "current UnitFactory plan index")
                    .put("values", plans));
            configReadable = true;
        } else if (block instanceof Reconstructor reconstructor) {
            for (UnitType[] pair : reconstructor.upgrades) {
                if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) continue;
                plans.add(Jval.newObject()
                        .put("base", pair[0].name)
                        .put("upgrade", pair[1].name)
                        .put("available", pair[1].unlockedNowHost() && !pair[1].isBanned()));
            }
            note = "Reconstructor accepts a UnitPayload and upgrades it through the fixed upgrades table; it is not a selectable production plan.";
            configReadable = block.configurable;
        } else if (block instanceof UnitAssembler assembler) {
            for (UnitAssembler.AssemblerUnitPlan plan : assembler.plans) {
                if (plan == null || plan.unit == null) continue;
                plans.add(Jval.newObject()
                        .put("unit", plan.unit.name)
                        .put("requirements", mod.stacksJson(plan.itemReq))
                        .put("payloadRequirements", mod.payloadStacksJson(plan.requirements))
                        .put("liquids", mod.liquidStacksJson(plan.liquidReq))
                        .put("time", plan.time));
            }
            note = "UnitAssembler is an Erekir multi-block plan; this endpoint lists plans only, not a queue.";
            configReadable = block.configurable;
        } else if (block.configurable) {
            fields.add(Jval.newObject().put("key", "value").put("type", "unknown")
                    .put("description", "Block is configurable in engine; pass string/number/boolean/null/{item}/{liquid}/{block}/{unit}/{x,y}"));
            configReadable = true;
        }

        mod.reply(command, Jval.newObject()
                .put("block", block.name)
                .put("configurable", block.configurable)
                .put("configReadable", configReadable)
                .put("fields", fields)
                .put("plans", plans)
                .put("note", note));
        return;
    }

    void handleGetTile(ProbeMod.Command command, Jval request, String op) {
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        var tile = Vars.world.tile(x, y);
        boolean discovered = mod.tileDiscovered(x, y);
        boolean visible = mod.tileVisible(x, y);
        Jval data = Jval.newObject()
                .put("x", x)
                .put("y", y)
                .put("discovered", discovered)
                .put("hidden", !visible);
        if (!discovered) {
            data.put("block", "hidden").put("team", -1);
            mod.reply(command, data);
            return;
        }
        Item tileDrop = tile.drop();
        data.put("floor", tile.floor().name)
                .put("floorAttributes", ProbeMod.floorAttributesJson(tile.floor()))
                .put("overlay", tile.overlay().name)
                .put("liquid", tile.floor().liquidDrop == null ? "" : tile.floor().liquidDrop.name)
                .put("drop", tileDrop == null ? "" : tileDrop.name)
                .put("dropHardness", tileDrop == null ? -1 : tileDrop.hardness);
        if (!visible) {
            data.put("block", "hidden").put("team", -1).put("solid", false);
            mod.reply(command, data);
            return;
        }
        data.put("drillable", tile.block() == Blocks.air && tileDrop != null);
        Team viewer = mod.assistant != null ? mod.assistant.team : tile.team();
        Block block = tile.block();
        data.put("block", block.name)
                .put("team", tile.team().id)
                .put("solid", tile.solid())
                .put("breakable", Build.validBreak(viewer, tile.x, tile.y))
                .put("blockBreakable", block.breakable)
                .put("destructible", block.destructible)
                .put("alwaysReplace", block.alwaysReplace)
                .put("replaceable", block.replaceable)
                .put("synthetic", tile.synthetic())
                .put("blockType", tile.build instanceof ConstructBlock.ConstructBuild ? "construction"
                        : tile.build != null ? "building"
                        : block.breakable ? "breakable_prop"
                        : block.alwaysReplace ? "replaceable_terrain" : "terrain")
                .put("spawnZone", mod.spawnZoneJson(tile.worldx(), tile.worldy()));
        if (tile.build instanceof ConstructBlock.ConstructBuild construction) {
            data.put("constructing", !construction.activeDeconstruct)
                    .put("deconstructing", construction.activeDeconstruct)
                    .put("targetBlock", construction.current == null ? "air" : construction.current.name)
                    .put("previousBlock", construction.previous == null ? "air" : construction.previous.name)
                    .put("constructionProgress", construction.progress);
        }
        String queriedBlock = request.getString("block", "");
        if (!queriedBlock.isEmpty()) {
            Block placement = Vars.content.block(queriedBlock);
            if (placement == null) {
                mod.replyError(command, "not_found", "Unknown block " + queriedBlock);
                return;
            }
            int rotation = request.getInt("rotation", 0);
            boolean canPlace = Build.validPlace(placement, mod.assistant != null ? mod.assistant.team : tile.team(), x, y, rotation);
            String preflightReason = canPlace ? "" : mod.placementReason(tile, placement, mod.assistant != null ? mod.assistant.team : tile.team());
            data.put("canPlace", canPlace)
                    .put("placeReason", preflightReason);
            if (!canPlace) data.put("placeDetail", mod.placementDetail(tile, placement, mod.assistant != null ? mod.assistant.team : tile.team()));
        }
        if (tile.build != null) {
            data.put("health", tile.build.health);
            data.put("maxHealth", tile.build.maxHealth);
            data.put("rotation", tile.build.rotation);
            if (tile.build.power != null && tile.build.power.graph != null) {
                data.put("powerNetId", tile.build.power.graph.getID());
            }
            int outputRotation = Math.floorMod(tile.build.rotation, 4);
            Point2 output = Geometry.d4(outputRotation);
            data.put("outputTile", Jval.newObject()
                    .put("x", tile.x + output.x)
                    .put("y", tile.y + output.y));
            data.put("efficiency", tile.build.efficiency);
            data.put("progress", tile.build.progress());
            data.put("warmup", tile.build.warmup());
            data.put("enabled", tile.build.enabled);
            if (tile.build.items != null) {
                Jval items = Jval.newArray();
                for (Item item : Vars.content.items()) {
                    int amount = tile.build.items.get(item);
                    if (amount > 0) {
                        items.add(Jval.newObject().put("item", item.name).put("amount", amount));
                    }
                }
                data.put("items", items);
            }
            if (tile.build.liquids != null) {
                Jval liquidItems = Jval.newArray();
                for (Liquid liquid : Vars.content.liquids()) {
                    float amount = tile.build.liquids.get(liquid);
                    if (amount > 0f) {
                        liquidItems.add(Jval.newObject()
                                .put("liquid", liquid.name)
                                .put("amount", amount)
                                .put("capacity", tile.build.block.liquidCapacity));
                    }
                }
                data.put("liquidItems", liquidItems);
            }
            if (tile.build instanceof Turret.TurretBuild turret) {
                data.put("ammoTotal", turret.totalAmmo);
            }
            Object config = tile.build.config();
            if (config != null) {
                data.put("config", mod.jsonConfig(config));
            }
            if (tile.build instanceof LogicBlock.LogicBuild logic) {
                data.put("logic", mod.logicBuildJson(logic));
            }
            if (tile.build instanceof UnitFactory.UnitFactoryBuild factoryBuild) {
                data.put("factory", mod.unitFactoryStatusJson(factoryBuild));
            }
            if (tile.build instanceof ItemBridge.ItemBridgeBuild bridge) {
                Jval incomingTiles = Jval.newArray();
                for (int i = 0; i < bridge.incoming.size; i++) {
                    int packed = bridge.incoming.items[i];
                    if (packed != -1) {
                        Point2 p = Point2.unpack(packed);
                        incomingTiles.add(Jval.newObject().put("x", p.x).put("y", p.y));
                    }
                }
                if (bridge.link != -1) {
                    Point2 linkPos = Point2.unpack(bridge.link);
                    data.put("linkTile", Jval.newObject().put("x", linkPos.x).put("y", linkPos.y));
                } else {
                    data.put("linkTile", Jval.NULL);
                }
                data.put("incomingTiles", incomingTiles);
            }
            if (tile.build instanceof MassDriver.MassDriverBuild driver) {
                if (driver.link != -1) {
                    Point2 linkPos = Point2.unpack(driver.link);
                    data.put("linkTile", Jval.newObject().put("x", linkPos.x).put("y", linkPos.y));
                } else {
                    data.put("linkTile", Jval.NULL);
                }
            }
            data.put("entity", mod.entityJson(tile.build)).put("building", mod.buildingJson(tile.build));
        }
        mod.reply(command, data);
        return;
    }

    void handleGetWaveInfo(ProbeMod.Command command, Jval request, String op) {
        if (Vars.spawner == null || Vars.state.rules == null) {
            mod.replyError(command, "not_ready", "World is not loaded");
            return;
        }
        int fromWave = Math.max(1, request.getInt("fromWave", Math.max(1, Vars.state.wave)));
        int count = Math.max(1, Math.min(20, request.getInt("count", 5)));
        boolean includeRawGroups = request.getBool("includeRawGroups", false);

        Seq<Tile> spawnTiles = Vars.spawner.getSpawns();
        boolean spawnsShown = !Vars.state.rules.hideSpawns;
        Jval spawns = Jval.newArray();
        int hidden = 0;
        for (Tile tile : spawnTiles) {
            if (tile == null) continue;
            boolean discovered = mod.tileDiscovered(tile.x, tile.y);
            boolean visible = mod.tileVisible(tile.x, tile.y);
            boolean exposed = !mod.fogActive() || spawnsShown || visible;
            if (!exposed) {
                hidden++;
                continue;
            }
            spawns.add(Jval.newObject()
                    .put("x", tile.x)
                    .put("y", tile.y)
                    .put("team", Vars.state.rules.waveTeam == null ? -1 : Vars.state.rules.waveTeam.id)
                    .put("teamName", Vars.state.rules.waveTeam == null ? "" : Vars.state.rules.waveTeam.name)
                    .put("overlay", tile.overlay() == null ? "" : tile.overlay().name)
                    .put("discovered", discovered)
                    .put("visible", visible)
                    .put("hidden", !visible));
        }

        Jval upcomingWaves = Jval.newArray();
        Seq<mindustry.game.SpawnGroup> spawnGroups = Vars.state.rules.spawns;
        for (int w = fromWave; w < fromWave + count; w++) {
            int totalUnits = 0;
            boolean hasAir = false;
            boolean hasGround = false;
            boolean hasGuardian = false;
            Jval groups = Jval.newArray();
            if (spawnGroups != null) {
                for (mindustry.game.SpawnGroup group : spawnGroups) {
                    if (group == null || group.type == null) continue;
                    if (!group.canSpawn(w - 1)) continue;
                    int spawned = group.getSpawned(w - 1);
                    if (spawned <= 0) continue;
                    boolean flying = group.type.flying;
                    boolean guardian = group.effect == mindustry.content.StatusEffects.boss;
                    totalUnits += spawned;
                    if (flying) hasAir = true; else hasGround = true;
                    if (guardian) hasGuardian = true;
                    Jval g = Jval.newObject()
                            .put("unit", group.type.name)
                            .put("count", spawned)
                            .put("flying", flying)
                            .put("targetAir", group.type.targetAir)
                            .put("targetGround", group.type.targetGround)
                            .put("health", group.type.health)
                            .put("shield", group.getShield(w - 1))
                            .put("effect", group.effect == null ? "" : group.effect.name)
                            .put("guardian", guardian);
                    if (group.spawn != -1 && (!mod.fogActive() || spawnsShown)) {
                        Point2 sp = Point2.unpack(group.spawn);
                        g.put("spawnTile", Jval.newObject().put("x", sp.x).put("y", sp.y));
                    }
                    groups.add(g);
                }
            }
            upcomingWaves.add(Jval.newObject()
                    .put("wave", w)
                    .put("totalUnits", totalUnits)
                    .put("hasAir", hasAir)
                    .put("hasGround", hasGround)
                    .put("hasGuardian", hasGuardian)
                    .put("groups", groups));
        }

        Jval response = Jval.newObject()
                .put("currentWave", Vars.state.wave)
                .put("waveTimer", Vars.state.rules.waveTimer)
                .put("waveSeconds", Vars.state.wavetime / 60f)
                .put("spawns", spawns)
                .put("count", spawns.asArray().size)
                .put("returned", spawns.asArray().size)
                .put("total", spawnTiles.size)
                .put("hidden", hidden)
                .put("showSpawns", spawnsShown)
                .put("hideSpawns", Vars.state.rules.hideSpawns)
                .put("fog", mod.fogActive())
                .put("waveTeam", Vars.state.rules.waveTeam == null ? -1 : Vars.state.rules.waveTeam.id)
                .put("waveTeamName", Vars.state.rules.waveTeam == null ? "" : Vars.state.rules.waveTeam.name)
                .put("dropZoneRadius", mod.tileOf(Vars.state.rules.dropZoneRadius))
                .put("enemyCoreBuildRadius", mod.tileOf(Vars.state.rules.enemyCoreBuildRadius))
                .put("polygonCoreProtection", Vars.state.rules.polygonCoreProtection)
                .put("upcomingWaves", upcomingWaves)
                .put("unit", "tile")
                .put("source", "WaveSpawner.getSpawns+Rules.spawns")
                .put("coordinateNote", "all coordinates and radii are tile units");

        if (includeRawGroups) {
            Jval rawGroups = Jval.newArray();
            if (spawnGroups != null) {
                for (mindustry.game.SpawnGroup group : spawnGroups) {
                    if (group == null || group.type == null) continue;
                    Jval rg = Jval.newObject()
                            .put("unit", group.type.name)
                            .put("begin", group.begin)
                            .put("end", group.end)
                            .put("spacing", group.spacing)
                            .put("unitAmount", group.unitAmount)
                            .put("unitScaling", group.unitScaling)
                            .put("max", group.max)
                            .put("shields", group.shields)
                            .put("shieldScaling", group.shieldScaling)
                            .put("effect", group.effect == null ? "" : group.effect.name)
                            .put("spawn", group.spawn);
                    rawGroups.add(rg);
                }
            }
            response.put("rawGroups", rawGroups);
        }
        mod.reply(command, response);
        return;
    }

    private static final class ResourceBucket {
        final String kind;
        final String resource;
        final int bucketX;
        final int bucketY;
        int totalTiles;
        int drillableTiles;
        int dropHardness = -1;
        double sumX;
        double sumY;
        double attrSum;
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int sampleX;
        int sampleY;
        double distance;

        ResourceBucket(String kind, String resource, int bucketX, int bucketY) {
            this.kind = kind;
            this.resource = resource;
            this.bucketX = bucketX;
            this.bucketY = bucketY;
        }
    }

    void handleFindResources(ProbeMod.Command command, Jval request, String op) {
        if (Vars.world == null || Vars.world.tiles == null) {
            mod.replyError(command, "not_ready", "World is not loaded");
            return;
        }
        String itemFilter = request.getString("item", "").trim();
        String liquidFilter = request.getString("liquid", "").trim();
        String attrFilter = request.getString("attribute", "").trim();
        boolean includeWallOre = request.getBool("includeWallOre", false);
        int maxClusters = Math.max(1, Math.min(128, request.getInt("maxClusters", 16)));
        boolean overviewMode = itemFilter.isEmpty() && liquidFilter.isEmpty() && attrFilter.isEmpty();

        float refX = mod.assistant != null ? ProbeMod.tileOf(mod.assistant.x) : Vars.world.width() / 2f;
        float refY = mod.assistant != null ? ProbeMod.tileOf(mod.assistant.y) : Vars.world.height() / 2f;
        if (mod.assistant == null && Vars.state.rules != null && Vars.state.rules.defaultTeam.core() != null) {
            var core = Vars.state.rules.defaultTeam.core();
            refX = ProbeMod.tileOf(core.x);
            refY = ProbeMod.tileOf(core.y);
        }
        if (request.get("x") != null && request.get("x").isNumber()) refX = request.getFloat("x", refX);
        if (request.get("y") != null && request.get("y").isNumber()) refY = request.getFloat("y", refY);

        Attribute targetAttr = attrFilter.isEmpty() ? null : Attribute.getOrNull(attrFilter);
        if (!attrFilter.isEmpty() && targetAttr == null) {
            mod.replyError(command, "bad_request", "Unknown attribute: " + attrFilter);
            return;
        }

        Map<String, ResourceBucket> buckets = new LinkedHashMap<>();
        Set<String> presentOres = new HashSet<>();
        Set<String> presentLiquids = new HashSet<>();
        Set<String> presentAttrs = new HashSet<>();

        int w = Vars.world.width();
        int h = Vars.world.height();
        for (int ty = 0; ty < h; ty++) {
            for (int tx = 0; tx < w; tx++) {
                if (!mod.tileDiscovered(tx, ty)) continue;
                final int bx = tx / 8;
                final int by = ty / 8;
                Tile tile = Vars.world.tile(tx, ty);
                if (tile == null) continue;
                var floor = tile.floor();
                boolean visible = mod.tileVisible(tx, ty);
                Item drop = tile.drop();
                boolean isWallOre = tile.overlay() != null && tile.overlay().wallOre;
                if (drop != null && (!isWallOre || includeWallOre)) {
                    presentOres.add(drop.name);
                    if (overviewMode || drop.name.equals(itemFilter)) {
                        String kind = isWallOre ? "wall_ore" : "ore";
                        String key = kind + ":" + drop.name + ":" + bx + ":" + by;
                        ResourceBucket b = buckets.computeIfAbsent(key, k -> new ResourceBucket(kind, drop.name, bx, by));
                        if (b.totalTiles == 0) {
                            b.sampleX = tx;
                            b.sampleY = ty;
                            b.dropHardness = drop.hardness;
                        }
                        b.totalTiles++;
                        if (visible && tile.block() == Blocks.air && !isWallOre) b.drillableTiles++;
                        b.sumX += tx;
                        b.sumY += ty;
                        b.minX = Math.min(b.minX, tx);
                        b.minY = Math.min(b.minY, ty);
                        b.maxX = Math.max(b.maxX, tx);
                        b.maxY = Math.max(b.maxY, ty);
                    }
                }
                if (floor != null && floor.liquidDrop != null) {
                    presentLiquids.add(floor.liquidDrop.name);
                    if (overviewMode || floor.liquidDrop.name.equals(liquidFilter)) {
                        String key = "liquid:" + floor.liquidDrop.name + ":" + bx + ":" + by;
                        ResourceBucket b = buckets.computeIfAbsent(key, k -> new ResourceBucket("liquid", floor.liquidDrop.name, bx, by));
                        if (b.totalTiles == 0) {
                            b.sampleX = tx;
                            b.sampleY = ty;
                        }
                        b.totalTiles++;
                        if (visible && tile.block() == Blocks.air) b.drillableTiles++;
                        b.sumX += tx;
                        b.sumY += ty;
                        b.minX = Math.min(b.minX, tx);
                        b.minY = Math.min(b.minY, ty);
                        b.maxX = Math.max(b.maxX, tx);
                        b.maxY = Math.max(b.maxY, ty);
                    }
                }
                if (floor != null && floor.attributes != null) {
                    if (targetAttr != null) {
                        float val = floor.attributes.get(targetAttr);
                        if (val > 0f) {
                            presentAttrs.add(targetAttr.name);
                            String key = "attribute:" + targetAttr.name + ":" + bx + ":" + by;
                            ResourceBucket b = buckets.computeIfAbsent(key, k -> new ResourceBucket("attribute", targetAttr.name, bx, by));
                            if (b.totalTiles == 0) {
                                b.sampleX = tx;
                                b.sampleY = ty;
                            }
                            b.totalTiles++;
                            if (visible && tile.block() == Blocks.air) b.drillableTiles++;
                            b.attrSum += val;
                            b.sumX += tx;
                            b.sumY += ty;
                            b.minX = Math.min(b.minX, tx);
                            b.minY = Math.min(b.minY, ty);
                            b.maxX = Math.max(b.maxX, tx);
                            b.maxY = Math.max(b.maxY, ty);
                        }
                    } else if (overviewMode) {
                        for (Attribute attr : Attribute.all) {
                            float val = floor.attributes.get(attr);
                            if (val > 0f) {
                                presentAttrs.add(attr.name);
                                String key = "attribute:" + attr.name + ":" + bx + ":" + by;
                                ResourceBucket b = buckets.computeIfAbsent(key, k -> new ResourceBucket("attribute", attr.name, bx, by));
                                if (b.totalTiles == 0) {
                                    b.sampleX = tx;
                                    b.sampleY = ty;
                                }
                                b.totalTiles++;
                                if (visible && tile.block() == Blocks.air) b.drillableTiles++;
                                b.attrSum += val;
                                b.sumX += tx;
                                b.sumY += ty;
                                b.minX = Math.min(b.minX, tx);
                                b.minY = Math.min(b.minY, ty);
                                b.maxX = Math.max(b.maxX, tx);
                                b.maxY = Math.max(b.maxY, ty);
                            }
                        }
                    }
                }
            }
        }

        List<ResourceBucket> list = new ArrayList<>(buckets.values());
        for (ResourceBucket b : list) {
            double cx = b.sumX / b.totalTiles;
            double cy = b.sumY / b.totalTiles;
            b.distance = Math.hypot(cx - refX, cy - refY);
        }
        list.sort(Comparator.comparingDouble(b -> b.distance));

        Jval clusters = Jval.newArray();
        if (overviewMode) {
            Map<String, Integer> perResource = new LinkedHashMap<>();
            for (ResourceBucket b : list) {
                String rk = b.kind + ":" + b.resource;
                int taken = perResource.getOrDefault(rk, 0);
                if (taken >= 3) continue;
                perResource.put(rk, taken + 1);
                clusters.add(bucketToJson(b));
                if (clusters.asArray().size >= maxClusters) break;
            }
        } else {
            for (int i = 0; i < list.size() && i < maxClusters; i++) {
                clusters.add(bucketToJson(list.get(i)));
            }
        }

        Jval oresArr = Jval.newArray();
        for (String s : presentOres) oresArr.add(s);
        Jval liqArr = Jval.newArray();
        for (String s : presentLiquids) liqArr.add(s);
        Jval attrArr = Jval.newArray();
        for (String s : presentAttrs) attrArr.add(s);

        mod.reply(command, Jval.newObject()
                .put("reference", Jval.newObject().put("x", refX).put("y", refY))
                .put("presentOres", oresArr)
                .put("presentLiquids", liqArr)
                .put("presentAttributes", attrArr)
                .put("totalClusters", list.size())
                .put("clusters", clusters));
    }

    private Jval bucketToJson(ResourceBucket b) {
        double cx = b.sumX / b.totalTiles;
        double cy = b.sumY / b.totalTiles;
        Jval json = Jval.newObject()
                .put("kind", b.kind)
                .put("resource", b.resource)
                .put("center", Jval.newObject().put("x", Math.round(cx * 10.0) / 10.0).put("y", Math.round(cy * 10.0) / 10.0))
                .put("sampleTile", Jval.newObject().put("x", b.sampleX).put("y", b.sampleY))
                .put("bounds", Jval.newObject().put("x0", b.minX).put("y0", b.minY).put("x1", b.maxX).put("y1", b.maxY))
                .put("totalTiles", b.totalTiles)
                .put("drillableTiles", b.drillableTiles)
                .put("distance", Math.round(b.distance * 10.0) / 10.0);
        if (b.dropHardness >= 0) json.put("dropHardness", b.dropHardness);
        if ("attribute".equals(b.kind)) json.put("attributeAvg", Math.round((b.attrSum / b.totalTiles) * 100.0) / 100.0);
        return json;
    }

    void handleListBuildings(ProbeMod.Command command, Jval request, String op) {
        String teamMode = request.getString("team", "ally");
        if (!"ally".equals(teamMode) && !"enemy".equals(teamMode) && !"all".equals(teamMode)) {
            mod.replyError(command, "bad_request", "team must be ally, enemy, or all");
            return;
        }
        String blockFilter = request.getString("block", "").toLowerCase();
        String roleFilter = request.getString("role", "").toLowerCase();
        String filterMode = request.getString("filter", "all");
        if (!"all".equals(filterMode) && !"damaged".equals(filterMode) && !"low_ammo".equals(filterMode)
                && !"stalled".equals(filterMode) && !"constructing".equals(filterMode)) {
            mod.replyError(command, "bad_request", "filter must be all, damaged, low_ammo, stalled, or constructing");
            return;
        }
        int offset = Math.max(0, request.getInt("offset", 0));
        int limit = Math.max(1, Math.min(500, request.getInt("limit", 100)));
        boolean hasRef = request.get("x") != null && request.get("x").isNumber()
                && request.get("y") != null && request.get("y").isNumber();
        float refX = hasRef ? request.getFloat("x", 0f) : 0f;
        float refY = hasRef ? request.getFloat("y", 0f) : 0f;

        Team allyTeam = mod.assistant != null ? mod.assistant.team : Vars.state.rules.defaultTeam;
        List<Building> matched = new ArrayList<>();
        Map<String, Integer> byBlock = new LinkedHashMap<>();

        for (Building b : Groups.build) {
            if (b == null || !b.isValid() || !mod.buildingVisible(b)) continue;
            if ("ally".equals(teamMode) && b.team != allyTeam) continue;
            if ("enemy".equals(teamMode) && (b.team == allyTeam || b.team == Team.derelict)) continue;
            if (!blockFilter.isEmpty() && !b.block.name.toLowerCase().contains(blockFilter)) continue;
            String role = ProbeMod.blockRoleStatic(b.block);
            if (!roleFilter.isEmpty() && !roleFilter.equals(role)) continue;
            if ("damaged".equals(filterMode) && b.health >= b.maxHealth) continue;
            if ("low_ammo".equals(filterMode)) {
                if (!(b instanceof Turret.TurretBuild t) || !(b.block instanceof Turret tb) || tb.maxAmmo <= 0) continue;
                if (t.totalAmmo > tb.maxAmmo * 0.25f) continue;
            }
            if ("stalled".equals(filterMode)) {
                if ("wall".equals(role) || "core".equals(role) || "storage".equals(role) || "logic".equals(role)) continue;
                if (!b.block.update || b.efficiency >= 0.05f) continue;
            }
            if ("constructing".equals(filterMode) && !(b instanceof ConstructBlock.ConstructBuild)) continue;
            matched.add(b);
            byBlock.put(b.block.name, byBlock.getOrDefault(b.block.name, 0) + 1);
        }

        if (hasRef) {
            final float fx = refX, fy = refY;
            matched.sort(Comparator.comparingDouble(b -> Math.hypot(ProbeMod.tileOf(b.x) - fx, ProbeMod.tileOf(b.y) - fy)));
        } else {
            matched.sort(Comparator.comparingInt(b -> b.id));
        }

        int total = matched.size();
        int start = Math.min(offset, total);
        int end = Math.min(start + limit, total);
        Jval list = Jval.newArray();
        for (int i = start; i < end; i++) {
            Building b = matched.get(i);
            Jval entry = Jval.newObject()
                    .put("id", b.id)
                    .put("block", b.block.name)
                    .put("role", ProbeMod.blockRoleStatic(b.block))
                    .put("team", b.team.id)
                    .put("x", ProbeMod.tileOf(b.x))
                    .put("y", ProbeMod.tileOf(b.y))
                    .put("tileX", b.tile.x)
                    .put("tileY", b.tile.y)
                    .put("rotation", Math.floorMod(b.rotation, 4))
                    .put("health", b.health)
                    .put("maxHealth", b.maxHealth)
                    .put("efficiency", b.efficiency)
                    .put("enabled", b.enabled);
            if (b instanceof Turret.TurretBuild turret && b.block instanceof Turret tb) {
                entry.put("ammoTotal", turret.totalAmmo).put("maxAmmo", tb.maxAmmo);
            }
            if (b instanceof ConstructBlock.ConstructBuild c) {
                entry.put("targetBlock", c.current == null ? "air" : c.current.name)
                        .put("constructionProgress", c.progress);
            }
            if (b instanceof UnitFactory.UnitFactoryBuild f) {
                entry.put("factory", mod.unitFactoryStatusJson(f));
            }
            list.add(entry);
        }
        Jval byBlockJson = Jval.newObject();
        for (Map.Entry<String, Integer> e : byBlock.entrySet()) byBlockJson.put(e.getKey(), e.getValue());
        mod.reply(command, Jval.newObject()
                .put("buildings", list)
                .put("count", list.asArray().size)
                .put("total", total)
                .put("offset", offset)
                .put("nextOffset", end < total ? end : -1)
                .put("truncated", end < total)
                .put("byBlock", byBlockJson));
    }

    void handleGetSpawns(ProbeMod.Command command, Jval request, String op) {
        handleGetWaveInfo(command, request, op);
    }

    void handleGetCapabilities(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        UnitType type = mod.assistant.type;
        Jval weapons = Jval.newArray();
        for (var weapon : type.weapons) {
            weapons.add(Jval.newObject()
                    .put("name", weapon.name)
                    .put("range", mod.tileOf(weapon.range()))
                    .put("reloadTicks", weapon.reload)
                    .put("damage", weapon.bullet == null ? 0f : weapon.bullet.damage)
                    .put("dpsEstimate", mod.safeWeaponDps(weapon)));
        }
        Jval commands = Jval.newArray();
        for (var unitCommand : type.commands) {
            commands.add(unitCommand.name);
        }
        Jval abilities = Jval.newArray();
        if (type.abilities != null) {
            for (var ability : type.abilities) {
                abilities.add(ability == null ? "unknown" : ability.getClass().getSimpleName());
            }
        }
        Jval data = Jval.newObject()
                .put("unitId", mod.assistant.id)
                .put("type", type.name)
                .put("abilities", abilities)
                .put("controlMode", mod.controllingBuilding ? "building" : "unit")
                .put("health", mod.assistant.health)
                .put("maxHealth", mod.assistant.maxHealth)
                .put("speed", type.speed)
                .put("speedTilesPerSec", type.speed * 60f / Vars.tilesize)
                .put("transferRangeTiles", mod.tileOf(Vars.itemTransferRange))
                .put("flying", type.flying)
                .put("buildSpeed", type.buildSpeed)
                .put("buildRange", mod.tileOf(type.buildRange))
                .put("mineSpeed", type.mineSpeed)
                .put("mineTier", type.mineTier)
                .put("mineRange", mod.tileOf(type.mineRange))
                .put("itemCapacity", type.itemCapacity)
                .put("payloadCapacity", type.payloadCapacity)
                .put("canBoost", type.canBoost)
                .put("weapons", weapons)
                .put("commands", commands)
                .put("canBuild", type.buildSpeed > 0)
                .put("canHeal", type.canHeal)
                .put("canMine", type.mineTier >= 0)
                .put("canAttack", type.weapons.size > 0)
                .put("canPossess", !mod.assistant.dead);
        mod.reply(command, data);
        return;
    }

    void handleQueryArea(ProbeMod.Command command, Jval request, String op) {
        if (request.get("x") == null || !request.get("x").isNumber()
                || request.get("y") == null || !request.get("y").isNumber()) {
            mod.replyError(command, "bad_request", "query_area requires numeric top-level x/y in tile units, not nested args");
            return;
        }
        float x = request.getFloat("x", 0f);
        float y = request.getFloat("y", 0f);
        float requestedRadius = request.getFloat("radius", 20f);
        // Public coordinates are tile units. Keep one oversized query from
        // freezing the game thread; 32 tiles is the same old 256 px cap.
        float radius = Math.max(0f, Math.min(32f, requestedRadius));
        float worldX = mod.worldOf(x);
        float worldY = mod.worldOf(y);
        float worldRadius = mod.worldOf(radius);
        int maxUnits = Math.max(1, Math.min(64, request.getInt("maxUnits", 64)));
        int maxBuildings = Math.max(1, Math.min(256, request.getInt("maxBuildings", 64)));
        int cursorX = Integer.MIN_VALUE, cursorY = Integer.MIN_VALUE;
        Jval cursor = request.get("cursor");
        if (cursor != null && cursor.isObject()) {
            Jval cx = cursor.get("x"), cy = cursor.get("y");
            if (cx != null && cx.isNumber() && cy != null && cy.isNumber()) {
                cursorX = cx.asInt();
                cursorY = cy.asInt();
            }
        }
        boolean includeUnits = request.getBool("includeUnits", true);
        boolean includeBuildings = request.getBool("includeBuildings", true);
        boolean includeEnemies = request.getBool("includeEnemies", false);
        boolean fullDetail = "full".equals(request.getString("detail", ""));
        Team team = mod.assistant != null ? mod.assistant.team : Vars.state.rules.defaultTeam;
        Jval units = Jval.newArray();
        boolean unitsTruncated = false;
        if (includeUnits) {
            for (Unit unit : mindustry.gen.Groups.unit) {
                if (!includeEnemies && unit.team != team) continue;
                if (!mod.unitVisible(unit)) continue;
                if (Math.hypot(unit.x - worldX, unit.y - worldY) > worldRadius) continue;
                if (units.asArray().size >= maxUnits) {
                    unitsTruncated = true;
                    break;
                }
                Jval entry = Jval.newObject()
                        .put("id", unit.id)
                        .put("type", unit.type.name)
                        .put("team", unit.team.id)
                        .put("x", mod.tileOf(unit.x))
                        .put("y", mod.tileOf(unit.y))
                        .put("health", unit.health)
                        .put("maxHealth", unit.maxHealth)
                        .put("dead", unit.dead)
                        .put("entity", mod.entityJson(unit));
                if (fullDetail) entry.put("unit", mod.unitJson(unit));
                units.add(entry);
            }
        }

        Jval buildings = Jval.newArray();
        boolean buildingsTruncated = false;
        Jval nextBuilding = null;
        if (includeBuildings) {
            int tileX = Vars.world.toTile(worldX);
            int tileY = Vars.world.toTile(worldY);
            int tileRadius = (int) Math.ceil(radius);
            outer:
            for (int dy = -tileRadius; dy <= tileRadius; dy++) {
                for (int dx = -tileRadius; dx <= tileRadius; dx++) {
                    Tile tile = Vars.world.tile(tileX + dx, tileY + dy);
                    Building building = tile == null ? null : tile.build;
                    if (building == null || (!includeEnemies && building.team != team)) continue;
                    if (!mod.buildingVisible(building)) continue;
                    if (tile.x != building.tile.x || tile.y != building.tile.y) continue;
                    if (cursorX != Integer.MIN_VALUE
                            && (tile.y < cursorY || (tile.y == cursorY && tile.x < cursorX))) continue;
                    if (Math.hypot(building.x - worldX, building.y - worldY) > worldRadius) continue;
                    if (buildings.asArray().size >= maxBuildings) {
                        buildingsTruncated = true;
                        nextBuilding = Jval.newObject()
                                .put("x", tile.x)
                                .put("y", tile.y)
                                .put("unit", "tile");
                        break outer;
                    }
                    Jval entry = Jval.newObject()
                            .put("id", building.id)
                            .put("block", building.block.name)
                            .put("team", building.team.id)
                            .put("x", mod.tileOf(building.x))
                            .put("y", mod.tileOf(building.y))
                            .put("tileX", building.tile.x)
                            .put("tileY", building.tile.y)
                            .put("health", building.health)
                            .put("maxHealth", building.maxHealth)
                            .put("rotation", building.rotation);
                    if (building.items != null) {
                        Jval items = Jval.newArray();
                        for (Item item : Vars.content.items()) {
                            int amount = building.items.get(item);
                            if (amount > 0) {
                                items.add(Jval.newObject().put("item", item.name).put("amount", amount));
                            }
                        }
                        entry.put("itemList", items);
                    }
                    if (building instanceof Turret.TurretBuild turret) {
                        entry.put("ammoTotal", turret.totalAmmo);
                    }
                    entry.put("blockType", building instanceof ConstructBlock.ConstructBuild ? "construction" : "building");
                    if (building instanceof ConstructBlock.ConstructBuild construction) {
                        entry.put("targetBlock", construction.current == null ? "air" : construction.current.name)
                                .put("constructing", !construction.activeDeconstruct)
                                .put("deconstructing", construction.activeDeconstruct)
                                .put("constructionProgress", construction.progress);
                    }
                    entry.put("entity", mod.entityJson(building));
                    if (fullDetail) entry.put("building", mod.buildingJson(building));
                    buildings.add(entry);
                }
            }
        }

        mod.reply(command, Jval.newObject()
                .put("x", x)
                .put("y", y)
                .put("requestedRadius", requestedRadius)
                .put("radius", radius)
                .put("truncated", Jval.newObject()
                        .put("radius", requestedRadius > radius)
                        .put("units", unitsTruncated)
                        .put("buildings", buildingsTruncated)
                        .put("next", nextBuilding))
                .put("units", units)
                .put("buildings", buildings));
        return;
    }

    void handleGetArea(ProbeMod.Command command, Jval request, String op) {
        if (request.get("x") == null || !request.get("x").isNumber()
                || request.get("y") == null || !request.get("y").isNumber()) {
            mod.replyError(command, "bad_request", "get_area requires numeric top-level x/y in tile units, not nested args");
            return;
        }
        float x = request.getFloat("x", 0f);
        float y = request.getFloat("y", 0f);
        int radius = Math.max(1, Math.min(24, request.getInt("radius", 6)));
        int tileX = Vars.world.toTile(mod.worldOf(x));
        int tileY = Vars.world.toTile(mod.worldOf(y));
        int maxTiles = Math.max(1, Math.min(512, request.getInt("maxTiles", 256)));
        int cursorX = Integer.MIN_VALUE, cursorY = Integer.MIN_VALUE;
        Jval cursor = request.get("cursor");
        if (cursor != null && cursor.isObject()) {
            Jval cx = cursor.get("x"), cy = cursor.get("y");
            if (cx != null && cx.isNumber() && cy != null && cy.isNumber()) {
                cursorX = cx.asInt();
                cursorY = cy.asInt();
            }
        }
        Jval tiles = Jval.newArray();
        boolean truncated = false;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        int nextX = 0, nextY = 0;
        outer:
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                Tile tile = Vars.world.tile(tileX + dx, tileY + dy);
                if (tile == null) continue;
                if (cursorX != Integer.MIN_VALUE && (tile.y < cursorY || (tile.y == cursorY && tile.x < cursorX))) continue;
                if (tiles.asArray().size >= maxTiles) {
                    truncated = true;
                    nextX = tileX + dx;
                    nextY = tileY + dy;
                    break outer;
                }
                boolean discovered = mod.tileDiscovered(tile.x, tile.y);
                boolean visible = mod.tileVisible(tile.x, tile.y);
                Jval entry = Jval.newObject()
                        .put("x", tile.x)
                        .put("y", tile.y)
                        .put("discovered", discovered)
                        .put("hidden", !visible);
                if (!discovered) {
                    entry.put("block", "hidden").put("team", -1);
                    tiles.add(entry);
                    minX = Math.min(minX, tile.x);
                    minY = Math.min(minY, tile.y);
                    maxX = Math.max(maxX, tile.x);
                    maxY = Math.max(maxY, tile.y);
                    continue;
                }
                Item drop = tile.drop();
                entry.put("floor", tile.floor().name)
                        .put("floorAttributes", ProbeMod.floorAttributesJson(tile.floor()))
                        .put("overlay", tile.overlay().name)
                        .put("liquid", tile.floor().liquidDrop == null ? "" : tile.floor().liquidDrop.name)
                        .put("drop", drop == null ? "" : drop.name)
                        .put("dropHardness", drop == null ? -1 : drop.hardness);
                if (!visible) {
                    entry.put("block", "hidden").put("team", -1).put("solid", false);
                    tiles.add(entry);
                    minX = Math.min(minX, tile.x);
                    minY = Math.min(minY, tile.y);
                    maxX = Math.max(maxX, tile.x);
                    maxY = Math.max(maxY, tile.y);
                    continue;
                }
                entry.put("drillable", tile.block() == Blocks.air && drop != null)
                        .put("block", tile.block().name)
                        .put("team", tile.team().id)
                        .put("solid", tile.solid());
                if (tile.build != null) {
                    entry.put("rotation", Math.floorMod(tile.build.rotation, 4));
                    if (tile.build.items != null) {
                        Jval items = Jval.newArray();
                        for (Item item : Vars.content.items()) {
                            int amount = tile.build.items.get(item);
                            if (amount > 0) {
                                items.add(Jval.newObject().put("item", item.name).put("amount", amount));
                            }
                        }
                        entry.put("items", items);
                    }
                    if (tile.build instanceof Turret.TurretBuild turret) {
                        entry.put("ammoTotal", turret.totalAmmo);
                    }
                    if (tile.build instanceof ConstructBlock.ConstructBuild construction) {
                        entry.put("blockType", "construction")
                                .put("targetBlock", construction.current == null ? "air" : construction.current.name)
                                .put("constructing", !construction.activeDeconstruct)
                                .put("deconstructing", construction.activeDeconstruct)
                                .put("constructionProgress", construction.progress);
                    }
                }
                minX = Math.min(minX, tile.x);
                minY = Math.min(minY, tile.y);
                maxX = Math.max(maxX, tile.x);
                maxY = Math.max(maxY, tile.y);
                tiles.add(entry);
            }
        }
        Jval coverage = Jval.newObject()
                .put("x0", minX == Integer.MAX_VALUE ? tileX : minX)
                .put("y0", minY == Integer.MAX_VALUE ? tileY : minY)
                .put("x1", maxX == Integer.MIN_VALUE ? tileX : maxX)
                .put("y1", maxY == Integer.MIN_VALUE ? tileY : maxY);
        if (truncated) coverage.put("next", Jval.newObject().put("x", nextX).put("y", nextY).put("unit", "tile"));
        mod.reply(command, Jval.newObject()
                .put("x", x)
                .put("y", y)
                .put("radius", radius)
                .put("tiles", tiles)
                .put("truncated", truncated)
                .put("coverage", coverage));
        return;
    }

    void handleGetQueue(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        mod.reply(command, mod.buildQueueJson());
        return;
    }

    void handleGetFlow(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        int window = Math.max(1, Math.min(60, request.getInt("window", 5)));
        Jval targetValue = request.get("target");
        if (targetValue != null && targetValue.isObject()) {
            Building targetBuilding = mod.findBuilding(targetValue);
            if (targetBuilding == null) {
                mod.replyError(command, "target_not_found", "No visible target building");
                return;
            }
            mod.reply(command, mod.buildingFlowJson(mod.registerBuildingFlow(targetBuilding), window));
            return;
        }
        String target = targetValue == null ? "team" : targetValue.asString();
        if (!target.equals("team") && !target.equals("core")) {
            mod.replyError(command, "unsupported_target", "get_flow supports target=team|core or target:{x,y}|{buildingId}");
            return;
        }
        mod.reply(command, mod.flowJson(target, window));
        return;
    }

    void handleListUnitTypes(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for possession/type tests; not part of the MCP surface.
        Jval units = Jval.newArray();
        for (UnitType type : Vars.content.units()) {
            units.add(Jval.newObject()
                    .put("name", type.name)
                    .put("playerControllable", type.playerControllable)
                    .put("health", type.health));
        }
        mod.reply(command, Jval.newObject().put("units", units));
        return;
    }

    void handleListControllableBlocks(ProbeMod.Command command, Jval request, String op) {
        Jval blocks = Jval.newArray();
        for (Block block : Vars.content.blocks()) {
            if (block instanceof Turret turret) {
                blocks.add(Jval.newObject()
                        .put("name", turret.name)
                        .put("playerControllable", turret.playerControllable));
            }
        }
        mod.reply(command, Jval.newObject().put("blocks", blocks));
        return;
    }

    void handleGetTechTree(ProbeMod.Command command, Jval request, String op) {
        Team team = mod.assistant == null ? Vars.state.rules.defaultTeam : mod.assistant.team;
        String name = request.getString("content", "");
        boolean flat = request.getBool("flat", false);
        int offset = Math.max(0, request.getInt("offset", 0));
        int limit = Math.max(1, Math.min(500, request.getInt("limit", 128)));
        List<TechTree.TechNode> matches = new ArrayList<>();
        Set<TechTree.TechNode> seen = new HashSet<>();
        int maxCollect = Math.max(500, TechTree.all.size);
        if (!name.trim().isEmpty()) {
            UnlockableContent content = mod.findResearchable(name);
            if (content == null) {
                mod.replyError(command, "not_found", "Unknown content " + name);
                return;
            }
            TechTree.TechNode node = content.techNode;
            if (node == null) {
                mod.replyError(command, "not_in_tech_tree", "Content is not in the tech tree: " + name);
                return;
            }
            mod.collectTechList(node, matches, seen, maxCollect);
        } else if (flat) {
            for (TechTree.TechNode node : TechTree.all) matches.add(node);
        } else {
            for (TechTree.TechNode root : TechTree.roots) {
                mod.collectTechList(root, matches, seen, maxCollect);
            }
        }
        int total = matches.size();
        int start = Math.min(offset, total);
        int end = Math.min(start + limit, total);
        Jval nodes = Jval.newArray();
        for (int i = start; i < end; i++) nodes.add(mod.techNodeJson(matches.get(i), team));
        mod.reply(command, Jval.newObject()
                .put("nodes", nodes)
                .put("count", nodes.asArray().size)
                .put("returned", nodes.asArray().size)
                .put("total", total)
                .put("offset", offset)
                .put("nextOffset", end < total ? end : -1)
                .put("truncated", end < total));
        return;
    }

    void handleGetUnit(ProbeMod.Command command, Jval request, String op) {
        Unit unit = mod.findUnit(request);
        if (unit == null || !mod.unitVisible(unit)) {
            mod.replyError(command, "unit_not_found", "Unit not found or hidden by fog");
            return;
        }
        Jval data = Jval.newObject()
                .put("id", unit.id)
                .put("type", unit.type.name)
                .put("team", unit.team.id)
                .put("x", mod.tileOf(unit.x))
                .put("y", mod.tileOf(unit.y))
                .put("health", unit.health)
                .put("maxHealth", unit.maxHealth)
                .put("dead", unit.dead)
                .put("isAI", unit.isAI())
                .put("isPlayer", unit.isPlayer())
                .put("playerControllable", unit.type.playerControllable)
                .put("flying", unit.type.flying)
                .put("controller", unit.controller() == null ? "" : unit.controller().getClass().getSimpleName())
                .put("item", unit.item() == null ? "" : unit.item().name)
                .put("itemAmount", unit.stack == null ? 0 : unit.stack.amount)
                .put("statuses", mod.unitStatusesJson(unit));
        Jval aiJson = mod.commandAiJson(unit);
        if (aiJson != null) data.put("commandAI", aiJson);
        data.put("entity", mod.entityJson(unit)).put("unit", mod.unitJson(unit));
        mod.reply(command, data);
        return;
    }

}
