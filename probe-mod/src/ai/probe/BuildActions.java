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
final class BuildActions {
    private final ProbeMod mod;

    BuildActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleWithdrawDeposit(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Jval target = request.get("target");
        if (target == null) target = request;
        Building building = mod.findBuilding(target);
        if (building == null) {
            mod.replyError(command, "target_not_found", "No target building");
            return;
        }
        if (building.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target building is not on the assistant's team");
            return;
        }
        double transferDistance = Math.hypot(building.x - mod.assistant.x, building.y - mod.assistant.y);
        if (transferDistance > Vars.itemTransferRange) {
            mod.replyError(command, "out_of_range", "Target building is outside itemTransferRange (distance "
                    + Math.round(transferDistance) + ", max " + Math.round(Vars.itemTransferRange) + ")");
            return;
        }
        Item item = Vars.content.item(request.getString("item", ""));
        if (item == null) {
            mod.replyError(command, "not_found", "Unknown item");
            return;
        }
        int amount = request.getInt("amount", 0);
        if ("withdraw".equals(op)) {
            if (mod.assistant.stack != null && mod.assistant.stack.amount > 0 && mod.assistant.stack.item != item) {
                mod.replyError(command, "hand_busy", "Assistant is carrying " + mod.assistant.stack.item.name
                        + "; deposit it before withdrawing " + item.name);
                return;
            }
            int available = building.items == null ? 0 : building.items.get(item);
            if (available <= 0) {
                mod.replyError(command, "item_not_found", "Target building has no " + item.name);
                return;
            }
            int capacity = mod.assistant.maxAccepted(item) - (mod.assistant.stack == null ? 0 : mod.assistant.stack.amount);
            int taken = Math.min(Math.min(amount, available), Math.max(0, capacity));
            if (taken <= 0) {
                mod.replyError(command, "hand_full", "Assistant has no capacity for " + item.name);
                return;
            }
            building.removeStack(item, taken);
            mod.assistant.addItem(item, taken);
            mod.reply(command, Jval.newObject().put("item", item.name).put("amount", taken));
        } else {
            if (mod.assistant.stack == null || mod.assistant.stack.amount <= 0 || mod.assistant.stack.item != item) {
                mod.replyError(command, "item_not_carried", "Assistant is not carrying " + item.name);
                return;
            }
            int accepted = building.acceptStack(item, Math.min(amount, mod.assistant.stack.amount), mod.assistant);
            int moved = Math.min(accepted, mod.assistant.stack.amount);
            if (moved <= 0) {
                mod.replyError(command, "receiver_rejects", "Building does not accept " + item.name);
                return;
            }
            building.handleStack(item, moved, mod.assistant);
            mod.assistant.stack.amount -= moved;
            if (mod.assistant.stack.amount <= 0) mod.assistant.clearItem();
            mod.reply(command, Jval.newObject().put("item", item.name).put("amount", moved));
        }
        return;
    }

    void handleConfigure(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Building building = mod.findBuilding(request);
        if (building == null) {
            mod.replyError(command, "building_not_found", "No target building");
            return;
        }
        if (building.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target building is not on the assistant's team");
            return;
        }
        if (!building.block.configurable) {
            mod.replyError(command, "not_configurable", "Target block is not configurable");
            return;
        }
        Object value;
        try {
            value = mod.configValue(request.get("value"), building);
        } catch (ProbeMod.ConfigValueException error) {
            mod.replyError(command, error.code, error.getMessage());
            return;
        }
        try {
            building.configured(mod.assistant, value);
        } catch (RuntimeException e) {
            mod.replyError(command, "configure_failed", e.getMessage() == null ? "configure threw" : e.getMessage());
            return;
        }
        Object applied = building.config();
        if (!mod.configEquals(value, applied)) {
            mod.replyError(command, "configure_rejected", "Building did not apply the requested config");
            return;
        }
        mod.reply(command, Jval.newObject()
                .put("block", building.block.name)
                .put("x", building.tileX())
                .put("y", building.tileY())
                .put("config", mod.jsonConfig(applied)));
        return;
    }

    void handlePauseQueueResumeQueue(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        boolean pause = "pause_queue".equals(op);
        mod.assistant.updateBuilding(!pause);
        Jval result = mod.buildQueueJson();
        result.put("paused", pause);
        mod.reply(command, result);
        return;
    }

    void handleClearQueue(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        String mode = request.getString("mode", "all");
        if (!mode.equals("all") && !mode.equals("build") && !mode.equals("deconstruct")) {
            mod.replyError(command, "bad_request", "mode must be all, build, or deconstruct");
            return;
        }
        if (request.getBool("removePartial", false)) {
            mod.replyError(command, "bad_request", "removePartial is not allowed; use deconstruct for construction sites");
            return;
        }
        java.util.List<BuildPlan> kept = new java.util.ArrayList<>();
        Jval cleared = Jval.newArray();
        Jval sites = Jval.newArray();
        for (BuildPlan plan : mod.assistant.plans()) {
            boolean deconstruct = plan.breaking;
            boolean match = mode.equals("all") || (mode.equals("deconstruct") == deconstruct);
            if (!match) {
                kept.add(plan);
                continue;
            }
            Tile tile = Vars.world.tiles.in(plan.x, plan.y) ? Vars.world.tile(plan.x, plan.y) : null;
            Jval entry = Jval.newObject()
                    .put("x", plan.x).put("y", plan.y)
                    .put("mode", deconstruct ? "deconstruct" : "build")
                    .put("block", plan.block == null
                            ? (tile == null ? "" : tile.block().name)
                            : plan.block.name);
            cleared.add(entry);
            if (tile != null && tile.build instanceof ConstructBlock.ConstructBuild construction
                    && (deconstruct == construction.activeDeconstruct)) {
                sites.add(Jval.newObject()
                        .put("x", plan.x).put("y", plan.y)
                        .put("targetBlock", construction.current == null ? "air" : construction.current.name)
                        .put("progress", construction.progress)
                        .put("state", "abandoned"));
            }
        }
        mod.assistant.plans().clear();
        for (BuildPlan plan : kept) mod.assistant.plans().addLast(plan);
        if (kept.isEmpty()) mod.assistant.clearBuilding();
        mod.reply(command, Jval.newObject()
                .put("cleared", cleared)
                .put("clearedCount", cleared.asArray().size)
                .put("abandonedConstructions", sites)
                .put("keptCount", kept.size())
                .put("removePartial", false)
                .put("paused", !mod.assistant.updateBuilding()));
        return;
    }

    void handleResearch(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        String name = request.getString("content", request.getString("block", request.getString("unit", "")));
        UnlockableContent content = mod.findResearchable(name);
        if (content == null) {
            mod.replyError(command, "not_researchable", "Unknown or non-researchable content: " + name);
            return;
        }
        if (content.unlockedNowHost()) {
            mod.replyError(command, "already_unlocked", "Content is already unlocked: " + content.name);
            return;
        }
        TechTree.TechNode node = content.techNode;
        if (node != null && node.parent != null && node.parent.content != null
                && !node.parent.content.unlockedNowHost()) {
            mod.replyError(command, "parent_locked",
                    "Parent node is not researched: " + node.parent.content.name);
            return;
        }
        if (node != null && node.objectives != null) {
            for (var objective : node.objectives) {
                try {
                    if (objective != null && !objective.complete()) {
                        mod.replyError(command, "objectives_incomplete",
                                "Tech tree objective is not complete: " + objective.display());
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        ItemStack[] cost = mod.researchCost(content);
        if (cost == null || cost.length == 0) {
            mod.replyError(command, "no_research_cost", "Content has no research cost: " + content.name);
            return;
        }
        if (!mod.assistant.team.items().has(cost)) {
            mod.replyError(command, "insufficient_resources", "Core lacks research cost for " + content.name);
            return;
        }
        for (ItemStack stack : cost) mod.assistant.team.items().remove(stack.item, stack.amount);
        content.unlock();
        Events.fire(new EventType.ResearchEvent(content));
        mod.reply(command, Jval.newObject()
                .put("content", content.name)
                .put("researched", content.unlockedNowHost())
                .put("spent", mod.stacksJson(cost))
                .put("parentsUnlocked", 0));
        return;
    }

    void handleDeconstruct(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        if (!mod.assistant.canBuild()) {
            mod.replyError(command, "cannot_build", "Assistant body has buildSpeed <= 0");
            return;
        }
        Jval targets = request.get("targets");
        Jval area = request.get("area");
        boolean areaSelection = false;
        if (targets == null && area != null && area.isObject()) {
            int ax = area.getInt("x", Integer.MIN_VALUE);
            int ay = area.getInt("y", Integer.MIN_VALUE);
            int aw = area.getInt("w", area.getInt("width", -1));
            int ah = area.getInt("h", area.getInt("height", -1));
            if (aw <= 0 || ah <= 0) {
                mod.replyError(command, "bad_request", "deconstruct area requires x/y/w/h in tile units");
                return;
            }
            targets = Jval.newArray();
            areaSelection = true;
            for (int yy = ay; yy < ay + ah; yy++) {
                for (int xx = ax; xx < ax + aw; xx++) {
                    if (!Vars.world.tiles.in(xx, yy)) continue;
                    Tile candidate = Vars.world.tile(xx, yy);
                    if (candidate == null || candidate.block() == Blocks.air) continue;
                    if (!Build.validBreak(mod.assistant.team, xx, yy)) continue;
                    targets.add(Jval.newObject().put("x", xx).put("y", yy));
                }
            }
        } else if (targets == null && request.get("x") != null && request.get("y") != null) {
            targets = Jval.newArray().add(Jval.newObject()
                    .put("x", request.getInt("x", 0))
                    .put("y", request.getInt("y", 0)));
        }
        if (targets == null || !targets.isArray() || targets.asArray().isEmpty()) {
            mod.replyError(command, "bad_request", "deconstruct requires targets[] or area {x,y,w,h}");
            return;
        }
        boolean allowPartial = areaSelection || request.getBool("allowPartial", request.getBool("skipMissing", false));
        Jval planned = Jval.newArray();
        Jval skipped = Jval.newArray();
        for (Jval target : targets.asArray()) {
            int x = target.get("x").asInt();
            int y = target.get("y").asInt();
            Tile targetTile = Vars.world.tiles.in(x, y) ? Vars.world.tile(x, y) : null;
            if (targetTile != null && targetTile.build != null) {
                // A multi-tile building is addressed by its origin.
                x = targetTile.build.tile.x;
                y = targetTile.build.tile.y;
                targetTile = Vars.world.tile(x, y);
            }
            if (targetTile == null || targetTile.block() == Blocks.air) {
                if (allowPartial) {
                    skipped.add(Jval.newObject().put("x", x).put("y", y)
                            .put("reason", "building_not_found"));
                    continue;
                }
                mod.replyError(command, "building_not_found", "No building or breakable prop at " + x + "," + y);
                return;
            }
            if (!Build.validBreak(mod.assistant.team, x, y)) {
                if (allowPartial) {
                    skipped.add(Jval.newObject().put("x", x).put("y", y)
                            .put("reason", "invalid_deconstruct")
                            .put("block", targetTile.block().name));
                    continue;
                }
                mod.replyError(command, "invalid_deconstruct", "Build.validBreak returned false at " + x + "," + y
                        + " (" + targetTile.block().name + ")");
                return;
            }
            mod.assistant.addBuild(new BuildPlan(x, y));
            planned.add(Jval.newObject().put("x", x).put("y", y).put("block", targetTile.block().name));
        }
        if (planned.asArray().isEmpty()) {
            mod.replyError(command, "building_not_found", "No valid deconstruct targets");
            return;
        }
        ProbeMod.Op result = mod.newOp("deconstruct");
        result.status = "running";
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", request.get("timeoutTicks") == null ? 1200 : 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetTiles = planned;
        result.data = Jval.newObject()
                .put("targets", planned)
                .put("skipped", skipped)
                .put("requested", targets.asArray().size)
                .put("areaSelection", areaSelection);
        mod.reply(command, result.toJson());
        return;
    }

    void handleRepair(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        // Mindustry exposes repair only to bodies with a healing weapon
        // (UnitType.canHeal); Alpha/Beta/Gamma on Serpulo are builders,
        // not medics. Do not grant a repair ability the body does not have.
        if (!mod.assistant.type.canHeal) {
            mod.replyError(command, "cannot_repair", "Assistant body has no healing weapon/repair ability");
            return;
        }
        Building building = mod.findBuilding(request);
        if (building == null) {
            mod.replyError(command, "building_not_found", "No target building");
            return;
        }
        if (building.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target building is not on the assistant's team");
            return;
        }
        if (building.health >= building.block.health) {
            mod.replyError(command, "already_full", "Target building is already at full health");
            return;
        }
        if (Math.hypot(building.x - mod.assistant.x, building.y - mod.assistant.y) > mod.assistant.type.buildRange) {
            mod.replyError(command, "out_of_range", "Target building is outside buildRange");
            return;
        }
        ProbeMod.Op result = mod.newOp("repair");
        result.status = "running";
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", request.get("timeoutTicks") == null ? 1200 : 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetBuilding = building;
        result.targetPosition = new Vec2(building.x, building.y);
        result.data = Jval.newObject()
                .put("x", building.tile.x)
                .put("y", building.tile.y)
                .put("health", building.health)
                .put("maxHealth", building.block.health);
        mod.reply(command, result.toJson());
        return;
    }

    void handleBuild(ProbeMod.Command command, Jval request, String op) {
        String blockName = request.getString("block", "");
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        int rotation = request.getInt("rotation", 0);
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }

        Block block = Vars.content.block(blockName);
        if (block == null) {
            mod.replyError(command, "not_found", "Unknown block " + blockName);
            return;
        }
        Team team = mod.assistant.team;
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Tile targetTile = Vars.world.tile(x, y);
        if (!Build.validPlace(block, team, x, y, rotation)) {
            // A retry can arrive after the first request already queued/placed
            // the same block. Treat that idempotent case as success instead of
            // reporting invalid_placement and triggering another rebuild.
            if (targetTile != null && targetTile.build != null && targetTile.team() == team
                    && targetTile.build.block == block) {
                mod.reply(command, Jval.newObject()
                        .put("block", blockName)
                        .put("x", x)
                        .put("y", y)
                        .put("queued", false)
                        .put("built", true)
                        .put("alreadyPresent", true));
                return;
            }
            // A half-built ConstructBlock is a valid idempotent target for
            // the same block. Do not turn the active construction site into
            // an invalid_placement failure.
            if (targetTile != null && targetTile.build instanceof ConstructBlock.ConstructBuild construction
                    && construction.team == team && construction.current == block) {
                mod.reply(command, Jval.newObject()
                        .put("block", blockName)
                        .put("x", x)
                        .put("y", y)
                        .put("queued", true)
                        .put("built", false)
                        .put("constructing", true)
                        .put("constructionSite", true)
                        .put("alreadyPresent", true)
                        .put("targetBlock", blockName)
                        .put("progress", construction.progress));
                return;
            }
            String placeReason = targetTile == null ? "out_of_bounds" : mod.placementReason(targetTile, block, team);
            mod.replyError(command, "invalid_placement", "Build.validPlace returned false", placeReason,
                    targetTile == null ? null : mod.placementDetail(targetTile, block, team));
            return;
        }
        if (Math.hypot(x * 8f + 4f - mod.assistant.x, y * 8f + 4f - mod.assistant.y) > mod.assistant.type.buildRange) {
            mod.replyError(command, "out_of_range", "Target tile is outside buildRange");
            return;
        }
        if (!mod.assistant.canBuild()) {
            mod.replyError(command, "cannot_build", "Assistant body has buildSpeed <= 0");
            return;
        }
        if (Vars.state.isCampaign() && !block.unlockedNowHost()) {
            mod.replyError(command, "block_locked", "Block " + blockName + " is not unlocked in this campaign");
            return;
        }
        boolean infiniteResources = Vars.state.rules.infiniteResources
                || team.rules().infiniteResources;

        // Queue a real BuildPlan; BuilderComp will call Build.beginPlace and
        // ConstructBuild.construct on the game thread when in range.
        Block previousBlock = targetTile.build == null ? null : targetTile.build.block;
        Object buildConfig = null;
        if (block instanceof ItemBridge && request.get("length") != null) {
            int length = Math.max(1, Math.min(64, request.getInt("length", 1)));
            int dx = rotation == 0 ? length : rotation == 2 ? -length : 0;
            int dy = rotation == 1 ? length : rotation == 3 ? -length : 0;
            buildConfig = new Point2(dx, dy);
        } else if (request.get("config") != null) {
            buildConfig = mod.configValue(request.get("config"), null);
        }
        mod.assistant.updateBuilding(true);
        if (buildConfig == null) {
            mod.assistant.addBuild(new BuildPlan(x, y, rotation, block));
        } else {
            mod.assistant.addBuild(new BuildPlan(x, y, rotation, block, buildConfig));
        }
        ProbeMod.Op result = mod.newOp("build");
        result.status = "running";
        result.progress = 0f;
        result.buildX = x;
        result.buildY = y;
        result.buildBlock = block;
        int buildTimeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", request.get("timeoutTicks") == null ? 1200 : 0)));
        if (buildTimeoutTicks > 0) result.timeoutTick = Vars.state.tick + buildTimeoutTicks;
        result.data = Jval.newObject()
                .put("block", blockName)
                .put("x", x)
                .put("y", y)
                .put("queued", true)
                .put("costCharged", !infiniteResources)
                .put("infiniteResources", infiniteResources)
                .put("buildCostMultiplier", Vars.state.rules.buildCostMultiplier)
                .put("replaced", previousBlock != null)
                .put("previousBlock", previousBlock == null ? "" : previousBlock.name);
        mod.reply(command, result.toJson());
        return;
    }

}
