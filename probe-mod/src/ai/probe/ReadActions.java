package ai.probe;

import arc.Events;
import arc.files.Fi;
import arc.Core;
import arc.scene.ui.CheckBox;
import arc.scene.ui.Label;
import arc.scene.ui.TextArea;
import arc.scene.ui.TextField;
import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.math.geom.Position;
import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.ai.UnitCommand;
import mindustry.ai.UnitStance;
import mindustry.ai.types.CommandAI;
import mindustry.entities.units.BuildPlan;
import mindustry.entities.units.UnitController;
import mindustry.game.EventType;
import mindustry.game.Gamemode;
import mindustry.game.Team;
import mindustry.game.Rules;
import mindustry.ctype.UnlockableContent;
import mindustry.content.Blocks;
import mindustry.content.TechTree;
import mindustry.gen.Building;
import mindustry.gen.BlockUnitc;
import mindustry.gen.Payloadc;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.mod.Mod;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.logic.LAccess;
import mindustry.logic.Senseable;
import mindustry.type.LiquidStack;
import mindustry.type.PayloadStack;
import mindustry.type.SectorPreset;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.entities.bullet.BulletType;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.consumers.ConsumePower;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumeLiquids;
import mindustry.world.consumers.ConsumeLiquid;
import mindustry.world.blocks.power.PowerGenerator;
import mindustry.world.blocks.power.PowerNode;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.distribution.BufferedItemBridge;
import mindustry.world.blocks.defense.Wall;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.LiquidTurret;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.production.BeamDrill;
import mindustry.world.blocks.production.BurstDrill;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.blocks.production.Pump;
import mindustry.world.blocks.production.Separator;
import mindustry.world.blocks.production.WallCrafter;
import mindustry.core.World;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.ControlBlock;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.payloads.Payload;
import mindustry.world.blocks.payloads.UnitPayload;
import mindustry.world.blocks.power.PowerGraph;
import mindustry.world.blocks.payloads.BuildPayload;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.modules.ItemModule;
import ai.probe.http.HttpExchange;
import ai.probe.http.HttpServer;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

/** Action handlers split out of the probe command dispatch. */
final class ReadActions {
    private final ProbeMod mod;

    ReadActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleGetMapManifest(ProbeMod.Command command, Jval request, String op) {
        if (mod.mapRevision == 0) mod.captureMapSnapshot((long) Vars.state.tick);
        MapSnapshot snapshot = mod.findMapSnapshot(mod.mapRevision);
        if (snapshot == null) {
            mod.replyError(command, "map_not_ready", "Map snapshot is not ready");
            return;
        }
        mod.reply(command, snapshot.manifest(mod.dataBaseUrl));
        return;
    }

    void handleGetContext(ProbeMod.Command command, Jval request, String op) {
        int radius = Math.max(0, request.getInt("radius", 0));
        int since = Math.max(0, request.getInt("since", 0));
        boolean includeEnemies = request.getBool("includeEnemies", false);
        int maxUnits = Math.max(1, Math.min(64, request.getInt("maxUnits", 20)));
        int maxBytes = Math.max(0, Math.min(65536, request.getInt("maxBytes", 0)));
        mod.reply(command, mod.context(radius, since, includeEnemies, maxUnits, maxBytes));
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
        int since = request.getInt("since", 0);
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
            oldest = mod.eventLog.isEmpty() ? 0 : mod.eventLog.first().getInt("id", 0);
            for (Jval event : mod.eventLog) {
                int id = event.getInt("id", 0);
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
        String query = request.getString("query", "").toLowerCase();
        int limit = Math.max(0, Math.min(500, request.getInt("limit", 0)));
        if (!"all".equals(type) && !"blocks".equals(type) && !"units".equals(type)
                && !"items".equals(type) && !"liquids".equals(type)) {
            mod.replyError(command, "bad_request",
                    "Unknown content type '" + type + "'; expected all|blocks|units|items|liquids");
            return;
        }
        Jval data = Jval.newObject();
        Jval counts = Jval.newObject();
        Jval returned = Jval.newObject();
        Jval truncated = Jval.newObject();
        if ("all".equals(type) || "blocks".equals(type)) {
            Jval blocks = Jval.newArray();
            int total = 0;
            for (Block block : Vars.content.blocks()) {
                if (!mod.matches(block.name, query)) continue;
                total++;
                if (limit > 0 && blocks.asArray().size >= limit) continue;
                Jval requirements = Jval.newArray();
                for (ItemStack stack : block.requirements) {
                    requirements.add(Jval.newObject()
                            .put("item", stack.item.name)
                            .put("amount", stack.amount));
                }
                Jval blockResearch = mod.researchJson(block);
                blocks.add(Jval.newObject()
                        .put("name", block.name)
                        .put("id", block.id)
                        .put("size", block.size)
                        .put("health", block.health)
                        .put("armor", block.armor)
                        .put("requirements", requirements)
                        .put("researched", block.unlockedNowHost())
                        .put("researchCost", blockResearch)
                        .put("meta", mod.contentMeta(block))
                        .put("parameters", mod.blockParameters(block)));
            }
            data.put("blocks", blocks);
            counts.put("blocks", total);
            returned.put("blocks", blocks.asArray().size);
            truncated.put("blocks", limit > 0 && total > blocks.asArray().size);
        }
        if ("all".equals(type) || "units".equals(type)) {
            Jval units = Jval.newArray();
            HashSet<Integer> seenUnits = new HashSet<>();
            int total = 0;
            for (UnitType unit : Vars.content.units()) {
                if (!mod.matches(unit.name, query)) continue;
                // Vars.content.units() can expose duplicate references while
                // registering the mod's AI variants; id is the stable key.
                if (!seenUnits.add((int) unit.id)) continue;
                total++;
                if (limit > 0 && units.asArray().size >= limit) continue;
                units.add(Jval.newObject()
                        .put("name", unit.name)
                        .put("id", unit.id)
                        .put("health", unit.health)
                        .put("flying", unit.flying)
                        .put("playerControllable", unit.playerControllable)
                        .put("researched", unit.unlockedNowHost())
                        .put("researchCost", mod.researchJson(unit))
                        .put("meta", mod.contentMeta(unit))
                        .put("parameters", mod.unitParameters(unit)));
            }
            data.put("units", units);
            counts.put("units", total);
            returned.put("units", units.asArray().size);
            truncated.put("units", limit > 0 && total > units.asArray().size);
        }
        if ("all".equals(type) || "items".equals(type)) {
            Jval items = Jval.newArray();
            int total = 0;
            for (Item item : Vars.content.items()) {
                if (!mod.matches(item.name, query)) continue;
                total++;
                if (limit > 0 && items.asArray().size >= limit) continue;
                items.add(Jval.newObject().put("name", item.name).put("id", item.id)
                        .put("meta", mod.contentMeta(item))
                        .put("parameters", mod.itemParameters(item)));
            }
            data.put("items", items);
            counts.put("items", total);
            returned.put("items", items.asArray().size);
            truncated.put("items", limit > 0 && total > items.asArray().size);
        }
        if ("all".equals(type) || "liquids".equals(type)) {
            Jval liquids = Jval.newArray();
            int total = 0;
            for (Liquid liquid : Vars.content.liquids()) {
                if (!mod.matches(liquid.name, query)) continue;
                total++;
                if (limit > 0 && liquids.asArray().size >= limit) continue;
                liquids.add(Jval.newObject().put("name", liquid.name).put("id", liquid.id)
                        .put("meta", mod.contentMeta(liquid))
                        .put("parameters", mod.liquidParameters(liquid)));
            }
            data.put("liquids", liquids);
            counts.put("liquids", total);
            returned.put("liquids", liquids.asArray().size);
            truncated.put("liquids", limit > 0 && total > liquids.asArray().size);
        }
        data.put("counts", counts).put("returned", returned).put("truncated", truncated);
        mod.reply(command, data);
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
        if ("sorter".equals(block.name)) {
            Jval values = Jval.newArray();
            for (Item item : Vars.content.items()) values.add(item.name);
            fields.add(Jval.newObject().put("key", "value").put("type", "item").put("values", values));
        } else if ("unloader".equals(block.name)) {
            Jval values = Jval.newArray();
            for (Item item : Vars.content.items()) values.add(item.name);
            fields.add(Jval.newObject().put("key", "value").put("type", "item").put("values", values)
                    .put("writeShape", "{\"item\":\"<name>\"} or a plain item name"));
        } else if ("switch".equals(block.name)) {
            fields.add(Jval.newObject().put("key", "enabled").put("type", "boolean"));
        } else if ("message".equals(block.name)) {
            fields.add(Jval.newObject().put("key", "text").put("type", "string"));
        } else if ("micro-processor".equals(block.name)) {
            fields.add(Jval.newObject().put("key", "code").put("type", "string"));
        }

        Jval plans = Jval.newArray();
        String note = "";
        boolean powerNode = "power-node".equals(block.name);
        boolean configReadable = powerNode || fields.asArray().size > 0;
        if (powerNode) {
            fields.add(Jval.newObject()
                    .put("key", "links")
                    .put("type", "array")
                    .put("readOnly", true)
                    .put("description", "Power node connections as [{x,y}] in tile coordinates"));
            note = "Power node links are read-only in get_tile.config; use configure only for mutable configs.";
        }
        if (block instanceof UnitFactory factory) {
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
        } else if (block instanceof Reconstructor reconstructor) {
            for (UnitType[] pair : reconstructor.upgrades) {
                if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) continue;
                plans.add(Jval.newObject()
                        .put("base", pair[0].name)
                        .put("upgrade", pair[1].name)
                        .put("available", pair[1].unlockedNowHost() && !pair[1].isBanned()));
            }
            note = "Reconstructor accepts a UnitPayload and upgrades it through the fixed upgrades table; it is not a selectable production plan.";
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
        }
        mod.reply(command, Jval.newObject()
                .put("block", block.name)
                .put("configurable", block instanceof UnitFactory || fields.asArray().size > 0)
                .put("configReadable", configReadable || block instanceof UnitFactory)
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
                .put("overlay", tile.overlay().name)
                .put("liquid", tile.floor().liquidDrop == null ? "" : tile.floor().liquidDrop.name)
                .put("drop", tileDrop == null ? "" : tileDrop.name)
                .put("dropHardness", tileDrop == null ? -1 : tileDrop.hardness)
                .put("drillable", tile.block() == Blocks.air && tileDrop != null);
        if (!visible) {
            data.put("block", "hidden").put("team", -1).put("solid", false);
            mod.reply(command, data);
            return;
        }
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
            data.put("maxHealth", tile.build.block.health);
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
            data.put("entity", mod.entityJson(tile.build)).put("building", mod.buildingJson(tile.build));
        }
        mod.reply(command, data);
        return;
    }

    void handleGetSpawns(ProbeMod.Command command, Jval request, String op) {
        if (Vars.spawner == null || Vars.state.rules == null) {
            mod.replyError(command, "not_ready", "World is not loaded");
            return;
        }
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
        mod.reply(command, Jval.newObject()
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
                .put("unit", "tile")
                .put("source", "WaveSpawner.getSpawns")
                .put("coordinateNote", "all coordinates and radii are tile units"));
        return;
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
                    if (building == null || building.team != team) continue;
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
                            .put("maxHealth", building.block.health)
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
                        .put("overlay", tile.overlay().name)
                        .put("liquid", tile.floor().liquidDrop == null ? "" : tile.floor().liquidDrop.name)
                        .put("drop", drop == null ? "" : drop.name)
                        .put("dropHardness", drop == null ? -1 : drop.hardness)
                        .put("drillable", tile.block() == Blocks.air && drop != null);
                if (!visible) {
                    entry.put("block", "hidden").put("team", -1).put("solid", false);
                    tiles.add(entry);
                    minX = Math.min(minX, tile.x);
                    minY = Math.min(minY, tile.y);
                    maxX = Math.max(maxX, tile.x);
                    maxY = Math.max(maxY, tile.y);
                    continue;
                }
                entry.put("block", tile.block().name)
                        .put("team", tile.team().id)
                        .put("solid", tile.block().solid);
                if (tile.build != null) {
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
        java.util.List<TechTree.TechNode> matches = new ArrayList<>();
        java.util.Set<TechTree.TechNode> seen = new java.util.HashSet<>();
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
            mod.collectTechList(node, matches, seen, limit);
        } else if (flat) {
            for (TechTree.TechNode node : TechTree.all) matches.add(node);
        } else {
            for (TechTree.TechNode root : TechTree.roots) {
                mod.collectTechList(root, matches, seen, limit);
                if (matches.size() >= limit) break;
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
                .put("itemAmount", unit.stack == null ? 0 : unit.stack.amount);
        data.put("entity", mod.entityJson(unit)).put("unit", mod.unitJson(unit));
        mod.reply(command, data);
        return;
    }

}
