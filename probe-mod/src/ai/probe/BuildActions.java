package ai.probe;

import arc.Events;
import arc.math.geom.Point2;
import arc.math.geom.Vec2;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.TechTree;
import mindustry.ctype.UnlockableContent;
import mindustry.entities.units.BuildPlan;
import mindustry.game.EventType;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.distribution.MassDriver;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.power.PowerNode;
import arc.struct.Seq;

import java.util.ArrayList;
import java.util.List;

/** Action handlers split out of the probe command dispatch. */
final class BuildActions {
    private static final int MAX_DECONSTRUCT_AREA_DIM = 64;
    private static final int MAX_DECONSTRUCT_AREA_CELLS = 4096;
    private static final int MAX_DECONSTRUCT_TARGETS = 256;

    private final ProbeMod mod;

    BuildActions(ProbeMod mod) {
        this.mod = mod;
    }

    private boolean requireLiveAssistant(ProbeMod.Command command) {
        if (mod.assistant == null || mod.assistant.dead || !mod.assistant.isValid()) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned or is dead");
            return false;
        }
        return true;
    }

    void handleWithdrawDeposit(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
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
            float distTiles = ProbeMod.tileOf((float) transferDistance);
            float maxTiles = ProbeMod.tileOf(Vars.itemTransferRange);
            mod.replyErrorWithDetail(command, "out_of_range",
                    String.format("Target building is outside transfer range (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                    Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
            return;
        }
        Item item = Vars.content.item(request.getString("item", ""));
        if (item == null) {
            mod.replyError(command, "not_found", "Unknown item");
            return;
        }
        int amount = request.getInt("amount", 0);
        if (amount <= 0) {
            mod.replyError(command, "bad_request", "amount must be a positive integer");
            return;
        }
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
            // Unit.maxAccepted(item) already returns itemCapacity() - stack.amount.
            int capacity = mod.assistant.maxAccepted(item);
            int taken = Math.min(Math.min(amount, available), Math.max(0, capacity));
            if (taken <= 0) {
                mod.replyError(command, "hand_full", "Assistant has no capacity for " + item.name);
                return;
            }
            int actualTaken = building.removeStack(item, taken);
            if (actualTaken <= 0) {
                mod.replyError(command, "item_not_found", "Target building has no " + item.name);
                return;
            }
            mod.assistant.addItem(item, actualTaken);
            mod.reply(command, Jval.newObject().put("item", item.name).put("amount", actualTaken));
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
    }

    void handleConfigure(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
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
        if (building instanceof LogicBlock.LogicBuild logic && request.get("links") != null) {
            if (!request.get("links").isObject()) {
                mod.replyError(command, "bad_request", "links must be an object with add/remove/set arrays");
                return;
            }
            Jval linksObj = request.get("links");
            Seq<LogicBlock.LogicLink> nextLinks = new Seq<>();
            if (linksObj.get("set") != null) {
                if (!linksObj.get("set").isArray()) {
                    mod.replyError(command, "bad_request", "links.set must be an array of {x,y}");
                    return;
                }
                for (Jval entry : linksObj.get("set").asArray()) {
                    LogicBlock.LogicLink link = resolveLogicLink(logic, entry);
                    if (link == null) {
                        mod.replyError(command, "bad_target", "Invalid or out-of-range logic link target");
                        return;
                    }
                    nextLinks.add(link);
                }
            } else {
                if (logic.links != null) {
                    for (LogicBlock.LogicLink existing : logic.links) {
                        if (existing != null) nextLinks.add(existing.copy());
                    }
                }
                if (linksObj.get("remove") != null) {
                    if (!linksObj.get("remove").isArray()) {
                        mod.replyError(command, "bad_request", "links.remove must be an array of {x,y}");
                        return;
                    }
                    for (Jval entry : linksObj.get("remove").asArray()) {
                        int rx = entry.getInt("x", Integer.MIN_VALUE);
                        int ry = entry.getInt("y", Integer.MIN_VALUE);
                        nextLinks.removeAll(l -> l.x == rx && l.y == ry);
                    }
                }
                if (linksObj.get("add") != null) {
                    if (!linksObj.get("add").isArray()) {
                        mod.replyError(command, "bad_request", "links.add must be an array of {x,y}");
                        return;
                    }
                    for (Jval entry : linksObj.get("add").asArray()) {
                        LogicBlock.LogicLink link = resolveLogicLink(logic, entry);
                        if (link == null) {
                            mod.replyError(command, "bad_target", "Invalid or out-of-range logic link target");
                            return;
                        }
                        boolean exists = false;
                        for (LogicBlock.LogicLink cur : nextLinks) {
                            if (cur.x == link.x && cur.y == link.y) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) nextLinks.add(link);
                    }
                }
            }
            String nextCode = logic.code == null ? "" : logic.code;
            Jval valueArg = request.get("value");
            if (valueArg != null && !valueArg.isNull()) {
                if (valueArg.isString()) nextCode = valueArg.asString();
                else if (valueArg.isObject() && valueArg.get("code") != null && valueArg.get("code").isString()) {
                    nextCode = valueArg.get("code").asString();
                }
            }
            Seq<LogicBlock.LogicLink> relative = new Seq<>();
            for (LogicBlock.LogicLink link : nextLinks) {
                relative.add(new LogicBlock.LogicLink(link.x - logic.tileX(), link.y - logic.tileY(), link.name, link.valid));
            }
            byte[] compressed = LogicBlock.compress(nextCode, relative);
            logic.configured(mod.assistant, compressed);
            mod.reply(command, Jval.newObject()
                    .put("block", building.block.name)
                    .put("x", building.tileX())
                    .put("y", building.tileY())
                    .put("config", mod.jsonConfig(building.config()))
                    .put("logic", mod.logicBuildJson(logic)));
            return;
        }
        Object value;
        try {
            value = mod.configValue(request.get("value"), building.block, building);
        } catch (ProbeMod.ConfigValueException error) {
            mod.replyError(command, error.code, error.getMessage());
            return;
        }
        boolean powerLinkToggle = building instanceof PowerNode.PowerNodeBuild
                && value instanceof Integer
                && building.power != null
                && building.power.links != null;
        int togglePos = powerLinkToggle ? (Integer) value : -1;
        boolean wasLinked = powerLinkToggle && building.power.links.contains(togglePos);
        try {
            building.configured(mod.assistant, value);
        } catch (RuntimeException e) {
            mod.replyError(command, "configure_failed", e.getMessage() == null ? "configure threw" : e.getMessage());
            return;
        }
        Object applied = building.config();
        if (powerLinkToggle) {
            boolean nowLinked = building.power != null
                    && building.power.links != null
                    && building.power.links.contains(togglePos);
            if (nowLinked == wasLinked) {
                mod.replyError(command, "configure_rejected", "Power node link did not change");
                return;
            }
        } else if (!mod.configEquals(value, applied, building)) {
            mod.replyError(command, "configure_rejected", "Building did not apply the requested config");
            return;
        }
        Jval reply = Jval.newObject()
                .put("block", building.block.name)
                .put("x", building.tileX())
                .put("y", building.tileY())
                .put("config", mod.jsonConfig(applied));
        if (building instanceof LogicBlock.LogicBuild logic) {
            reply.put("logic", mod.logicBuildJson(logic));
        }
        if (building instanceof ItemBridge.ItemBridgeBuild bridge) {
            if (bridge.link != -1) {
                Point2 p = Point2.unpack(bridge.link);
                reply.put("linkTile", Jval.newObject().put("x", p.x).put("y", p.y));
            } else {
                reply.put("linkTile", Jval.NULL);
            }
        }
        if (building instanceof MassDriver.MassDriverBuild driver) {
            if (driver.link != -1) {
                Point2 p = Point2.unpack(driver.link);
                reply.put("linkTile", Jval.newObject().put("x", p.x).put("y", p.y));
            } else {
                reply.put("linkTile", Jval.NULL);
            }
        }
        mod.reply(command, reply);
    }

    private LogicBlock.LogicLink resolveLogicLink(LogicBlock.LogicBuild logic, Jval entry) {
        if (entry == null || !entry.isObject() || entry.get("x") == null || entry.get("y") == null) return null;
        int tx = entry.getInt("x", Integer.MIN_VALUE);
        int ty = entry.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(tx, ty)) return null;
        Tile tile = Vars.world.tile(tx, ty);
        if (tile == null || tile.build == null || !logic.validLink(tile.build)) return null;
        String name = entry.getString("name", "");
        if (name.isEmpty()) name = logic.findLinkName(tile.build.block);
        return new LogicBlock.LogicLink(tile.build.tileX(), tile.build.tileY(), name, true);
    }

    void handleBuildQueue(ProbeMod.Command command, Jval request, String op) {
        String action = request.getString("action", "get");
        if ("get".equals(action)) {
            if (mod.assistant == null) {
                mod.replyError(command, "no_assistant", "Assistant is not spawned");
                return;
            }
            mod.reply(command, mod.buildQueueJson());
            return;
        }
        if ("pause".equals(action) || "resume".equals(action)) {
            handlePauseQueueResumeQueue(command, request, "pause".equals(action) ? "pause_queue" : "resume_queue");
            return;
        }
        if ("clear".equals(action)) {
            handleClearQueue(command, request, "clear_queue");
            return;
        }
        mod.replyError(command, "bad_request", "build_queue action must be get, pause, resume, or clear");
    }

    void handleTransferItems(ProbeMod.Command command, Jval request, String op) {
        String direction = request.getString("direction", "");
        if (!"withdraw".equals(direction) && !"deposit".equals(direction)) {
            mod.replyError(command, "bad_request", "transfer_items direction must be withdraw or deposit");
            return;
        }
        handleWithdrawDeposit(command, request, direction);
    }

    void handlePauseQueueResumeQueue(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        boolean pause = "pause_queue".equals(op);
        mod.assistant.updateBuilding(!pause);
        Jval result = mod.buildQueueJson();
        result.put("paused", pause);
        mod.reply(command, result);
    }

    void handleClearQueue(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        String mode = request.getString("mode", "all");
        if (!mode.equals("all") && !mode.equals("build") && !mode.equals("deconstruct")) {
            mod.replyError(command, "bad_request", "mode must be all, build, or deconstruct");
            return;
        }
        if (request.getBool("removePartial", false)) {
            mod.replyError(command, "bad_request", "removePartial is not allowed; use deconstruct for construction sites");
            return;
        }
        List<BuildPlan> kept = new ArrayList<>();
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
    }

    void handleResearch(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        String name = request.getString("content", "");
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
                if (objective == null) continue;
                try {
                    if (!objective.complete()) {
                        mod.replyError(command, "objectives_incomplete",
                                "Tech tree objective is not complete: " + objective.display());
                        return;
                    }
                } catch (Throwable error) {
                    mod.replyError(command, "objectives_unknown",
                            "Tech tree objective could not be evaluated");
                    return;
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
    }

    void handleDeconstruct(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (!mod.assistant.canBuild()) {
            mod.replyError(command, "cannot_build", "Assistant body has buildSpeed <= 0");
            return;
        }
        Jval targets = request.get("targets");
        Jval area = request.get("area");
        boolean areaSelection = false;
        if (targets == null && area != null && area.isObject()) {
            Jval axVal = area.get("x");
            Jval ayVal = area.get("y");
            int aw = area.getInt("w", area.getInt("width", -1));
            int ah = area.getInt("h", area.getInt("height", -1));
            if (axVal == null || !axVal.isNumber() || ayVal == null || !ayVal.isNumber() || aw <= 0 || ah <= 0) {
                mod.replyError(command, "bad_request", "deconstruct area requires x/y/w/h in tile units");
                return;
            }
            if (aw > MAX_DECONSTRUCT_AREA_DIM || ah > MAX_DECONSTRUCT_AREA_DIM
                    || (long) aw * (long) ah > MAX_DECONSTRUCT_AREA_CELLS) {
                mod.replyError(command, "bad_request",
                        "deconstruct area exceeds max size (" + MAX_DECONSTRUCT_AREA_DIM + "x" + MAX_DECONSTRUCT_AREA_DIM + ")");
                return;
            }
            int ax = axVal.asInt();
            int ay = ayVal.asInt();
            int startX = Math.max(0, ax);
            int startY = Math.max(0, ay);
            int endX = (int) Math.min((long) Vars.world.width(), (long) ax + aw);
            int endY = (int) Math.min((long) Vars.world.height(), (long) ay + ah);
            targets = Jval.newArray();
            areaSelection = true;
            for (int yy = startY; yy < endY; yy++) {
                for (int xx = startX; xx < endX; xx++) {
                    if (!Vars.world.tiles.in(xx, yy)) continue;
                    Tile candidate = Vars.world.tile(xx, yy);
                    if (candidate == null || candidate.block() == Blocks.air) continue;
                    if (!Build.validBreak(mod.assistant.team, xx, yy)) continue;
                    targets.add(Jval.newObject().put("x", xx).put("y", yy));
                }
            }
        } else if (targets == null && request.get("x") != null && request.get("y") != null) {
            if (!request.get("x").isNumber() || !request.get("y").isNumber()) {
                mod.replyError(command, "bad_request", "deconstruct x/y must be numeric");
                return;
            }
            targets = Jval.newArray().add(Jval.newObject()
                    .put("x", request.get("x").asInt())
                    .put("y", request.get("y").asInt()));
        }
        if (targets == null || !targets.isArray() || targets.asArray().isEmpty()) {
            mod.replyError(command, "bad_request", "deconstruct requires targets[] or area {x,y,w,h}");
            return;
        }
        if (!areaSelection && targets.asArray().size > MAX_DECONSTRUCT_TARGETS) {
            mod.replyError(command, "bad_request", "deconstruct targets exceeds max count (" + MAX_DECONSTRUCT_TARGETS + ")");
            return;
        }
        boolean allowPartial = areaSelection || request.getBool("allowPartial", request.getBool("skipMissing", false));
        Jval planned = Jval.newArray();
        Jval skipped = Jval.newArray();
        List<int[]> toBreak = new ArrayList<>();

        // Pass 1: validate all targets before mutating the build queue.
        for (Jval target : targets.asArray()) {
            if (target == null || !target.isObject()) {
                mod.replyError(command, "bad_request", "deconstruct target must be an object with numeric x/y");
                return;
            }
            Jval tx = target.get("x");
            Jval ty = target.get("y");
            if (tx == null || !tx.isNumber() || ty == null || !ty.isNumber()) {
                mod.replyError(command, "bad_request", "deconstruct target requires numeric x/y");
                return;
            }
            int x = tx.asInt();
            int y = ty.asInt();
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
            toBreak.add(new int[]{x, y});
            planned.add(Jval.newObject().put("x", x).put("y", y).put("block", targetTile.block().name));
        }
        if (toBreak.isEmpty()) {
            mod.replyError(command, "building_not_found", "No valid deconstruct targets");
            return;
        }
        // Pass 2: enqueue validated break plans.
        for (int[] coord : toBreak) {
            mod.assistant.addBuild(new BuildPlan(coord[0], coord[1]));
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
    }

    void handleRepair(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        // Mindustry exposes repair only to bodies with a healing weapon
        // (UnitType.canHeal); Alpha/Beta/Gamma on Serpulo are builders,
        // not medics. Do not grant a repair ability the body does not have.
        if (!mod.assistant.type.canHeal) {
            mod.replyError(command, "cannot_repair", "Assistant body has no healing weapon/repair ability");
            return;
        }
        Building building = mod.findBuilding(request);
        if (building == null || !building.isValid() || building.dead) {
            mod.replyError(command, "building_not_found", "No target building");
            return;
        }
        if (building.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target building is not on the assistant's team");
            return;
        }
        if (building.health >= building.maxHealth) {
            mod.replyError(command, "already_full", "Target building is already at full health");
            return;
        }
        float range = ProbeMod.healRange(mod.assistant);
        double repairDistance = Math.hypot(building.x - mod.assistant.x, building.y - mod.assistant.y);
        if (repairDistance > range) {
            float distTiles = ProbeMod.tileOf((float) repairDistance);
            float maxTiles = ProbeMod.tileOf(range);
            mod.replyErrorWithDetail(command, "out_of_range",
                    String.format("Target building is outside healing weapon range (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                    Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
            return;
        }
        mod.supersedeOps("move", "attack", "follow", "repair");
        if (mod.controller != null) {
            mod.controller.target = null;
            mod.controller.attackEntity = null;
            mod.controller.attackPosition = null;
            mod.controller.followTarget = null;
            mod.controller.repairTarget = building;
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
                .put("maxHealth", building.maxHealth);
        mod.reply(command, result.toJson());
    }

    void handleBuild(ProbeMod.Command command, Jval request, String op) {
        String blockName = request.getString("block", "");
        if (request.get("x") == null || !request.get("x").isNumber()
                || request.get("y") == null || !request.get("y").isNumber()) {
            mod.replyError(command, "bad_request", "build requires numeric x/y in tile units");
            return;
        }
        int x = request.get("x").asInt();
        int y = request.get("y").asInt();
        int rotation = Math.floorMod(request.getInt("rotation", 0), 4);
        if (!requireLiveAssistant(command)) return;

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
        double buildDistance = Math.hypot(x * 8f + block.offset - mod.assistant.x, y * 8f + block.offset - mod.assistant.y);
        if (buildDistance > mod.assistant.type.buildRange) {
            float distTiles = ProbeMod.tileOf((float) buildDistance);
            float maxTiles = ProbeMod.tileOf(mod.assistant.type.buildRange);
            mod.replyErrorWithDetail(command, "out_of_range",
                    String.format("Target tile is outside buildRange (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                    Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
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
            try {
                buildConfig = mod.configValue(request.get("config"), block, null);
            } catch (ProbeMod.ConfigValueException error) {
                mod.replyError(command, error.code, error.getMessage());
                return;
            }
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
        Jval data = Jval.newObject()
                .put("block", blockName)
                .put("x", x)
                .put("y", y)
                .put("queued", true)
                .put("costCharged", !infiniteResources)
                .put("infiniteResources", infiniteResources)
                .put("buildCostMultiplier", Vars.state.rules.buildCostMultiplier)
                .put("replaced", previousBlock != null)
                .put("previousBlock", previousBlock == null ? "" : previousBlock.name);
        Jval warnings = mod.beltWarnings(x, y, blockName, rotation);
        if (warnings != null) data.put("warnings", warnings);
        result.data = data;
        mod.reply(command, result.toJson());
    }
}
