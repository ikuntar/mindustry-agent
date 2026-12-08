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
final class MetaActions {
    private final ProbeMod mod;

    MetaActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handlePauseResume(ProbeMod.Command command, Jval request, String op) {
        boolean wantPaused = "pause".equals(op);
        if (!Vars.state.isGame()) {
            mod.replyError(command, "no_game", "No game is running");
            return;
        }
        if (Vars.state.rules == null || Vars.state.rules.pauseDisabled) {
            mod.replyError(command, "pause_disabled", "Pause is disabled by the current rules");
            return;
        }
        boolean changed = Vars.state.isPaused() != wantPaused;
        if (changed) {
            Vars.state.set(wantPaused
                    ? mindustry.core.GameState.State.paused
                    : mindustry.core.GameState.State.playing);
            mod.pausedState = wantPaused;
            mod.lastPaused = wantPaused;
            mod.pauseKnown = true;
            mod.addEvent(wantPaused ? "game_pause" : "game_resume",
                    Jval.newObject().put("paused", wantPaused)
                            .put("tick", Vars.state.tick)
                            .put("source", "api"));
        }
        mod.reply(command, Jval.newObject()
                .put("paused", wantPaused)
                .put("changed", changed));
        return;
    }

    void handleHello(ProbeMod.Command command, Jval request, String op) {
        mod.reply(command, Jval.newObject()
                .put("protocol", mod.PROTOCOL_VERSION)
                .put("version", mod.VERSION)
                .put("port", mod.PORT)
                .put("dataPort", mod.DATA_PORT)
                .put("dataBaseUrl", mod.dataBaseUrl)
                .put("requireAuth", mod.requireAuth)
                .put("requireWriter", mod.requireWriter));
        return;
    }

    void handlePing(ProbeMod.Command command, Jval request, String op) {
        mod.reply(command, Jval.newObject()
                .put("pong", true)
                .put("protocol", mod.PROTOCOL_VERSION)
                .put("version", mod.VERSION)
                .put("tick", Vars.state.tick));
        return;
    }

    void handleRotateDataToken(ProbeMod.Command command, Jval request, String op) {
        // Debug/security helper: invalidate the old read-only data token and
        // publish the new one through the 0600 discovery file.
        mod.dataToken = UUID.randomUUID().toString();
        mod.dataTokenExpires = System.currentTimeMillis()
                + Long.parseLong(System.getenv().getOrDefault("PROBE_DATA_TOKEN_TTL_MS", "3600000"));
        mod.writeDiscovery();
        mod.reply(command, Jval.newObject()
                .put("dataToken", mod.dataToken)
                .put("dataTokenExpires", mod.dataTokenExpires)
                .put("dataBaseUrl", mod.dataBaseUrl));
        return;
    }

}
