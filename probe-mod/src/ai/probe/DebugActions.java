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
final class DebugActions {
    private final ProbeMod mod;

    DebugActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleSetRequireWriter(ProbeMod.Command command, Jval request, String op) {
        // Test helper: enable/disable the writer lease at runtime.
        mod.requireWriter = request.getBool("enabled", false);
        mod.reply(command, Jval.newObject().put("requireWriter", mod.requireWriter));
        return;
    }

    void handleClaimWriter(ProbeMod.Command command, Jval request, String op) {
        String clientId = request.getString("clientId", "");
        if (clientId.trim().isEmpty()) {
            mod.replyError(command, "bad_request", "Missing clientId");
            return;
        }
        long now = System.currentTimeMillis();
        if (!mod.writerToken.isEmpty() && now < mod.writerExpires && !clientId.equals(mod.writerClient)) {
            mod.replyError(command, "writer_held", "Another client holds the writer lease");
            return;
        }
        if (mod.writerToken.isEmpty() || now >= mod.writerExpires || clientId.equals(mod.writerClient)) {
            mod.writerToken = UUID.randomUUID().toString();
            mod.writerClient = clientId;
        }
        long ttl = Math.max(1000L, Math.min(300000L, request.getInt("ttlMs", 30000)));
        mod.writerExpires = now + ttl;
        mod.reply(command, Jval.newObject()
                .put("writerToken", mod.writerToken)
                .put("clientId", mod.writerClient)
                .put("expires", mod.writerExpires));
        return;
    }

    void handleRenewWriter(ProbeMod.Command command, Jval request, String op) {
        String supplied = request.getString("writerToken", "");
        long now = System.currentTimeMillis();
        if (mod.writerToken.isEmpty() || !mod.writerToken.equals(supplied) || now >= mod.writerExpires) {
            mod.replyError(command, "writer_required", "Writer lease is missing or expired");
            return;
        }
        long ttl = Math.max(1000L, Math.min(300000L, request.getInt("ttlMs", 30000)));
        mod.writerExpires = now + ttl;
        mod.reply(command, Jval.newObject().put("writerToken", mod.writerToken).put("expires", mod.writerExpires));
        return;
    }

    void handleReleaseWriter(ProbeMod.Command command, Jval request, String op) {
        String supplied = request.getString("writerToken", "");
        if (mod.writerToken.isEmpty() || !mod.writerToken.equals(supplied)) {
            mod.replyError(command, "writer_required", "Invalid writer lease token");
            return;
        }
        mod.writerToken = "";
        mod.writerClient = "";
        mod.writerExpires = 0;
        mod.reply(command, Jval.newObject().put("released", true));
        return;
    }

    void handleSetWritesEnabled(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for the stop switch; not part of the MCP surface.
        mod.writesEnabled = request.getBool("enabled", true);
        mod.reply(command, Jval.newObject().put("writesEnabled", mod.writesEnabled));
        return;
    }

    void handleSetPaused(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for pause-boundary tests; not part of the MCP surface.
        boolean paused = request.getBool("paused", true);
        Vars.state.set(paused
                ? mindustry.core.GameState.State.paused
                : mindustry.core.GameState.State.playing);
        mod.reply(command, Jval.newObject().put("paused", paused));
        return;
    }

    void handleGetBuildState(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for build diagnostics; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "No assistant body");
            return;
        }
        Jval plans = Jval.newArray();
        for (BuildPlan plan : mod.assistant.plans()) {
            plans.add(Jval.newObject()
                    .put("x", plan.x)
                    .put("y", plan.y)
                    .put("block", plan.block == null ? null : plan.block.name)
                    .put("breaking", plan.breaking)
                    .put("progress", plan.progress)
                    .put("initialized", plan.initialized)
                    .put("stuck", plan.stuck));
        }
        mod.reply(command, Jval.newObject()
                .put("plans", plans)
                .put("updateBuilding", mod.assistant.updateBuilding())
                .put("canBuild", mod.assistant.canBuild())
                .put("buildSpeed", mod.assistant.type.buildSpeed)
                .put("buildSpeedMultiplier", mod.assistant.buildSpeedMultiplier())
                .put("buildRange", mod.assistant.type.buildRange)
                .put("core", mod.assistant.core() != null)
                .put("blockUnlocked", Vars.content.block("conveyor").unlockedNowHost())
                .put("environmentBuildable", Vars.content.block("conveyor").environmentBuildable())
                .put("campaign", Vars.state.isCampaign())
                .put("editor", Vars.state.isEditor())
                .put("x", mod.assistant.tileX())
                .put("y", mod.assistant.tileY()));
        return;
    }

    void handleSpawnAlly(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for command tests; not part of the MCP surface.
        UnitType type = Vars.content.unit(request.getString("type", "dagger"));
        if (type == null) {
            mod.replyError(command, "not_found", "Unknown unit type");
            return;
        }
        Team team = mod.assistant == null ? Vars.state.rules.defaultTeam : mod.assistant.team;
        float x = request.getFloat("x", mod.assistant == null ? 0f : mod.assistant.x + 24f);
        float y = request.getFloat("y", mod.assistant == null ? 0f : mod.assistant.y);
        Unit unit = type.create(team);
        unit.x = x;
        unit.y = y;
        unit.health = type.health;
        unit.maxHealth = type.health;
        unit.add();
        mod.reply(command, Jval.newObject()
                .put("id", unit.id)
                .put("type", type.name)
                .put("controller", unit.controller().getClass().getSimpleName()));
        return;
    }

    void handleSetTypePlayerControllable(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for possession/type tests; not part of the MCP surface.
        UnitType type = Vars.content.unit(request.getString("name", ""));
        if (type == null) {
            mod.replyError(command, "not_found", "Unknown unit type");
            return;
        }
        type.playerControllable = request.getBool("allowed", true);
        mod.reply(command, Jval.newObject().put("name", type.name).put("playerControllable", type.playerControllable));
        return;
    }

    void handleSetPossessionAllowed(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for rule-guard tests; not part of the MCP surface.
        Vars.state.rules.possessionAllowed = request.getBool("allowed", true);
        mod.reply(command, Jval.newObject().put("possessionAllowed", Vars.state.rules.possessionAllowed));
        return;
    }

    void handleSetPauseDisabled(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for pause-rule tests; not part of the MCP surface.
        Vars.state.rules.pauseDisabled = request.getBool("disabled", true);
        mod.reply(command, Jval.newObject().put("pauseDisabled", Vars.state.rules.pauseDisabled));
        return;
    }

    void handleStartWave(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for survival-wave tests; not part of the MCP surface.
        Vars.state.rules.waves = true;
        Vars.state.rules.waveTimer = true;
        Vars.state.wavetime = 0f;
        mod.reply(command, Jval.newObject()
                .put("wave", Vars.state.wave)
                .put("wavetime", Vars.state.wavetime)
                .put("spawnGroups", Vars.state.rules.spawns == null ? 0 : Vars.state.rules.spawns.size));
        return;
    }

    void handleSetCoreItems(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for resource-failure tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Item item = Vars.content.item(request.getString("item", ""));
        if (item == null) {
            mod.replyError(command, "not_found", "Unknown item");
            return;
        }
        int amount = Math.max(0, request.getInt("amount", 0));
        mod.assistant.team.items().set(item, amount);
        mod.reply(command, Jval.newObject().put("item", item.name).put("amount", amount));
        return;
    }

    void handleGive(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for configuring/building tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        CoreBuild core = mod.assistant.closestCore();
        if (core == null) {
            mod.replyError(command, "not_found", "No core for assistant");
            return;
        }
        Item item = Vars.content.item(request.getString("item", ""));
        if (item == null) {
            mod.replyError(command, "not_found", "Unknown item");
            return;
        }
        int amount = request.getInt("amount", 0);
        core.items.add(item, amount);
        mod.reply(command, Jval.newObject().put("item", item.name).put("amount", amount));
        return;
    }

    void handleRemoveUnit(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for follow target tests; not part of the MCP surface.
        Unit targetUnit = mod.findUnit(request);
        if (targetUnit == null) {
            mod.replyError(command, "unit_not_found", "Target unit not found");
            return;
        }
        int id = targetUnit.id;
        targetUnit.remove();
        mod.reply(command, Jval.newObject().put("unitId", id).put("removed", true));
        return;
    }

    void handleKillAssistant(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for death/respawn tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        mod.autoRespawn = false;
        int id = mod.assistant.id;
        mod.assistant.kill();
        mod.reply(command, Jval.newObject().put("unitId", id).put("dead", mod.assistant.dead));
        return;
    }

    void handleSetHealth(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for retreat tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        float health = Math.max(0f, Math.min(mod.assistant.maxHealth, request.getFloat("health", 1f)));
        mod.assistant.health = health;
        mod.reply(command, Jval.newObject().put("unitId", mod.assistant.id).put("health", mod.assistant.health));
        return;
    }

    void handleDestroyCore(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for no-core respawn tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        int coreId = request.getInt("coreId", -1);
        CoreBuild targetCore = mod.findTeamCore(coreId);
        if (targetCore == null) {
            mod.replyError(command, "core_not_found", "No team core with id " + coreId);
            return;
        }
        targetCore.kill();
        mod.reply(command, Jval.newObject().put("coreId", coreId).put("removed", true));
        return;
    }

    void handleSpawnAllyBuilding(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Block block = Vars.content.block(request.getString("block", "duo"));
        if (block == null) {
            mod.replyError(command, "not_found", "Unknown block");
            return;
        }
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Tile tile = Vars.world.tile(x, y);
        if (tile.build != null || !tile.block().isAir()) {
            mod.replyError(command, "occupied", "Tile is not empty");
            return;
        }
        tile.setBlock(block, mod.assistant.team, 0);
        Building building = tile.build;
        mod.reply(command, Jval.newObject()
                .put("buildingId", building == null ? -1 : building.id)
                .put("block", block.name)
                .put("x", x)
                .put("y", y)
                .put("health", building == null ? 0 : building.health));
        return;
    }

    void handleSpawnEnemyBuilding(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for attack tests; not part of the MCP surface.
        Block block = Vars.content.block(request.getString("block", "container"));
        if (block == null) {
            mod.replyError(command, "not_found", "Unknown block");
            return;
        }
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Tile tile = Vars.world.tile(x, y);
        if (!request.getBool("force", false) && (tile.build != null || !tile.block().isAir())) {
            mod.replyError(command, "occupied", "Tile is not empty");
            return;
        }
        Team team = mod.assistant != null && mod.assistant.team == Team.crux ? Team.sharded : Team.crux;
        tile.setBlock(block, team, 0);
        Building building = tile.build;
        mod.reply(command, Jval.newObject()
                .put("buildingId", building == null ? -1 : building.id)
                .put("block", block.name)
                .put("x", x)
                .put("y", y)
                .put("health", building == null ? 0 : building.health));
        return;
    }

    void handleSpawnAllyCore(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for multi-core respawn tests; not part of the MCP surface.
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Block block = Vars.content.block(request.getString("block", "core-shard"));
        if (!(block instanceof CoreBlock)) {
            mod.replyError(command, "bad_block", "Block is not a core");
            return;
        }
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Tile tile = Vars.world.tile(x, y);
        Team team = mod.assistant.team;
        if (tile.build != null || !tile.block().isAir()) {
            mod.replyError(command, "occupied", "Tile is not empty");
            return;
        }
        tile.setBlock(block, team, 0);
        if (!(tile.build instanceof CoreBuild)) {
            mod.replyError(command, "core_not_created", "Core build was not created");
            return;
        }
        CoreBuild core = (CoreBuild) tile.build;
        mod.reply(command, Jval.newObject()
                .put("coreId", core.id)
                .put("block", block.name)
                .put("x", x)
                .put("y", y)
                .put("allowSpawn", ((CoreBlock) block).allowSpawn));
        return;
    }

    void handleSetFloor(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for mining timeout tests; not part of the MCP surface.
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        if (!Vars.world.tiles.in(x, y)) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Block block = Vars.content.block(request.getString("floor", ""));
        if (!(block instanceof Floor floor)) {
            mod.replyError(command, "not_found", "Unknown floor block");
            return;
        }
        Vars.world.tile(x, y).setFloor(floor);
        mod.reply(command, Jval.newObject().put("x", x).put("y", y).put("floor", floor.name));
        return;
    }

    void handleDamageBuilding(ProbeMod.Command command, Jval request, String op) {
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
        float amount = request.getFloat("amount", 10f);
        building.damage(amount);
        mod.reply(command, Jval.newObject()
                .put("buildingId", building.id)
                .put("health", building.health)
                .put("maxHealth", building.block.health));
        return;
    }

    void handleEmitEvent(ProbeMod.Command command, Jval request, String op) {
        // Probe/debug helper for long-poll tests; not part of the MCP surface.
        String type = request.getString("type", "test");
        Jval data = request.get("data");
        mod.addEvent(type, data == null ? Jval.newObject() : data);
        mod.reply(command, Jval.newObject().put("type", type).put("eventSeq", mod.eventSeq));
        return;
    }

    void handleSpawnEnemy(ProbeMod.Command command, Jval request, String op) {
        UnitType type = Vars.content.unit(request.getString("type", "dagger"));
        if (type == null) {
            mod.replyError(command, "not_found", "Unknown unit type");
            return;
        }
        Team team = mod.assistant != null && mod.assistant.team == Team.crux ? Team.sharded : Team.crux;
        float x = request.getFloat("x", mod.assistant == null ? 0f : mod.assistant.x + 80f);
        float y = request.getFloat("y", mod.assistant == null ? 0f : mod.assistant.y);
        Unit unit = type.create(team);
        unit.x = x;
        unit.y = y;
        unit.health = type.health;
        unit.maxHealth = type.health;
        unit.spawnedByCore(false);
        // Default fixtures are inert; opt into the engine's normal AI for
        // combat tests (raiders, core damage).
        if (!request.getBool("ai", false)) unit.controller(new ProbeMod.IdleController());
        unit.add();
        mod.reply(command, Jval.newObject().put("id", unit.id).put("type", type.name).put("team", team.id));
        return;
    }

}
