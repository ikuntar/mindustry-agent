package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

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

/**
 * Minimal probe mod: local socket + a handful of real game actions.
 *
 * This is deliberately small. It proves that a mod can:
 *  - spawn a controllable unit from the core;
 *  - read real game state;
 *  - move that unit through a custom UnitController;
 *  - place a block through Build.validPlace / Build.beginPlace.
 */
public class ProbeMod extends Mod {
    static final int PORT = Integer.parseInt(System.getenv().getOrDefault("PROBE_PORT", "46500"));
    static final int DATA_PORT = Integer.parseInt(System.getenv().getOrDefault("PROBE_DATA_PORT", "46501"));
    private static final int SESSION_PORT_DEFAULT = 47600;
    private static final String SESSION_BIND_DEFAULT = "127.0.0.1";
    private static final String SESSION_PORT_SETTING = "mindustry-agent.session-port";
    private static final String SESSION_LAN_SETTING = "mindustry-agent.session-lan";
    volatile int sessionPort = SESSION_PORT_DEFAULT;
    volatile String sessionBind = SESSION_BIND_DEFAULT;
    private volatile HttpServer sessionServer;
    volatile boolean settingsRegistered;
    static final boolean EXPOSE_SESSION = "1".equals(System.getenv("PROBE_EXPOSE_SESSION"));
    private static final boolean DEBUG_OPS = "1".equals(System.getenv("PROBE_ENABLE_DEBUG_OPS"));
    static final int PROTOCOL_VERSION = 1;
    static final String VERSION = "0.7.2";
    static final int GUIDE_VERSION = 3;
    // Unit.flag is persisted in saves; identify assistant home bodies across save/load.
    private static final double ASSISTANT_FLAG = 0x5A1D0C0FFEEL;
    private static final int MAX_OPS = 256;
    private static final int EVENT_LOG_LIMIT = 512;
    private static final int DAMAGE_EVENT_LIMIT = 192;

    final String token = UUID.randomUUID().toString();
    private final SessionApi sessionApi = new SessionApi(this);
    private final ReadActions readActions = new ReadActions(this);
    private final UnitActions unitActions = new UnitActions(this);
    private final BuildActions buildActions = new BuildActions(this);
    private final DebugActions debugActions = new DebugActions(this);
    private final MetaActions metaActions = new MetaActions(this);
    private final DataPlane dataPlane = new DataPlane(this);
    String dataToken = UUID.randomUUID().toString();
    final long dataTokenTtlMs = Long.parseLong(
            System.getenv().getOrDefault("PROBE_DATA_TOKEN_TTL_MS", "3600000"));
    long dataTokenExpires = System.currentTimeMillis() + dataTokenTtlMs;
    volatile String sessionBootstrapToken = UUID.randomUUID().toString();
    volatile String sessionToken = "";
    volatile boolean sessionBootstrapUsed = false;
    volatile String mcpSessionId = "";
    final boolean requireAuth = "1".equals(System.getenv("PROBE_REQUIRE_AUTH"));
    boolean requireWriter = "1".equals(System.getenv("PROBE_REQUIRE_WRITER"));
    final int dataRateLimit = Math.max(1, Integer.parseInt(
            System.getenv().getOrDefault("PROBE_DATA_RATE_LIMIT_PER_SEC", "120")));
    final ArrayDeque<Long> dataRequestTimes = new ArrayDeque<>();
    String writerToken = "";
    String writerClient = "";
    long writerExpires = 0;
    final Map<Long, MapSnapshot> mapSnapshots = new LinkedHashMap<>();
    volatile long mapRevision = 0;
    private long lastMapCaptureTick = -1;
    private long flowLastTick = -1;
    private long[] flowLastAmounts;
    private long[][] flowIn;
    private long[][] flowOut;
    private int flowBucket = 0;
    private int flowObservedBuckets = 0;

    private static final int BUILDING_FLOW_MAX_TARGETS = 32;
    private static final int BUILDING_FLOW_WINDOW = 60;
    final Map<Integer, BuildingFlow> buildingFlows = new LinkedHashMap<>();

    /**
     * Per-target, fixed-size observation window. A target is only sampled after
     * get_flow registers it; there is no probe object per building in the world.
     */
    private static class BuildingFlow {
        final int buildingId;
        Building building;
        long trackingSinceTick;
        long lastTick = -1;
        long lastQueryTick;
        int bucket = 0;
        int observedBuckets = 0;
        boolean initialized = false;
        long[] lastItems;
        long[][] itemIn;
        long[][] itemOut;
        boolean initializedQueue = false;
        int previousQueueLength = 0;
        Item[] previousQueue = new Item[3];
        long[] inserted = new long[BUILDING_FLOW_WINDOW];
        long[] delivered = new long[BUILDING_FLOW_WINDOW];

        BuildingFlow(int buildingId, Building building) {
            this.buildingId = buildingId;
            this.building = building;
            this.trackingSinceTick = (long) Vars.state.tick;
        }
    }
    final String dataBaseUrl = System.getenv().getOrDefault(
            "PROBE_DATA_BASE", "http://127.0.0.1:" + DATA_PORT + "/data");

    final ConcurrentLinkedQueue<Command> queue = new ConcurrentLinkedQueue<>();
    final Map<String, Op> ops = new HashMap<>();
    final Map<String, CachedResponse> idempotentResponses = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedResponse> eldest) {
            return size() > 256;
        }
    };
    boolean lastPaused = false;
    boolean pauseKnown = false;
    volatile boolean pausedState = false;
    private volatile boolean gameOverState = false;
    volatile boolean wonState = false;
    private Jval lastContextSnapshot;
    final Seq<Jval> eventLog = new Seq<>();
    volatile long eventSeq = 0;
    Unit assistant;
    Unit homeBody;
    UnitController savedController;
    boolean possessing;
    boolean autoRespawn = true;
    boolean writesEnabled = true;
    ProbeController controller;
    private long opSeq = 0;
    private int lastWave = -1;
    private UnitType assistantType;
    final Map<String, UnitType> assistantTypes = new LinkedHashMap<>();
    Building controlledBuilding;
    boolean controllingBuilding;
    UnitController savedBuildingController;
    volatile long lastUpdateAt = 0L;
    volatile long lastUpdateTick = -1L;

    private void copyAssistantTypeVisuals() {
        for (Map.Entry<String, UnitType> entry : assistantTypes.entrySet()) {
            UnitType base = Vars.content.unit(entry.getKey());
            if (base == null) continue;
            UnitType type = entry.getValue();
            type.region = base.region;
            type.uiIcon = base.uiIcon;
            type.fullIcon = base.fullIcon;
        }
    }

    private UnitType createAssistantType(String baseName) {
        UnitType base = Vars.content.unit(baseName);
        if (base == null) return null;
        UnitType type = new UnitType("ai-" + baseName);
        for (java.lang.reflect.Field field : UnitType.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            String name = field.getName();
            if (name.equals("name") || name.equals("id") || name.equals("minfo")
                    || name.equals("constructor") || name.equals("localizedName")
                    || name.equals("description") || name.equals("details")) continue;
            try {
                field.set(type, field.get(base));
            } catch (Throwable ignored) {
            }
        }
        type.playerControllable = false;
        type.useUnitCap = false;
        type.alwaysUnlocked = true;
        type.hidden = true;
        Vars.content.handleContent(type);
        return type;
    }

    @Override
    public void loadContent() {
        for (String baseName : new String[]{"alpha", "beta", "gamma"}) {
            UnitType type = createAssistantType(baseName);
            if (type == null) continue;
            assistantTypes.put(baseName, type);
            Log.info("[mindustry-agent] registered assistant unit type: " + type.name + " from " + baseName);
        }
        assistantType = assistantTypes.get("alpha");
    }

    @Override
    public void init() {
        Events.run(EventType.Trigger.update, this::update);
        Events.on(EventType.WorldLoadEvent.class, event -> reset());
        if (!Vars.headless) {
            Events.on(EventType.WorldLoadEvent.class, event -> sessionApi.showSessionDialog());
            Events.on(EventType.ClientLoadEvent.class, event -> copyAssistantTypeVisuals());
            Events.on(EventType.ClientLoadEvent.class, event -> sessionApi.registerSettings());
        }
        if (!Vars.headless && "1".equals(System.getenv("PROBE_TEST_AUTOLOAD"))) {
            Events.on(EventType.ClientLoadEvent.class, event -> Time.run(90f, () -> {
                String mapName = System.getenv().getOrDefault("PROBE_TEST_MAP", "Fortress");
                mindustry.maps.Map map = Vars.maps.byName(mapName);
                if (map == null) {
                    Log.warn("[mindustry-agent] autoload map not found: " + mapName);
                    return;
                }
                Log.info("[mindustry-agent] autoloading map: " + mapName);
                Vars.control.playMap(map, map.applyRules(Gamemode.survival), false);
            }));
        }
        Events.on(EventType.UnitDestroyEvent.class, event -> {
            if (event.unit != null && unitVisible(event.unit)) {
                addEvent("unit_destroy", Jval.newObject()
                        .put("unitId", event.unit.id)
                        .put("type", event.unit.type.name)
                        .put("team", event.unit.team.id)
                        .put("x", tileOf(event.unit.x))
                        .put("y", tileOf(event.unit.y)));
            }
        });
        Events.on(EventType.BlockDestroyEvent.class, event -> {
            if (event.tile != null && tileVisible(event.tile.x, event.tile.y)) {
                addEvent("block_destroy", Jval.newObject()
                        .put("x", event.tile.x)
                        .put("y", event.tile.y)
                        .put("block", event.tile.block().name)
                        .put("team", event.tile.team().id));
            }
        });
        Events.on(EventType.BlockBuildEndEvent.class, event -> {
            if (event.tile != null && tileVisible(event.tile.x, event.tile.y)) {
                addEvent("block_build_end", Jval.newObject()
                        .put("x", event.tile.x)
                        .put("y", event.tile.y)
                        .put("block", event.tile.block().name)
                        .put("team", event.team.id)
                        .put("breaking", event.breaking));
            }
        });
        Events.on(EventType.UnitCreateEvent.class, event -> {
            if (event.unit != null && unitVisible(event.unit)) {
                addEvent("unit_create", Jval.newObject()
                        .put("unitId", event.unit.id)
                        .put("type", event.unit.type.name)
                        .put("team", event.unit.team.id)
                        .put("x", tileOf(event.unit.x))
                        .put("y", tileOf(event.unit.y)));
            }
        });
        Events.on(EventType.BuildDamageEvent.class, event -> {
            if (event.build != null && buildingVisible(event.build)) {
                addEvent("build_damage", Jval.newObject()
                        .put("buildingId", event.build.id)
                        .put("x", event.build.tile.x)
                        .put("y", event.build.tile.y)
                        .put("health", event.build.health));
            }
        });
        Events.on(EventType.UnitDamageEvent.class, event -> {
            if (event.unit != null && unitVisible(event.unit)) {
                addEvent("unit_damage", Jval.newObject()
                        .put("unitId", event.unit.id)
                        .put("health", event.unit.health)
                        .put("x", tileOf(event.unit.x))
                        .put("y", tileOf(event.unit.y)));
            }
        });
        startSocket();
        startDataServer();
        sessionPort = configuredSessionPort();
        sessionBind = configuredSessionBind();
        startSessionServer();
        // startSocket() writes discovery before the session settings are known;
        // rewrite it now so clients see the actual session port and bind.
        if (EXPOSE_SESSION) writeDiscovery();
        Log.info("[mindustry-agent] listening on 127.0.0.1:" + PORT);
        Log.info("[mindustry-agent] data plane on 127.0.0.1:" + DATA_PORT + "/data");
        Log.info("[mindustry-agent] session API on " + sessionBind + ":" + sessionPort);
    }

    void addEvent(String type, Jval data) {
        long id = ++eventSeq;
        Jval event = Jval.newObject()
                .put("id", id)
                .put("type", type)
                .put("tick", Vars.state.tick)
                .put("timeMs", System.currentTimeMillis())
                .put("data", data);
        synchronized (eventLog) {
            eventLog.add(event);
            while (eventLog.size > EVENT_LOG_LIMIT) {
                eventLog.remove(0);
            }
            int damageEvents = 0;
            for (Jval existing : eventLog) {
                String existingType = existing.get("type") == null ? "" : existing.get("type").asString();
                if ("unit_damage".equals(existingType) || "build_damage".equals(existingType)) damageEvents++;
            }
            while (damageEvents > DAMAGE_EVENT_LIMIT) {
                for (int i = 0; i < eventLog.size; i++) {
                    Jval existing = eventLog.get(i);
                    String existingType = existing.get("type") == null ? "" : existing.get("type").asString();
                    if ("unit_damage".equals(existingType) || "build_damage".equals(existingType)) {
                        eventLog.remove(i);
                        damageEvents--;
                        break;
                    }
                }
            }
            eventLog.notifyAll();
        }
    }

    boolean currentPaused() {
        try {
            return Vars.state.isGame() && Vars.state.isPaused();
        } catch (Throwable ignored) {
            return pausedState;
        }
    }

    private void detectPauseChange() {
        boolean paused = Vars.state.isPaused();
        pausedState = paused;
        if (!pauseKnown) {
            lastPaused = paused;
            pauseKnown = true;
            return;
        }
        if (paused != lastPaused) {
            lastPaused = paused;
            addEvent(paused ? "game_pause" : "game_resume",
                    Jval.newObject().put("paused", paused).put("tick", Vars.state.tick));
        }
    }

    private void detectWaveChange() {
        int wave = Vars.state.wave;
        if (lastWave < 0) {
            lastWave = wave;
            return;
        }
        if (wave == lastWave) return;
        addEvent("wave_end", Jval.newObject()
                .put("wave", lastWave)
                .put("next", wave)
                .put("tick", Vars.state.tick));
        int enemies = Groups.unit.count(u -> u.team == Vars.state.rules.waveTeam && u.isEnemy());
        addEvent("wave_start", Jval.newObject()
                .put("wave", wave)
                .put("enemies", enemies)
                .put("winWave", Vars.state.rules.winWave)
                .put("tick", Vars.state.tick));
        lastWave = wave;
    }

    private void reset() {
        removePersistedAssistantBodies();
        assistant = null;
        homeBody = null;
        savedController = null;
        possessing = false;
        autoRespawn = true;
        controller = null;
        ops.clear();
        synchronized (eventLog) {
            eventLog.clear();
            eventLog.notifyAll();
        }
        eventSeq = 0;
        lastWave = Vars.state.wave;
        pauseKnown = false;
        pausedState = false;
        synchronized (idempotentResponses) {
            idempotentResponses.clear();
        }
        flowLastTick = -1;
        flowLastAmounts = null;
        flowIn = null;
        flowOut = null;
        flowBucket = 0;
        flowObservedBuckets = 0;
        synchronized (buildingFlows) {
            buildingFlows.clear();
        }
        synchronized (mapSnapshots) {
            mapSnapshots.clear();
        }
        mapRevision = 0;
        lastMapCaptureTick = -1;
        lastContextSnapshot = null;
        // A world load always rotates the one-time bootstrap. A live session
        // token intentionally survives; this prevents a stale prompt from
        // being reused after switching maps.
        sessionBootstrapToken = UUID.randomUUID().toString();
        sessionBootstrapUsed = false;
        writeDiscovery();
        Log.info("[mindustry-agent] bootstrap token rotated after world load");
        Log.info("[mindustry-agent] world loaded, waiting for requests");
    }

    private void update() {
        if (!Vars.state.isGame()) {
            drainWithError("no_world", "No game is loaded");
            return;
        }

        gameOverState = Vars.state.gameOver;
        wonState = Vars.state.won;
        lastUpdateAt = System.currentTimeMillis();
        lastUpdateTick = (long) Vars.state.tick;
        detectPauseChange();
        detectWaveChange();
        if (!pausedState) ensureAssistant();
        cleanupStrayAssistantBodies();

        long tick = (long) Vars.state.tick;
        if (mapSnapshotNeeded(tick)) {
            captureMapSnapshot(tick);
        }
        sampleFlow();
        sampleBuildingFlows();

        for (int i = 0; i < 50; i++) {
            Command command = queue.poll();
            if (command == null) break;
            synchronized (command) {
                if (command.cancelled) {
                    command.send(Jval.newObject()
                            .put("id", commandId(command))
                            .put("ok", false)
                            .put("error", Jval.newObject()
                                    .put("code", "not_executed")
                                    .put("message", "Command timed out before the game thread picked it up")));
                    continue;
                }
                command.started = true;
            }
            try {
                handle(command);
            } catch (OpCapacityException capacity) {
                replyError(command, "op_capacity", "Too many live game operations");
            } catch (Throwable error) {
                Log.err("[mindustry-agent] command failed", error);
                replyError(command, "internal_error", "internal game command failed");
            }
        }

        updateMoveOps();
        updateActionOps();
    }

    private void updateActionOps() {
        if (assistant == null) {
            for (Op op : ops.values()) {
                if ("running".equals(op.status)) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "assistant_gone");
                }
            }
            return;
        }
        for (Op op : new java.util.ArrayList<>(ops.values())) {
            if (!"running".equals(op.status)) continue;
            if (op.startUnitId >= 0 && (assistant.dead || assistant.id != op.startUnitId)) {
                op.status = "failed";
                op.progress = 0f;
                op.data = Jval.newObject().put("code", "assistant_gone");
                continue;
            }
            if (op.timeoutTick > 0 && Vars.state.tick >= op.timeoutTick) {
                op.status = "failed";
                op.data = Jval.newObject().put("code", "timeout");
                if ("deconstruct".equals(op.kind)) {
                    op.data.put("targets", deconstructTargetStatus(op));
                }
                if ("attack".equals(op.kind)) {
                    controller.attackPosition = null;
                    controller.attackEntity = null;
                    assistant.isShooting = false;
                } else if ("follow".equals(op.kind)) {
                    controller.followTarget = null;
                } else if ("deconstruct".equals(op.kind) || "repair".equals(op.kind)) {
                    controller.target = null;
                    if (assistant != null) assistant.clearBuilding();
                } else if ("build".equals(op.kind)) {
                    if (assistant != null) assistant.clearBuilding();
                } else if ("mine".equals(op.kind)) {
                    assistant.mineTile = null;
                }
                continue;
            }
            if ("attack".equals(op.kind)) {
                if (op.targetUnit != null || op.targetBuilding != null) {
                    float health = op.targetUnit != null ? op.targetUnit.health : op.targetBuilding.health;
                    if (health <= 0f) {
                        op.status = "done";
                        op.progress = 1f;
                        op.data = Jval.newObject().put("targetHealth", 0f);
                    } else {
                        op.data = Jval.newObject().put("targetHealth", health);
                    }
                } else if (op.targetPosition != null) {
                    float range = 0f;
                    for (var weapon : assistant.type.weapons) range = Math.max(range, weapon.range());
                    float distance = (float) Math.hypot(op.targetPosition.x - assistant.x, op.targetPosition.y - assistant.y);
                    if (distance <= range) {
                        op.status = "done";
                        op.progress = 1f;
                        op.data = Jval.newObject()
                                .put("kind", "position")
                                .put("x", tileOf(op.targetPosition.x))
                                .put("y", tileOf(op.targetPosition.y))
                                .put("inRange", true);
                        controller.attackPosition = null;
                        assistant.isShooting = false;
                    }
                }
            } else if ("mine".equals(op.kind)) {
                int mined = assistant.stack != null && assistant.stack.item == op.mineItem
                        ? assistant.stack.amount - op.mineStartAmount : 0;
                boolean full = assistant.stack != null
                        && assistant.stack.amount >= assistant.type.itemCapacity;
                if (mined > 0 && (op.mineUntilFull ? full : mined >= op.mineTargetAmount)) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject()
                            .put("item", assistant.stack.item.name)
                            .put("amount", mined);
                    if (op.mineUntilFull) op.data.put("until", "full");
                    else op.data.put("until", op.mineTargetAmount);
                    assistant.mineTile = null;
                } else if (op.mineTile != null && assistant.mineTile != op.mineTile) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "target_gone");
                }
            } else if ("build".equals(op.kind)) {
                if (op.buildBlock == null) continue;
                Tile target = Vars.world.tiles.in(op.buildX, op.buildY)
                        ? Vars.world.tile(op.buildX, op.buildY)
                        : null;
                if (target != null && target.block() == op.buildBlock) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject()
                            .put("block", op.buildBlock.name)
                            .put("x", op.buildX)
                            .put("y", op.buildY)
                            .put("queued", false)
                            .put("built", true);
                    continue;
                }
                BuildPlan active = null;
                for (BuildPlan plan : assistant.plans()) {
                    if (plan.x == op.buildX && plan.y == op.buildY) {
                        active = plan;
                        break;
                    }
                }
                if (active != null) {
                    if (active.stuck) {
                        // A player build plan that runs out of resources remains
                        // in the queue; it is blocked, not failed. The
                        // ConstructBlock and its progress stay in the world.
                        op.progress = Math.max(0f, Math.min(0.99f, active.progress));
                        op.data = Jval.newObject()
                                .put("block", op.buildBlock.name)
                                .put("x", op.buildX)
                                .put("y", op.buildY)
                                .put("queued", true)
                                .put("built", false)
                                .put("blocked", true)
                                .put("blockedReason", "insufficient_resources")
                                .put("progress", op.progress);
                        continue;
                    }
                    op.progress = Math.max(0f, Math.min(0.99f, active.progress));
                    op.data = Jval.newObject()
                            .put("block", op.buildBlock.name)
                            .put("x", op.buildX)
                            .put("y", op.buildY)
                            .put("queued", true)
                            .put("built", false);
                    continue;
                }
                op.status = "failed";
                op.progress = 0f;
                op.data = Jval.newObject()
                        .put("block", op.buildBlock.name)
                        .put("x", op.buildX)
                        .put("y", op.buildY)
                        .put("queued", false)
                        .put("built", false)
                        .put("code", "build_dropped")
                        .put("message", Vars.state.isCampaign() && !op.buildBlock.unlockedNowHost()
                                ? "Block is not unlocked in this campaign"
                                : "Build plan was dropped by the game");
            } else if ("deconstruct".equals(op.kind)) {
                boolean remaining = false;
                boolean dropped = false;
                if (op.targetTiles != null) {
                    for (Jval target : op.targetTiles.asArray()) {
                        int x = target.get("x").asInt();
                        int y = target.get("y").asInt();
                        if (Vars.world.tiles.in(x, y) && Vars.world.tile(x, y).block() != Blocks.air) {
                            remaining = true;
                            boolean planned = false;
                            for (BuildPlan plan : assistant.plans()) {
                                if (plan.x == x && plan.y == y) {
                                    planned = true;
                                    break;
                                }
                            }
                            if (!planned) {
                                dropped = true;
                                break;
                            }
                        }
                    }
                }
                if (dropped) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "deconstruct_dropped");
                } else if (!remaining) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject()
                            .put("deconstructed", true)
                            .put("targets", deconstructTargetStatus(op));
                }
            } else if ("repair".equals(op.kind)) {
                if (op.targetBuilding == null || op.targetBuilding.health <= 0f || !op.targetBuilding.isValid()) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "target_gone");
                } else if (Math.hypot(op.targetBuilding.x - assistant.x, op.targetBuilding.y - assistant.y) > assistant.type.buildRange) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "out_of_range");
                    controller.target = null;
                } else if (op.targetBuilding.health >= op.targetBuilding.block.health) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject().put("health", op.targetBuilding.health);
                } else {
                    op.targetBuilding.heal(Time.delta * Math.max(1f, assistant.type.buildSpeed) * 10f);
                    op.data = Jval.newObject()
                            .put("x", op.targetBuilding.tile.x)
                            .put("y", op.targetBuilding.tile.y)
                            .put("health", op.targetBuilding.health)
                            .put("maxHealth", op.targetBuilding.block.health);
                }
            } else if ("follow".equals(op.kind)) {
                if (op.targetUnit == null || op.targetUnit.dead || !op.targetUnit.isValid()) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject().put("reason", "target_gone");
                    if (op.targetUnit != null && controller.followTarget == op.targetUnit) controller.followTarget = null;
                }
            }
        }
    }

    Jval spawnZoneJson(float worldX, float worldY) {
        if (Vars.spawner == null || Vars.state.rules == null) {
            return Jval.newObject().put("known", false);
        }
        boolean shown = !Vars.state.rules.hideSpawns;
        Tile nearest = null;
        float nearestDistance = Float.MAX_VALUE;
        for (Tile spawn : Vars.spawner.getSpawns()) {
            if (spawn == null) continue;
            boolean exposed = !fogActive() || shown || tileVisible(spawn.x, spawn.y);
            if (!exposed) continue;
            float distance = Mathf.dst(worldX, worldY, spawn.worldx(), spawn.worldy());
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = spawn;
            }
        }
        if (nearest == null) {
            return Jval.newObject().put("known", false);
        }
        float radius = Vars.state.rules.dropZoneRadius;
        Jval result = Jval.newObject()
                .put("known", true)
                .put("radius", tileOf(radius))
                .put("inside", nearestDistance <= radius)
                .put("distance", tileOf(nearestDistance))
                .put("nearestSpawn", Jval.newObject()
                        .put("x", nearest.x)
                        .put("y", nearest.y));
        if (nearestDistance <= radius) {
            result.put("note", "blocks in the enemy spawn/drop zone are destroyed at the start of a wave");
        }
        return result;
    }

    String placementReason(Tile tile, Block block, Team team) {
        if (tile == null) return "out_of_bounds";
        if (tile.floor() != null && tile.floor().liquidDrop != null) return "liquid";
        if (tile.build != null) return tile.block() == block ? "replaceable" : "occupied";
        if (tile.block() != null && !tile.block().name.equals("air")) return tile.block().solid ? "solid" : "occupied";
        if (block instanceof Drill drill) {
            Item drop = tile.drop();
            if (drop != null && drop.hardness > drill.tier) return "ore_too_hard";
        }
        if (team != null && Vars.state.teams.anyEnemyCoresWithinBuildRadius(team, tile.worldx(), tile.worldy())) {
            return "enemy_core_build_radius";
        }
        return "invalid_placement";
    }

    Jval placementDetail(Tile tile, Block block, Team team) {
        Jval detail = Jval.newObject();
        if (tile == null) {
            return detail.put("outOfBounds", true);
        }
        if (tile.floor() != null && tile.floor().liquidDrop != null) {
            detail.put("liquid", tile.floor().liquidDrop.name);
        }
        if (tile.build != null) {
            detail.put("block", tile.build.block.name)
                    .put("team", tile.build.team.id)
                    .put("buildingId", tile.build.id);
        } else if (tile.block() != null && !"air".equals(tile.block().name)) {
            detail.put("block", tile.block().name)
                    .put("solid", tile.block().solid);
        }
        if (block instanceof Drill drill) {
            Item drop = tile.drop();
            if (drop != null) {
                detail.put("ore", drop.name)
                        .put("requiredTier", drop.hardness)
                        .put("drillTier", drill.tier);
            }
        }
        if (team != null && Vars.state.teams.anyEnemyCoresWithinBuildRadius(team, tile.worldx(), tile.worldy())) {
            detail.put("enemyCoreBuildRadius", true);
        }
        return detail;
    }

    Jval beltWarnings(int x, int y, String blockName, int requestedRotation) {
        if (blockName == null || !blockName.contains("conveyor")) return null;
        Tile tile = Vars.world.tiles.in(x, y) ? Vars.world.tile(x, y) : null;
        if (tile == null) return null;
        int rotation = tile.build != null ? Math.floorMod(tile.build.rotation, 4) : requestedRotation;
        if (rotation < 0 || rotation > 3) return null;
        int nextX = x + Geometry.d4x(rotation);
        int nextY = y + Geometry.d4y(rotation);
        Jval warnings = Jval.newArray();
        if (!Vars.world.tiles.in(nextX, nextY)) {
            warnings.add(Jval.newObject().put("code", "output_out_of_bounds")
                    .put("message", "conveyor output is outside the map"));
        } else {
            Tile next = Vars.world.tile(nextX, nextY);
            if (next.solid()) {
                warnings.add(Jval.newObject().put("code", "output_blocked")
                        .put("message", "conveyor output is blocked by a solid tile")
                        .put("block", next.block().name));
            } else if (next.block() == Blocks.air) {
                warnings.add(Jval.newObject().put("code", "output_faces_air")
                        .put("message", "conveyor output faces air; the item will stop here"));
            } else if (next.build != null && next.build.block.name.contains("conveyor")
                    && Math.floorMod(next.build.rotation, 4) == Math.floorMod(rotation + 2, 4)) {
                warnings.add(Jval.newObject().put("code", "output_faces_back")
                        .put("message", "conveyor output faces a belt pointing back at it"));
            }
        }
        return warnings.asArray().isEmpty() ? null : warnings;
    }

    Jval jsonConfig(Object config) {
        if (config instanceof Item item) return Jval.valueOf(item.name);
        if (config instanceof UnlockableContent content) return Jval.valueOf(content.name);
        if (config instanceof Point2 point) {
            return Jval.newObject().put("x", point.x).put("y", point.y);
        }
        if (config instanceof Point2[] points) {
            Jval result = Jval.newArray();
            for (Point2 point : points) {
                if (point != null) result.add(Jval.newObject().put("x", point.x).put("y", point.y));
            }
            return result;
        }
        if (config instanceof byte[] bytes) return Jval.valueOf(hex(bytes));
        if (config instanceof Number number) return Jval.valueOf(number.doubleValue());
        if (config instanceof Boolean bool) return Jval.valueOf(bool);
        if (config instanceof String string) return Jval.valueOf(string);
        if (config instanceof Object[] array) {
            Jval result = Jval.newArray();
            for (Object value : array) result.add(jsonConfig(value));
            return result;
        }
        return Jval.newObject()
                .put("type", config.getClass().getName())
                .put("value", String.valueOf(config));
    }

    private Jval sensorValueJson(Object value) {
        if (value == null || value == Senseable.noSensed) return null;
        if (value instanceof UnlockableContent content) return Jval.valueOf(content.name);
        if (value instanceof Team team) return Jval.valueOf(team.name);
        if (value instanceof Building building) {
            return Jval.newObject()
                    .put("block", building.block.name)
                    .put("id", building.id)
                    .put("x", tileOf(building.x))
                    .put("y", tileOf(building.y));
        }
        if (value instanceof Unit unit) {
            return Jval.newObject()
                    .put("type", unit.type.name)
                    .put("id", unit.id)
                    .put("x", tileOf(unit.x))
                    .put("y", tileOf(unit.y));
        }
        if (value instanceof Point2 point) {
            return Jval.newObject().put("x", point.x).put("y", point.y);
        }
        if (value instanceof Number number) return Jval.valueOf(number.doubleValue());
        if (value instanceof Boolean bool) return Jval.valueOf(bool);
        if (value instanceof String string) return Jval.valueOf(string);
        if (value instanceof Object[] array) {
            Jval result = Jval.newArray();
            for (Object entry : array) {
                Jval converted = sensorValueJson(entry);
                if (converted != null) result.add(converted);
            }
            return result;
        }
        return Jval.valueOf(value.getClass().getSimpleName());
    }

    private void putSensor(Jval result, String key, Senseable entity, LAccess access) {
        try {
            double value = entity.sense(access);
            if (!Double.isNaN(value) && !Double.isInfinite(value)) result.put(key, value);
        } catch (Throwable ignored) {
        }
    }

    private void putSensorObject(Jval result, String key, Senseable entity, LAccess access) {
        try {
            Jval value = sensorValueJson(entity.senseObject(access));
            if (value != null) result.put(key, value);
        } catch (Throwable ignored) {
        }
    }

    Jval entityJson(Senseable entity) {
        Jval result = Jval.newObject();
        if (entity instanceof Unit unit) {
            result.put("kind", "unit")
                    .put("id", unit.id)
                    .put("type", unit.type.name)
                    .put("name", unit.type.localizedName == null ? unit.type.name : unit.type.localizedName)
                    .put("team", unit.team.id)
                    .put("x", tileOf(unit.x))
                    .put("y", tileOf(unit.y))
                    .put("health", unit.health)
                    .put("maxHealth", unit.maxHealth)
                    .put("dead", unit.dead);
        } else if (entity instanceof Building building) {
            result.put("kind", "building")
                    .put("id", building.id)
                    .put("type", building.block.name)
                    .put("name", building.block.localizedName == null ? building.block.name : building.block.localizedName)
                    .put("team", building.team.id)
                    .put("x", tileOf(building.x))
                    .put("y", tileOf(building.y))
                    .put("health", building.health)
                    .put("maxHealth", building.maxHealth)
                    .put("dead", !building.isValid());
        } else {
            return result;
        }
        putSensor(result, "rotation", entity, LAccess.rotation);
        putSensor(result, "size", entity, LAccess.size);
        putSensor(result, "rangeTiles", entity, LAccess.range);
        putSensor(result, "solid", entity, LAccess.solid);
        return result;
    }

    Jval unitJson(Unit unit) {
        Jval result = Jval.newObject();
        putSensor(result, "health", unit, LAccess.health);
        putSensor(result, "maxHealth", unit, LAccess.maxHealth);
        result.put("x", tileOf(unit.x)).put("y", tileOf(unit.y));
        putSensor(result, "velocityX", unit, LAccess.velocityX);
        putSensor(result, "velocityY", unit, LAccess.velocityY);
        result.put("shootX", unit.aimX() / Vars.tilesize).put("shootY", unit.aimY() / Vars.tilesize);
        putSensor(result, "shooting", unit, LAccess.shooting);
        putSensor(result, "boosting", unit, LAccess.boosting);
        putSensor(result, "mining", unit, LAccess.mining);
        putSensor(result, "mineX", unit, LAccess.mineX);
        putSensor(result, "mineY", unit, LAccess.mineY);
        putSensor(result, "buildX", unit, LAccess.buildX);
        putSensor(result, "buildY", unit, LAccess.buildY);
        putSensor(result, "speed", unit, LAccess.speed);
        putSensor(result, "ammo", unit, LAccess.ammo);
        putSensor(result, "ammoCapacity", unit, LAccess.ammoCapacity);
        putSensor(result, "armor", unit, LAccess.armor);
        putSensor(result, "shield", unit, LAccess.shield);
        putSensor(result, "flag", unit, LAccess.flag);
        putSensor(result, "controlled", unit, LAccess.controlled);
        putSensor(result, "payloadCount", unit, LAccess.payloadCount);
        putSensor(result, "totalPayload", unit, LAccess.totalPayload);
        putSensor(result, "payloadCapacity", unit, LAccess.payloadCapacity);
        putSensorObject(result, "building", unit, LAccess.building);
        putSensorObject(result, "breaking", unit, LAccess.breaking);
        putSensorObject(result, "payloadType", unit, LAccess.payloadType);
        putSensorObject(result, "controller", unit, LAccess.controller);
        putSensorObject(result, "firstItem", unit, LAccess.firstItem);
        putSensorObject(result, "selectedBlock", unit, LAccess.selectedBlock);
        putSensor(result, "selectedRotation", unit, LAccess.selectedRotation);
        return result;
    }

    Jval buildingJson(Building building) {
        Jval result = Jval.newObject()
                .put("id", building.id)
                .put("block", building.block.name)
                .put("name", building.block.localizedName == null ? building.block.name : building.block.localizedName)
                .put("team", building.team.id)
                .put("x", tileOf(building.x))
                .put("y", tileOf(building.y))
                .put("tileX", building.tile.x)
                .put("tileY", building.tile.y)
                .put("size", building.block.size)
                .put("health", building.health)
                .put("maxHealth", building.block.health)
                .put("rotation", building.rotation)
                .put("solid", building.block.solid || building.checkSolid())
                .put("dead", !building.isValid());
        putSensor(result, "rangeTiles", building, LAccess.range);
        putSensor(result, "flag", building, LAccess.flag);
        putSensor(result, "breaking", building, LAccess.breaking);
        putSensor(result, "totalItems", building, LAccess.totalItems);
        putSensorObject(result, "firstItem", building, LAccess.firstItem);
        putSensor(result, "totalLiquids", building, LAccess.totalLiquids);
        putSensor(result, "totalPower", building, LAccess.totalPower);
        putSensor(result, "itemCapacity", building, LAccess.itemCapacity);
        putSensor(result, "liquidCapacity", building, LAccess.liquidCapacity);
        putSensor(result, "powerCapacity", building, LAccess.powerCapacity);
        putSensor(result, "powerNetIn", building, LAccess.powerNetIn);
        putSensor(result, "powerNetOut", building, LAccess.powerNetOut);
        putSensor(result, "powerNetStored", building, LAccess.powerNetStored);
        putSensor(result, "powerNetCapacity", building, LAccess.powerNetCapacity);
        putSensor(result, "ammo", building, LAccess.ammo);
        putSensor(result, "ammoCapacity", building, LAccess.ammoCapacity);
        putSensor(result, "currentAmmoType", building, LAccess.currentAmmoType);
        putSensor(result, "memoryCapacity", building, LAccess.memoryCapacity);
        putSensor(result, "heat", building, LAccess.heat);
        putSensor(result, "shield", building, LAccess.shield);
        putSensor(result, "armor", building, LAccess.armor);
        putSensor(result, "efficiency", building, LAccess.efficiency);
        putSensor(result, "progress", building, LAccess.progress);
        putSensor(result, "timescale", building, LAccess.timescale);
        putSensor(result, "enabled", building, LAccess.enabled);
        putSensor(result, "controlled", building, LAccess.controlled);
        putSensor(result, "payloadCount", building, LAccess.payloadCount);
        putSensor(result, "totalPayload", building, LAccess.totalPayload);
        putSensor(result, "payloadCapacity", building, LAccess.payloadCapacity);
        putSensor(result, "maxUnits", building, LAccess.maxUnits);
        putSensor(result, "buildX", building, LAccess.buildX);
        putSensor(result, "buildY", building, LAccess.buildY);
        putSensorObject(result, "config", building, LAccess.config);
        putSensorObject(result, "payloadType", building, LAccess.payloadType);
        if (building.items != null) {
            Jval items = Jval.newArray();
            for (Item item : Vars.content.items()) {
                int amount = building.items.get(item);
                if (amount > 0) items.add(Jval.newObject().put("item", item.name).put("amount", amount));
            }
            result.put("items", items);
        }
        if (building.liquids != null) {
            Jval liquids = Jval.newArray();
            for (Liquid liquid : Vars.content.liquids()) {
                float amount = building.liquids.get(liquid);
                if (amount > 0f) liquids.add(Jval.newObject()
                        .put("liquid", liquid.name)
                        .put("amount", amount)
                        .put("capacity", building.block.liquidCapacity));
            }
            result.put("liquidItems", liquids);
        }
        if (building instanceof ConstructBlock.ConstructBuild construction) {
            result.put("construction", true)
                    .put("targetBlock", construction.current == null ? "air" : construction.current.name)
                    .put("previousBlock", construction.previous == null ? "air" : construction.previous.name)
                    .put("constructing", !construction.activeDeconstruct)
                    .put("deconstructing", construction.activeDeconstruct)
                    .put("constructionProgress", construction.progress);
        }
        if (building instanceof Drill.DrillBuild drill) {
            result.put("lastDrillSpeedPerSecond", drill.lastDrillSpeed * 60f)
                    .put("dominantItem", drill.dominantItem == null ? null : drill.dominantItem.name)
                    .put("dominantItems", drill.dominantItems);
        }
        if (building.block instanceof Conveyor conveyor) {
            result.put("beltSpeed", conveyor.displayedSpeed)
                    .put("itemsPerSecond", conveyor.displayedSpeed);
            if (building instanceof Conveyor.ConveyorBuild belt) {
                Jval queue = Jval.newArray();
                for (int i = belt.len - 1; i >= 0; i--) {
                    if (belt.ids[i] != null) queue.add(belt.ids[i].name);
                }
                result.put("queueLength", belt.len)
                        .put("queue", queue)
                        .put("blockedReason", conveyorBlockedReason(belt));
            }
        }
        if (building instanceof ItemBridge.ItemBridgeBuild bridge) {
            Jval incoming = Jval.newArray();
            for (int i = 0; i < bridge.incoming.size; i++) incoming.add(bridge.incoming.items[i]);
            Jval bridgeJson = Jval.newObject()
                    .put("link", bridge.link)
                    .put("incoming", incoming)
                    .put("transportTime", building.block instanceof ItemBridge itemBridge ? itemBridge.transportTime : 0f)
                    .put("transportCounter", bridge.transportCounter)
                    .put("warmup", bridge.warmup)
                    .put("moved", bridge.moved)
                    .put("wasMoved", bridge.wasMoved);
            if (building.block instanceof BufferedItemBridge buffered) {
                bridgeJson.put("bufferCapacity", buffered.bufferCapacity)
                        .put("speed", buffered.speed)
                        .put("displayedSpeed", buffered.displayedSpeed);
            }
            result.put("bridge", bridgeJson);
        }
        return result;
    }

    private String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >> 4) & 0xf, 16));
            result.append(Character.forDigit(value & 0xf, 16));
        }
        return result.toString();
    }

    private Jval deconstructTargetStatus(Op op) {
        Jval list = Jval.newArray();
        if (op.targetTiles == null) return list;
        for (Jval target : op.targetTiles.asArray()) {
            int x = target.get("x").asInt();
            int y = target.get("y").asInt();
            boolean gone = !Vars.world.tiles.in(x, y) || Vars.world.tile(x, y).block() == Blocks.air;
            list.add(Jval.newObject()
                    .put("x", x)
                    .put("y", y)
                    .put("status", gone ? "done" : "pending"));
        }
        return list;
    }

    private boolean isPlayerUnit(Unit unit) {
        if (unit == null) return false;
        if (unit.isPlayer() || unit.controller() instanceof mindustry.gen.Player) return true;
        for (mindustry.gen.Player player : Groups.player) {
            // InputHandler keeps these transient references while switching
            // bodies; deleting either unit can trigger ValidateException.
            if (player.unit() == unit || player.justSwitchFrom() == unit || player.justSwitchTo() == unit) return true;
        }
        return !Vars.headless && Vars.player != null
                && (Vars.player.unit() == unit || Vars.player.justSwitchFrom() == unit || Vars.player.justSwitchTo() == unit);
    }

    private boolean playerTransitioning() {
        for (mindustry.gen.Player player : Groups.player) {
            Unit unit = player.unit();
            if (unit == null || unit.dead || !unit.isValid()) return true;
        }
        return false;
    }

    private void removePersistedAssistantBodies() {
        if (playerTransitioning()) return;
        Seq<Unit> stale = new Seq<>();
        for (Unit candidate : Groups.unit) {
            if (candidate.flag() == ASSISTANT_FLAG && !isPlayerUnit(candidate)) stale.add(candidate);
        }
        for (Unit candidate : stale) {
            Log.info("[mindustry-agent] removing persisted assistant body id=" + candidate.id);
            candidate.remove();
        }
    }

    Jval payloadJson(Unit unit) {
        Jval result = Jval.newArray();
        if (unit instanceof Payloadc payloadc) {
            for (Payload payload : payloadc.payloads()) {
                result.add(Jval.newObject()
                        .put("type", payload instanceof UnitPayload ? "unit" : payload instanceof BuildPayload ? "block" : "payload")
                        .put("content", payload.content() == null ? "" : payload.content().name)
                        .put("size", payload.size())
                        .put("x", tileOf(payload.x()))
                        .put("y", tileOf(payload.y())));
            }
        }
        return result;
    }

    void clearControlledBuildingTargets() {
        if (controlledBuilding instanceof Turret.TurretBuild turret) {
            turret.target = null;
            turret.targetPos.setZero();
            turret.logicShooting = false;
            turret.logicControlTime = -1f;
            turret.isShooting = false;
        }
    }

    private Jval controlJson() {
        if (!controllingBuilding || controlledBuilding == null) {
            return Jval.newObject().put("mode", "unit");
        }
        Jval result = Jval.newObject()
                .put("mode", "building")
                .put("buildingId", controlledBuilding.id)
                .put("block", controlledBuilding.block.name)
                .put("x", controlledBuilding.tileX())
                .put("y", controlledBuilding.tileY());
        if (controlledBuilding instanceof ControlBlock controlBlock) {
            Unit pseudo = controlBlock.unit();
            if (pseudo != null) {
                result.put("unitId", pseudo.id)
                        .put("unitType", pseudo.type == null ? "" : pseudo.type.name)
                        .put("aimX", pseudo.aimX() / Vars.tilesize)
                        .put("aimY", pseudo.aimY() / Vars.tilesize);
            }
        }
        return result;
    }

    private void cleanupStrayAssistantBodies() {
        if (assistant == null || playerTransitioning()) return;
        Seq<Unit> stray = new Seq<>();
        for (Unit candidate : Groups.unit) {
            if (candidate != assistant && !isPlayerUnit(candidate)
                    && (candidate.controller() instanceof ProbeController || candidate.flag() == ASSISTANT_FLAG)) {
                stray.add(candidate);
            }
        }
        for (Unit candidate : stray) {
            // Only one ProbeController body may exist. A second one is a
            // stale body from an aborted possess/respawn; remove it.
            Log.warn("[mindustry-agent] removing stray assistant body id=" + candidate.id);
            candidate.remove();
        }
    }

    void ensureAssistant() {
        if (possessing) return;
        if (!autoRespawn && assistant != null && assistant.dead) return;
        if (assistant != null && assistant.isValid() && !assistant.dead) return;

        Team team = assistant != null ? assistant.team : Vars.state.rules.defaultTeam;
        CoreBuild core = team.core();
        if (core == null) return;
        spawnAssistantAt(core);
    }

    void spawnAssistantAt(CoreBuild core) {
        if (core == null) return;
        Team team = core.team;
        UnitType coreType = ((CoreBlock) core.block).unitType;
        UnitType type = assistantTypes.get(coreType.name);
        if (type == null) type = assistantType != null ? assistantType : coreType;
        Unit unit = type.create(team);
        unit.x = core.x;
        unit.y = core.y;
        unit.health = type.health;
        unit.maxHealth = type.health;
        // Do NOT set spawnedByCore here: the engine despawns any non-player unit
        // with that flag on its next update. The probe tracks home bodies itself.
        unit.spawnedByCore(false);
        unit.flag(ASSISTANT_FLAG);
        controller = new ProbeController();
        unit.controller(controller);
        // Campaign tutorial saves can have Rules.unitCap=0. The assistant is
        // explicitly outside the population cap, but the engine checks the cap
        // inside Unit.add(); bypass it only for this add call.
        boolean oldIgnoreUnitCap = team.ignoreUnitCap;
        team.ignoreUnitCap = true;
        try {
            unit.add();
        } finally {
            team.ignoreUnitCap = oldIgnoreUnitCap;
        }
        assistant = unit;
        homeBody = unit;
        Log.info("[mindustry-agent] assistant spawned: id=" + unit.id + " type=" + type.name + " team=" + team.name
                + " valid=" + unit.isValid() + " added=" + unit.isAdded() + " dead=" + unit.dead + " health=" + unit.health);
    }

    CoreBuild findTeamCore(int coreId) {
        if (assistant == null) return null;
        for (CoreBuild core : assistant.team.cores()) {
            if (core.id == coreId) return core;
        }
        return null;
    }

    private void updateMoveOps() {
        if (assistant == null || controller == null) return;
        long tick = (long) Vars.state.tick;
        for (Op op : ops.values()) {
            if ("move".equals(op.kind) && "running".equals(op.status)
                    && op.startUnitId >= 0 && (assistant.dead || assistant.id != op.startUnitId)) {
                op.status = "failed";
                op.progress = 0f;
                op.data = Jval.newObject().put("code", "assistant_gone");
                controller.target = null;
                assistant.moveAt(new Vec2());
                assistant.vel.setZero();
                continue;
            }
            if ("move".equals(op.kind) && "running".equals(op.status) && op.timeoutTick > 0 && tick >= op.timeoutTick) {
                op.status = "failed";
                op.data = Jval.newObject().put("code", "timeout").put("timeoutTicks", (long) (op.timeoutTick - op.createdTick));
                controller.target = null;
                assistant.moveAt(new Vec2());
                assistant.vel.setZero();
            }
        }
        Vec2 target = controller.target;
        if (target == null) return;

        float distance = (float) Math.hypot(target.x - assistant.x, target.y - assistant.y);
        for (Op op : ops.values()) {
            if (!"move".equals(op.kind) || !"running".equals(op.status)) continue;
            op.progress = Math.max(0f, Math.min(0.99f, 1f - distance / Math.max(1f, op.startDistance)));
            if (distance <= op.arriveRadius) {
                op.status = "done";
                op.progress = 1f;
                op.data = Jval.newObject()
                        .put("x", tileOf(assistant.x))
                        .put("y", tileOf(assistant.y));
                controller.target = null;
                assistant.moveAt(new Vec2());
                assistant.vel.setZero();
            }
        }
    }

    private void handle(Command command) {
        Jval request = command.request;
        String op = request.getString("op", "");

        if (requireAuth && !"hello".equals(op) && !token.equals(request.getString("token", ""))) {
            replyError(command, "unauthorized", "Missing or invalid probe token");
            return;
        }

        if (OpRegistry.isDebug(op) && !DEBUG_OPS) {
            replyError(command, "debug_disabled",
                    "Debug ops are disabled by default; set PROBE_ENABLE_DEBUG_OPS=1 only for test fixtures");
            return;
        }

                if ("set_require_writer".equals(op)) {
            debugActions.handleSetRequireWriter(command, request, op);
            return;
        }

                if ("claim_writer".equals(op)) {
            debugActions.handleClaimWriter(command, request, op);
            return;
        }

                if ("renew_writer".equals(op)) {
            debugActions.handleRenewWriter(command, request, op);
            return;
        }

                if ("release_writer".equals(op)) {
            debugActions.handleReleaseWriter(command, request, op);
            return;
        }

        if (requireWriter && !OpRegistry.isReadOnly(op) && !"set_writes_enabled".equals(op)) {
            String supplied = request.getString("writerToken", "");
            if (writerToken.isEmpty() || !writerToken.equals(supplied) || System.currentTimeMillis() >= writerExpires) {
                replyError(command, "writer_required", "A writer lease is required for this operation");
                return;
            }
        }

        if (OpRegistry.needsCapacity(op)) {
            pruneOps();
            if (ops.size() >= MAX_OPS) {
                replyError(command, "op_capacity", "Too many live game operations");
                return;
            }
        }

                if ("set_writes_enabled".equals(op)) {
            debugActions.handleSetWritesEnabled(command, request, op);
            return;
        }

                if ("set_paused".equals(op)) {
            debugActions.handleSetPaused(command, request, op);
            return;
        }

                if ("get_build_state".equals(op)) {
            debugActions.handleGetBuildState(command, request, op);
            return;
        }

        if (!writesEnabled && !OpRegistry.isReadOnly(op)) {
            replyError(command, "writes_disabled", "Probe writes are disabled");
            return;
        }

                if ("pause".equals(op) || "resume".equals(op)) {
            metaActions.handlePauseResume(command, request, op);
            return;
        }

        if (Vars.state.isGame() && Vars.state.gameOver && !OpRegistry.isReadOnly(op) && !"resume".equals(op)) {
            replyError(command, "game_over", "The current game is over; reload the map to start a new session");
            return;
        }

        if (pausedState && !OpRegistry.isReadOnly(op) && !"resume".equals(op)) {
            replyError(command, "game_paused", "Game is paused");
            return;
        }

                if ("hello".equals(op)) {
            metaActions.handleHello(command, request, op);
            return;
        }

                if ("ping".equals(op)) {
            metaActions.handlePing(command, request, op);
            return;
        }

                if ("get_map_manifest".equals(op)) {
            readActions.handleGetMapManifest(command, request, op);
            return;
        }

                if ("get_context".equals(op)) {
            readActions.handleGetContext(command, request, op);
            return;
        }

                if ("get_action_result".equals(op)) {
            readActions.handleGetActionResult(command, request, op);
            return;
        }

                if ("get_action_log".equals(op)) {
            readActions.handleGetActionLog(command, request, op);
            return;
        }

                if ("get_events".equals(op)) {
            readActions.handleGetEvents(command, request, op);
            return;
        }

                if ("get_content".equals(op)) {
            readActions.handleGetContent(command, request, op);
            return;
        }

                if ("get_config_schema".equals(op)) {
            readActions.handleGetConfigSchema(command, request, op);
            return;
        }

                if ("get_tile".equals(op)) {
            readActions.handleGetTile(command, request, op);
            return;
        }

                if ("get_spawns".equals(op)) {
            readActions.handleGetSpawns(command, request, op);
            return;
        }

                if ("get_capabilities".equals(op)) {
            readActions.handleGetCapabilities(command, request, op);
            return;
        }

                if ("query_area".equals(op)) {
            readActions.handleQueryArea(command, request, op);
            return;
        }

                if ("get_area".equals(op)) {
            readActions.handleGetArea(command, request, op);
            return;
        }

                if ("withdraw".equals(op) || "deposit".equals(op)) {
            buildActions.handleWithdrawDeposit(command, request, op);
            return;
        }

                if ("configure".equals(op)) {
            buildActions.handleConfigure(command, request, op);
            return;
        }

                if ("command_units".equals(op)) {
            unitActions.handleCommandUnits(command, request, op);
            return;
        }

                if ("boost".equals(op)) {
            unitActions.handleBoost(command, request, op);
            return;
        }

                if ("pickup_payload".equals(op)) {
            unitActions.handlePickupPayload(command, request, op);
            return;
        }

                if ("drop_payload".equals(op)) {
            unitActions.handleDropPayload(command, request, op);
            return;
        }

                if ("set_stance".equals(op)) {
            unitActions.handleSetStance(command, request, op);
            return;
        }

                if ("stop".equals(op)) {
            unitActions.handleStop(command, request, op);
            return;
        }

                if ("get_queue".equals(op)) {
            readActions.handleGetQueue(command, request, op);
            return;
        }

                if ("get_flow".equals(op)) {
            readActions.handleGetFlow(command, request, op);
            return;
        }

                if ("pause_queue".equals(op) || "resume_queue".equals(op)) {
            buildActions.handlePauseQueueResumeQueue(command, request, op);
            return;
        }

                if ("clear_queue".equals(op)) {
            buildActions.handleClearQueue(command, request, op);
            return;
        }

                if ("spawn_ally".equals(op)) {
            debugActions.handleSpawnAlly(command, request, op);
            return;
        }

                if ("set_type_player_controllable".equals(op)) {
            debugActions.handleSetTypePlayerControllable(command, request, op);
            return;
        }

                if ("list_unit_types".equals(op)) {
            readActions.handleListUnitTypes(command, request, op);
            return;
        }

                if ("set_possession_allowed".equals(op)) {
            debugActions.handleSetPossessionAllowed(command, request, op);
            return;
        }

                if ("set_pause_disabled".equals(op)) {
            debugActions.handleSetPauseDisabled(command, request, op);
            return;
        }

                if ("rotate_data_token".equals(op)) {
            metaActions.handleRotateDataToken(command, request, op);
            return;
        }

                if ("start_wave".equals(op)) {
            debugActions.handleStartWave(command, request, op);
            return;
        }

                if ("set_core_items".equals(op)) {
            debugActions.handleSetCoreItems(command, request, op);
            return;
        }

                if ("give".equals(op)) {
            debugActions.handleGive(command, request, op);
            return;
        }

                if ("remove_unit".equals(op)) {
            debugActions.handleRemoveUnit(command, request, op);
            return;
        }

                if ("kill_assistant".equals(op)) {
            debugActions.handleKillAssistant(command, request, op);
            return;
        }

                if ("set_health".equals(op)) {
            debugActions.handleSetHealth(command, request, op);
            return;
        }

                if ("destroy_core".equals(op)) {
            debugActions.handleDestroyCore(command, request, op);
            return;
        }

                if ("possess".equals(op)) {
            unitActions.handlePossess(command, request, op);
            return;
        }

                if ("control_building".equals(op)) {
            unitActions.handleControlBuilding(command, request, op);
            return;
        }

                if ("release_building".equals(op)) {
            unitActions.handleReleaseBuilding(command, request, op);
            return;
        }

                if ("release".equals(op)) {
            unitActions.handleRelease(command, request, op);
            return;
        }

                if ("respawn".equals(op)) {
            unitActions.handleRespawn(command, request, op);
            return;
        }

                if ("list_controllable_blocks".equals(op)) {
            readActions.handleListControllableBlocks(command, request, op);
            return;
        }

                if ("spawn_ally_building".equals(op)) {
            debugActions.handleSpawnAllyBuilding(command, request, op);
            return;
        }

                if ("spawn_enemy_building".equals(op)) {
            debugActions.handleSpawnEnemyBuilding(command, request, op);
            return;
        }

                if ("spawn_ally_core".equals(op)) {
            debugActions.handleSpawnAllyCore(command, request, op);
            return;
        }

                if ("get_tech_tree".equals(op)) {
            readActions.handleGetTechTree(command, request, op);
            return;
        }

                if ("research".equals(op)) {
            buildActions.handleResearch(command, request, op);
            return;
        }

                if ("deconstruct".equals(op)) {
            buildActions.handleDeconstruct(command, request, op);
            return;
        }

                if ("repair".equals(op)) {
            buildActions.handleRepair(command, request, op);
            return;
        }

                if ("cancel".equals(op)) {
            unitActions.handleCancel(command, request, op);
            return;
        }

                if ("set_floor".equals(op)) {
            debugActions.handleSetFloor(command, request, op);
            return;
        }

                if ("damage_building".equals(op)) {
            debugActions.handleDamageBuilding(command, request, op);
            return;
        }

                if ("attack".equals(op)) {
            unitActions.handleAttack(command, request, op);
            return;
        }

                if ("follow".equals(op)) {
            unitActions.handleFollow(command, request, op);
            return;
        }

                if ("mine".equals(op)) {
            unitActions.handleMine(command, request, op);
            return;
        }

                if ("get_unit".equals(op)) {
            readActions.handleGetUnit(command, request, op);
            return;
        }

                if ("emit_event".equals(op)) {
            debugActions.handleEmitEvent(command, request, op);
            return;
        }

                if ("spawn_enemy".equals(op)) {
            debugActions.handleSpawnEnemy(command, request, op);
            return;
        }

                if ("move_to".equals(op)) {
            unitActions.handleMoveTo(command, request, op);
            return;
        }

                if ("build".equals(op)) {
            buildActions.handleBuild(command, request, op);
            return;
        }

        replyError(command, "bad_request", "Unknown op " + op);
    }

    Jval contentMeta(UnlockableContent content) {
        boolean detailsVisible = content.details != null && (content.unlocked() || !content.hideDetails);
        boolean unlockedNowHost;
        try {
            unlockedNowHost = content.unlockedNowHost();
        } catch (Throwable ignored) {
            unlockedNowHost = content.unlocked();
        }
        return Jval.newObject()
                .put("localizedName", content.localizedName == null ? content.name : content.localizedName)
                .put("description", content.description == null ? "" : content.description)
                .put("details", detailsVisible ? content.details : "")
                .put("detailsLocked", content.details != null && !detailsVisible)
                .put("databaseCategory", content.databaseCategory == null ? content.getContentType().name() : content.databaseCategory)
                .put("databaseTag", content.databaseTag == null ? "default" : content.databaseTag)
                .put("unlocked", content.unlocked())
                .put("unlockedNowHost", unlockedNowHost)
                .put("alwaysUnlocked", content.alwaysUnlocked)
                .put("banned", content.isBanned())
                .put("hidden", content.isHidden())
                .put("hideDatabase", content.hideDatabase)
                .put("credit", content.credit == null ? "" : content.credit);
    }

    Jval itemParameters(Item item) {
        return Jval.newObject()
                .put("hardness", item.hardness)
                .put("explosiveness", item.explosiveness)
                .put("flammability", item.flammability)
                .put("radioactivity", item.radioactivity)
                .put("charge", item.charge)
                .put("cost", item.cost)
                .put("healthScaling", item.healthScaling)
                .put("lowPriority", item.lowPriority);
    }

    Jval liquidParameters(Liquid liquid) {
        return Jval.newObject()
                .put("gas", liquid.gas)
                .put("flammability", liquid.flammability)
                .put("temperature", liquid.temperature)
                .put("heatCapacity", liquid.heatCapacity)
                .put("viscosity", liquid.viscosity)
                .put("explosiveness", liquid.explosiveness)
                .put("blockReactive", liquid.blockReactive)
                .put("coolant", liquid.coolant)
                .put("moveThroughBlocks", liquid.moveThroughBlocks)
                .put("incinerable", liquid.incinerable)
                .put("boilPoint", liquid.boilPoint)
                .put("hidden", liquid.hidden)
                .put("effect", liquid.effect == null ? "" : liquid.effect.name);
    }

    private Jval ammoJson(String kind, String name, BulletType bullet) {
        return Jval.newObject()
                .put(kind, name)
                .put("ammoMultiplier", bullet.ammoMultiplier)
                .put("ammoPerItem", bullet.ammoMultiplier)
                .put("reloadMultiplier", bullet.reloadMultiplier)
                .put("rangeChange", bullet.rangeChange)
                .put("damage", bullet.damage)
                .put("splashDamage", bullet.splashDamage)
                .put("lifetime", bullet.lifetime)
                .put("speed", bullet.speed)
                .put("collidesAir", bullet.collidesAir)
                .put("collidesGround", bullet.collidesGround)
                .put("bullet", bullet.getClass().getSimpleName());
    }

    private Jval turretParameters(Turret turret) {
        Jval result = Jval.newObject()
                .put("maxAmmo", turret.maxAmmo)
                .put("ammoPerShot", turret.ammoPerShot)
                .put("reloadTicks", turret.reload)
                .put("range", tileOf(turret.range))
                .put("minRange", tileOf(turret.minRange))
                .put("targetAir", turret.targetAir)
                .put("targetGround", turret.targetGround);
        Jval ammoTypes = Jval.newArray();
        if (turret instanceof ItemTurret itemTurret) {
            for (var entry : itemTurret.ammoTypes.entries()) {
                ammoTypes.add(ammoJson("item", entry.key.name, entry.value));
            }
        } else if (turret instanceof LiquidTurret liquidTurret) {
            for (var entry : liquidTurret.ammoTypes.entries()) {
                ammoTypes.add(ammoJson("liquid", entry.key.name, entry.value));
            }
        }
        if (ammoTypes.asArray().size > 0) result.put("ammoTypes", ammoTypes);
        return result;
    }

    private String blockRole(Block block) {
        if (block instanceof Drill || block instanceof BeamDrill || block instanceof BurstDrill) return "drill";
        if (block instanceof Pump) return "pump";
        if (block instanceof Turret) return "turret";
        if (block instanceof CoreBlock) return "core";
        if (block instanceof UnitFactory || block instanceof Reconstructor || block instanceof UnitAssembler) return "unit-factory";
        if (block instanceof GenericCrafter || block instanceof Separator || block instanceof WallCrafter) return "factory";
        if (block instanceof PowerGenerator || block instanceof PowerNode) return "power";
        if (block instanceof Conveyor) return "conveyor";
        if (block instanceof Wall) return "wall";
        if (block instanceof LogicBlock) return "logic";
        return "block";
    }

    private Jval blockFunctionalJson(Block block) {
        return Jval.newObject()
                .put("hasItems", block.hasItems)
                .put("hasLiquids", block.hasLiquids)
                .put("hasPower", block.hasPower)
                .put("consumesPower", block.consPower != null)
                .put("outputsPower", block.outputsPower)
                .put("requiresOre", block instanceof Drill || block instanceof BeamDrill || block instanceof BurstDrill)
                .put("requiresLiquidFloor", block instanceof Pump)
                .put("configurable", block.configurable);
    }

    private Jval itemNamesJson(Seq<Item> items) {
        Jval result = Jval.newArray();
        if (items == null) return result;
        for (Item item : items) {
            if (item != null) result.add(item.name);
        }
        return result;
    }

    private float drillEffectiveBoost(Drill drill) {
        float raw = drill.liquidBoostIntensity;
        // DrillBuild.updateTile feeds the same speed into warmup, so the
        // steady output is raw^2. BurstDrill overrides updateTile and uses a
        // linear speed multiplier.
        return drill instanceof BurstDrill ? raw : raw * raw;
    }

    private Jval drillSpeedsJson(Drill drill) {
        Jval result = Jval.newArray();
        for (Block block : Vars.content.blocks()) {
            if (!(block instanceof Floor floor) || floor.wallOre || floor.itemDrop == null) continue;
            Item item = floor.itemDrop;
            if (item.hardness > drill.tier) continue;
            if (drill.blockedItems != null && drill.blockedItems.contains(item)) continue;
            float multiplier = drill.drillMultipliers.get(item, 1f);
            float ticks = (drill.drillTime + drill.hardnessDrillMultiplier * item.hardness) / Math.max(0.0001f, multiplier);
            boolean present = false;
            try {
                present = Vars.indexer != null && Vars.indexer.isBlockPresent(floor);
            } catch (Throwable ignored) {
            }
            result.add(Jval.newObject()
                    .put("floor", floor.name)
                    .put("item", item.name)
                    .put("hardness", item.hardness)
                    .put("drillTier", drill.tier)
                    .put("drillTimeTicks", drill.drillTime)
                    .put("speedMultiplier", multiplier)
                    .put("secondsPerItem", ticks / 60f)
                    .put("itemsPerSecond", 60f / Math.max(0.0001f, ticks) * drill.size * drill.size)
                    .put("coverageTiles", drill.size * drill.size)
                    .put("boostMultiplier", drill.liquidBoostIntensity)
                    .put("runtimeSpeedMultiplier", drillEffectiveBoost(drill))
                    .put("steadyStateMultiplier", drillEffectiveBoost(drill))
                    .put("coreDatabaseBoost", drillEffectiveBoost(drill))
                    .put("liquidBoostIntensity", drill.liquidBoostIntensity)
                    .put("presentInWorld", present));
        }
        return result;
    }

    Jval blockParameters(Block block) {
        Jval result = Jval.newObject()
                .put("role", blockRole(block))
                .put("category", block.category == null ? "" : block.category.name())
                .put("buildVisibility", block.buildVisibility != null && block.buildVisibility.visible())
                .put("buildCostMultiplier", block.buildCostMultiplier)
                .put("breakable", block.breakable)
                .put("alwaysReplace", block.alwaysReplace)
                .put("solid", block.solid)
                .put("rotate", block.rotate)
                .put("update", block.update)
                .put("functional", blockFunctionalJson(block))
                .put("buildTimeTicks", block.buildTime)
                .put("itemCapacity", block.itemCapacity);
        if (block instanceof Turret turret) result.put("turret", turretParameters(turret));
        Jval inputs = Jval.newArray();
        for (mindustry.world.consumers.Consume consume : block.consumers) {
            if (consume instanceof ConsumeItems itemConsume) {
                for (ItemStack stack : itemConsume.items) {
                    inputs.add(Jval.newObject()
                            .put("item", stack.item.name)
                            .put("amount", stack.amount)
                            .put("optional", consume.optional)
                            .put("booster", consume.booster));
                }
            } else if (consume instanceof ConsumeLiquids liquidConsume) {
                for (LiquidStack stack : liquidConsume.liquids) {
                    inputs.add(Jval.newObject()
                            .put("liquid", stack.liquid.name)
                            .put("amount", stack.amount)
                            .put("amountPerSecond", stack.amount * 60f)
                            .put("optional", consume.optional)
                            .put("booster", consume.booster));
                }
            } else if (consume instanceof ConsumeLiquid liquidConsume) {
                inputs.add(Jval.newObject()
                        .put("liquid", liquidConsume.liquid.name)
                        .put("amount", liquidConsume.amount)
                        .put("amountPerSecond", liquidConsume.amount * 60f)
                        .put("optional", consume.optional)
                        .put("booster", consume.booster));
            }
        }
        if (inputs.asArray().size > 0) result.put("inputs", inputs);
        if (block instanceof GenericCrafter crafter) {
            Jval liquidOutputs = Jval.newArray();
            LiquidStack[] liquids = crafter.outputLiquids;
            if (liquids == null && crafter.outputLiquid != null) liquids = new LiquidStack[]{crafter.outputLiquid};
            if (liquids != null) {
                for (LiquidStack stack : liquids) {
                    if (stack == null || stack.liquid == null) continue;
                    liquidOutputs.add(Jval.newObject()
                            .put("liquid", stack.liquid.name)
                            .put("amount", stack.amount)
                            .put("perSecond", crafter.craftTime > 0f ? stack.amount * 60f / crafter.craftTime : 0f));
                }
            }
            if (liquidOutputs.asArray().size > 0) result.put("liquidOutputs", liquidOutputs);
        }
        if (block instanceof Drill drill) {
            result.put("drillTier", drill.tier)
                    .put("drillTimeTicks", drill.drillTime)
                    .put("hardnessDrillMultiplier", drill.hardnessDrillMultiplier)
                    .put("coverageTiles", drill.size * drill.size)
                    .put("boostMultiplier", drill.liquidBoostIntensity)
                    .put("runtimeSpeedMultiplier", drillEffectiveBoost(drill))
                    .put("steadyStateMultiplier", drillEffectiveBoost(drill))
                    .put("coreDatabaseBoost", drillEffectiveBoost(drill))
                    .put("liquidBoostIntensity", drill.liquidBoostIntensity)
                    .put("blockedItems", itemNamesJson(drill.blockedItems))
                    .put("drillSpeeds", drillSpeedsJson(drill));
        }
        if (block instanceof Pump pump) {
            result.put("pumpAmountPerTick", pump.pumpAmount)
                    .put("liquidPerSecond", pump.pumpAmount * 60f)
                    .put("liquidSource", "tile.floor.liquidDrop; query get_tile/get_area");
        }
        if (block.consPower != null) {
            ConsumePower power = block.consPower;
            result.put("power", Jval.newObject()
                    .put("usagePerTick", power.usage)
                    .put("usePerSecond", power.usage * 60f)
                    .put("capacity", power.capacity)
                    .put("buffered", power.buffered));
        }
        if (block instanceof PowerGenerator generator) {
            result.put("powerProductionPerSecond", generator.powerProduction * 60f);
        }
        if (block instanceof PowerNode node) {
            result.put("laserRangeTiles", node.laserRange);
        }
        if (block instanceof Conveyor conveyor) {
            result.put("beltSpeed", conveyor.displayedSpeed)
                    .put("itemsPerSecond", conveyor.displayedSpeed);
        }
        if (block instanceof GenericCrafter crafter) {
            result.put("craftTimeTicks", crafter.craftTime)
                    .put("craftsPerSecond", crafter.craftTime > 0f ? 60f / crafter.craftTime : 0f);
            if (crafter.outputItems != null) {
                result.put("outputs", stacksJson(crafter.outputItems));
            } else if (crafter.outputItem != null) {
                result.put("outputs", stacksJson(new ItemStack[]{crafter.outputItem}));
            }
        }
        if (block instanceof Separator separator) {
            result.put("craftTimeTicks", separator.craftTime)
                    .put("craftsPerSecond", separator.craftTime > 0f ? 60f / separator.craftTime : 0f)
                    .put("outputs", separatorOutputsJson(separator.results));
        }
        if (block instanceof Drill drill) {
            result.put("drillTimeTicks", drill.drillTime)
                    .put("hardnessDrillMultiplier", drill.hardnessDrillMultiplier);
        }
        if (block instanceof BeamDrill beam) {
            result.put("drillTimeTicks", beam.drillTime)
                    .put("beamRangeTiles", beam.range);
        }
        if (block instanceof WallCrafter wall) {
            result.put("drillTimeTicks", wall.drillTime);
            if (wall.output != null) {
                result.put("outputs", Jval.newArray().add(Jval.newObject()
                        .put("item", wall.output.name)
                        .put("amount", 1)));
            }
        }
        if (block instanceof Pump pump) {
            result.put("pumpAmountPerTick", pump.pumpAmount)
                    .put("liquidPerSecond", pump.pumpAmount * 60f * pump.size * pump.size);
        }
        if (block instanceof UnitFactory factory) {
            Jval plans = Jval.newArray();
            for (UnitFactory.UnitPlan plan : factory.plans) {
                if (plan == null || plan.unit == null) continue;
                plans.add(Jval.newObject()
                        .put("unit", plan.unit.name)
                        .put("timeTicks", plan.time)
                        .put("timeSeconds", plan.time / 60f)
                        .put("requirements", stacksJson(plan.requirements)));
            }
            if (plans.asArray().size > 0) result.put("plans", plans);
        }
        if (block instanceof Reconstructor reconstructor) {
            result.put("constructTimeTicks", reconstructor.constructTime)
                    .put("constructTimeSeconds", reconstructor.constructTime / 60f);
            Jval upgrades = Jval.newArray();
            for (UnitType[] pair : reconstructor.upgrades) {
                if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) continue;
                upgrades.add(Jval.newObject().put("from", pair[0].name).put("to", pair[1].name));
            }
            if (upgrades.asArray().size > 0) result.put("upgrades", upgrades);
        }
        if (block instanceof UnitAssembler assembler) {
            Jval plans = Jval.newArray();
            for (UnitAssembler.AssemblerUnitPlan plan : assembler.plans) {
                if (plan == null || plan.unit == null) continue;
                Jval requirements = Jval.newArray();
                if (plan.requirements != null) {
                    for (PayloadStack stack : plan.requirements) {
                        if (stack == null || stack.item == null) continue;
                        requirements.add(Jval.newObject()
                                .put("item", stack.item.name)
                                .put("type", stack.item instanceof Liquid ? "liquid" : "item")
                                .put("amount", stack.amount));
                    }
                }
                plans.add(Jval.newObject()
                        .put("unit", plan.unit.name)
                        .put("timeTicks", plan.time)
                        .put("timeSeconds", plan.time / 60f)
                        .put("requirements", requirements));
            }
            if (plans.asArray().size > 0) result.put("plans", plans);
        }
        if (block instanceof CoreBlock core && core.unitType != null) {
            result.put("unitType", core.unitType.name);
        }
        if (block instanceof Wall wall) {
            result.put("armor", wall.armor);
        }
        return result;
    }

    float safeWeaponDps(Weapon weapon) {
        try {
            return weapon.dps();
        } catch (Throwable ignored) {
            return 0f;
        }
    }

    Jval unitParameters(UnitType type) {
        Jval weapons = Jval.newArray();
        for (Weapon weapon : type.weapons) {
            if (weapon == null) continue;
            Jval entry = Jval.newObject()
                    .put("name", weapon.name == null ? "" : weapon.name)
                    .put("reloadTicks", weapon.reload)
                    .put("display", weapon.display)
                    .put("controllable", weapon.controllable)
                    .put("rotate", weapon.rotate)
                    .put("inaccuracy", weapon.inaccuracy)
                    .put("shootCone", weapon.shootCone);
            try {
                entry.put("range", tileOf(weapon.range()));
            } catch (Throwable ignored) {
                entry.put("range", 0f);
            }
            try {
                entry.put("shotsPerSecond", weapon.shotsPerSec());
            } catch (Throwable ignored) {
                entry.put("shotsPerSecond", 0f);
            }
            try {
                entry.put("dpsEstimate", weapon.dps());
            } catch (Throwable ignored) {
                entry.put("dpsEstimate", 0f);
            }
            BulletType bullet = weapon.bullet;
            if (bullet != null) {
                entry.put("damage", bullet.damage);
                entry.put("bullet", Jval.newObject()
                        .put("type", bullet.getClass().getSimpleName())
                        .put("damage", bullet.damage)
                        .put("splashDamage", bullet.splashDamage)
                        .put("splashDamageRadius", bullet.splashDamageRadius)
                        .put("speed", bullet.speed)
                        .put("lifetimeTicks", bullet.lifetime)
                        .put("range", bullet.range)
                        .put("hitSize", bullet.hitSize)
                        .put("pierce", bullet.pierce)
                        .put("pierceCap", bullet.pierceCap));
            }
            weapons.add(entry);
        }
        Jval abilities = Jval.newArray();
        for (var ability : type.abilities) {
            if (ability != null) abilities.add(ability.getClass().getSimpleName());
        }
        return Jval.newObject()
                .put("weapons", weapons)
                .put("abilities", abilities)
                .put("flying", type.flying)
                .put("playerControllable", type.playerControllable)
                .put("health", type.health)
                .put("armor", type.armor)
                .put("speed", type.speed)
                .put("buildSpeed", type.buildSpeed)
                .put("mineSpeed", type.mineSpeed)
                .put("mineTier", type.mineTier)
                .put("mineRange", tileOf(type.mineRange))
                .put("itemCapacity", type.itemCapacity)
                .put("payloadCapacity", type.payloadCapacity)
                .put("canBoost", type.canBoost);
    }

    Jval researchJson(UnlockableContent content) {
        return stacksJson(researchCost(content));
    }

    UnlockableContent findResearchable(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        Block block = Vars.content.block(name);
        if (block != null) return block;
        UnitType unit = Vars.content.unit(name);
        return unit;
    }

    private Jval techObjectiveJson(TechTree.TechNode node) {
        Jval objectives = Jval.newArray();
        if (node != null && node.objectives != null) {
            for (var objective : node.objectives) {
                if (objective == null) continue;
                boolean complete = false;
                try {
                    complete = objective.complete();
                } catch (Throwable ignored) {
                }
                String objectiveText = objective.display();
                if (objectiveText == null || objectiveText.startsWith("???")) {
                    objectiveText = objective.getClass().getSimpleName();
                }
                objectives.add(Jval.newObject()
                        .put("text", objectiveText)
                        .put("completed", complete));
            }
        }
        return objectives;
    }

    private String techBlockedReason(TechTree.TechNode node, Team team) {
        if (node == null || node.content == null) return "missing";
        if (node.content.unlockedNowHost()) return null;
        if (node.parent != null && node.parent.content != null
                && !node.parent.content.unlockedNowHost()) {
            return "parent_locked:" + node.parent.content.name;
        }
        if (node.requirements != null && node.requirements.length > 0
                && team != null && !team.items().has(node.requirements)) {
            return "insufficient_resources";
        }
        if (node.objectives != null && node.objectives.size > 0) {
            for (var objective : node.objectives) {
                try {
                    if (objective != null && !objective.complete()) return "objectives_incomplete";
                } catch (Throwable ignored) {
                    return "objectives_unknown";
                }
            }
        }
        if (node.requiresUnlock && !Vars.state.isCampaign()) return "requires_unlock";
        return null;
    }

    Jval techNodeJson(TechTree.TechNode node, Team team) {
        Jval children = Jval.newArray();
        if (node != null && node.children != null) {
            for (TechTree.TechNode child : node.children) {
                if (child != null && child.content != null) children.add(child.content.name);
            }
        }
        boolean researched = node != null && node.content != null
                && Vars.state.rules.researched != null
                && Vars.state.rules.researched.contains(node.content);
        int depth = node == null ? 0 : node.depth;
        String planet = node == null || node.planet == null ? "" : node.planet.name;
        if (planet.isEmpty() && node != null && node.parent == null && node.name != null) planet = node.name;
        String sector = node != null && node.content instanceof SectorPreset preset ? preset.name : "";
        if (planet.isEmpty() && node != null && node.content instanceof SectorPreset preset && preset.planet != null) planet = preset.planet.name;
        Jval result = Jval.newObject()
                .put("content", node == null || node.content == null ? "" : node.content.name)
                .put("name", node == null ? "" : node.localizedName())
                .put("depth", depth)
                .put("planet", planet)
                .put("sector", sector)
                .put("parent", node == null || node.parent == null || node.parent.content == null
                        ? "" : node.parent.content.name)
                .put("children", children)
                .put("requirements", node == null ? Jval.newArray() : stacksJson(node.requirements))
                .put("objectives", techObjectiveJson(node))
                .put("requiresUnlock", node != null && node.requiresUnlock)
                .put("researched", researched)
                .put("unlocked", node != null && node.content != null && node.content.unlockedNowHost());
        String blockedReason = techBlockedReason(node, team);
        if (blockedReason != null) result.put("blockedReason", blockedReason);
        return result;
    }

    void collectTechList(TechTree.TechNode node, java.util.List<TechTree.TechNode> nodes, java.util.Set<TechTree.TechNode> seen, int limit) {
        if (node == null || nodes.size() >= limit || !seen.add(node)) return;
        nodes.add(node);
        if (node.children != null) {
            for (TechTree.TechNode child : node.children) collectTechList(child, nodes, seen, limit);
        }
    }

    ItemStack[] researchCost(UnlockableContent content) {
        TechTree.TechNode node = content.techNode;
        if (node != null && node.requirements != null && node.requirements.length > 0) {
            return node.requirements;
        }
        return content.researchRequirements();
    }

    Jval payloadStacksJson(arc.struct.Seq<PayloadStack> stacks) {
        Jval result = Jval.newArray();
        if (stacks != null) {
            for (PayloadStack stack : stacks) {
                if (stack == null) continue;
                result.add(Jval.newObject()
                        .put("content", stack.item == null ? "" : stack.item.name)
                        .put("amount", stack.amount));
            }
        }
        return result;
    }

    Jval liquidStacksJson(LiquidStack[] stacks) {
        Jval result = Jval.newArray();
        if (stacks != null) {
            for (LiquidStack stack : stacks) {
                if (stack == null) continue;
                result.add(Jval.newObject()
                        .put("liquid", stack.liquid == null ? "" : stack.liquid.name)
                        .put("amount", stack.amount));
            }
        }
        return result;
    }

    private Jval separatorOutputsJson(ItemStack[] stacks) {
        Jval result = Jval.newArray();
        if (stacks == null) return result;
        int total = 0;
        for (ItemStack stack : stacks) if (stack != null) total += stack.amount;
        for (ItemStack stack : stacks) {
            if (stack == null) continue;
            result.add(Jval.newObject()
                    .put("item", stack.item.name)
                    .put("amount", stack.amount)
                    .put("weight", stack.amount)
                    .put("chance", total <= 0 ? 0f : (float) stack.amount / total));
        }
        return result;
    }

    Jval stacksJson(ItemStack[] stacks) {
        Jval result = Jval.newArray();
        if (stacks != null) {
            for (ItemStack stack : stacks) {
                result.add(Jval.newObject().put("item", stack.item.name).put("amount", stack.amount));
            }
        }
        return result;
    }

    private Team viewerTeam() {
        if (assistant != null) return assistant.team;
        return Vars.state.rules == null ? null : Vars.state.rules.defaultTeam;
    }

    boolean fogActive() {
        return Vars.state.rules != null && Vars.state.rules.fog;
    }

    boolean tileDiscovered(int x, int y) {
        if (!fogActive()) return true;
        Team team = viewerTeam();
        if (team == null || Vars.fogControl == null) return false;
        return Vars.fogControl.isDiscovered(team, x, y);
    }

    boolean tileVisible(int x, int y) {
        if (!fogActive()) return true;
        Team team = viewerTeam();
        if (team == null || Vars.fogControl == null) return false;
        return Vars.fogControl.isVisibleTile(team, x, y);
    }

    boolean unitVisible(Unit unit) {
        if (!fogActive() || unit == null) return true;
        Team team = viewerTeam();
        if (team == null) return false;
        return unit.team == team || !unit.inFogTo(team);
    }

    boolean buildingVisible(Building building) {
        if (!fogActive() || building == null) return true;
        Team team = viewerTeam();
        if (team == null) return false;
        return building.team == team || !building.inFogTo(team);
    }

    void controlBuildingAttack(Command command, Jval request) {
        if (!(controlledBuilding instanceof Turret.TurretBuild turret)) {
            replyError(command, "not_controllable", "Controlled building is not a TurretBuild");
            return;
        }
        Jval target = request.get("target");
        if (target == null) {
            replyError(command, "bad_request", "Missing target");
            return;
        }
        Unit targetUnit = target.get("unitId") == null ? null : findUnit(target);
        Building targetBuilding = targetUnit == null && target.get("buildingId") != null ? findBuilding(target) : null;
        if (targetUnit == null && targetBuilding == null && target.get("x") != null && target.get("y") != null) {
            float txTile = target.get("x").asFloat();
            float tyTile = target.get("y").asFloat();
            float tx = worldOf(txTile);
            float ty = worldOf(tyTile);
            if (!Vars.world.tiles.in(World.toTile(tx), World.toTile(ty))) {
                replyError(command, "out_of_bounds", "Target is outside the map");
                return;
            }
            turret.target = null;
            turret.targetPos.set(tx, ty);
            turret.logicControlTime = 120f;
            turret.logicShooting = true;
            turret.isShooting = true;
            Op result = newOp("attack");
            result.status = "done";
            result.data = Jval.newObject()
                    .put("kind", "position")
                    .put("buildingId", controlledBuilding.id)
                    .put("x", tileOf(tx))
                    .put("y", tileOf(ty));
            reply(command, result.toJson());
            return;
        }
        if (targetUnit != null) {
            if (targetUnit.team == controlledBuilding.team) {
                replyError(command, "wrong_team", "Refusing to attack a unit on the controlled building's team");
                return;
            }
            turret.target = targetUnit;
            turret.targetPos.set(targetUnit.x, targetUnit.y);
            turret.logicControlTime = 120f;
            turret.logicShooting = true;
            turret.isShooting = true;
            Op result = newOp("attack");
            result.status = "done";
            result.data = Jval.newObject()
                    .put("kind", "unit")
                    .put("buildingId", controlledBuilding.id)
                    .put("unitId", targetUnit.id)
                    .put("x", tileOf(targetUnit.x))
                    .put("y", tileOf(targetUnit.y));
            reply(command, result.toJson());
            return;
        }
        if (targetBuilding != null) {
            if (targetBuilding.team == controlledBuilding.team) {
                replyError(command, "wrong_team", "Refusing to attack a building on the controlled building's team");
                return;
            }
            turret.target = targetBuilding;
            turret.targetPos.set(targetBuilding.x, targetBuilding.y);
            turret.logicControlTime = 120f;
            turret.logicShooting = true;
            turret.isShooting = true;
            Op result = newOp("attack");
            result.status = "done";
            result.data = Jval.newObject()
                    .put("kind", "building")
                    .put("buildingId", controlledBuilding.id)
                    .put("targetBuildingId", targetBuilding.id)
                    .put("x", tileOf(targetBuilding.x))
                    .put("y", tileOf(targetBuilding.y));
            reply(command, result.toJson());
            return;
        }
        replyError(command, "bad_request", "Target must contain unitId, buildingId, or x/y");
    }

    Unit findUnit(Jval target) {
        if (target == null) return null;
        Jval unitId = target.get("unitId");
        if (unitId == null) unitId = target.get("id");
        if (unitId == null) return null;
        int id = unitId.asInt();
        for (Unit unit : Groups.unit) {
            if (unit.id == id) return unitVisible(unit) ? unit : null;
        }
        return null;
    }

    boolean matches(String name, String query) {
        return query == null || query.isEmpty() || name.toLowerCase().contains(query);
    }

    UnitStance findStance(String name) {
        UnitStance stance = Vars.content.unitStance(name);
        if (stance != null) return stance;
        if ("stop".equals(name)) return UnitStance.stop;
        if ("holdFire".equals(name)) return UnitStance.holdFire;
        if ("pursueTarget".equals(name)) return UnitStance.pursueTarget;
        if ("patrol".equals(name)) return UnitStance.patrol;
        if ("ram".equals(name)) return UnitStance.ram;
        if ("boost".equals(name)) return UnitStance.boost;
        if ("holdPosition".equals(name)) return UnitStance.holdPosition;
        if ("mineAuto".equals(name)) return UnitStance.mineAuto;
        return null;
    }

    Building findBuilding(Jval target) {
        if (target == null) return null;
        Jval buildingId = target.get("buildingId");
        if (buildingId != null) {
            int id = buildingId.asInt();
            for (Building building : Groups.build) {
                if (building.id == id) return buildingVisible(building) ? building : null;
            }
            for (int ty = 0; ty < Vars.world.height(); ty++) {
                for (int tx = 0; tx < Vars.world.width(); tx++) {
                    Tile tile = Vars.world.tile(tx, ty);
                    if (tile != null && tile.build != null && tile.build.id == id) {
                        return buildingVisible(tile.build) ? tile.build : null;
                    }
                }
            }
        }
        Jval x = target.get("x");
        Jval y = target.get("y");
        if (x != null && y != null) {
            int tx = (int) Math.floor(x.asFloat());
            int ty = (int) Math.floor(y.asFloat());
            if (!Vars.world.tiles.in(tx, ty)) return null;
            // Accept the origin, the center, or any covered tile of a multi-tile
            // building. The public entity x/y is the center while placements use
            // the origin, so callers should not need to guess which one to pass.
            for (Building building : Groups.build) {
                if (building == null || !buildingVisible(building)) continue;
                int bx = building.tile.x, by = building.tile.y;
                int size = building.block.size;
                if (tx >= bx && tx < bx + size && ty >= by && ty < by + size) return building;
            }
            Tile tile = Vars.world.tile(tx, ty);
            return tile == null || !buildingVisible(tile.build) ? null : tile.build;
        }
        return null;
    }

    Object configValue(Jval value, Building building) {
        if (value == null || value.isNull()) return null;
        if (value.isString()) {
            String name = value.asString();
            // sorter (and any building currently holding an Item) expects an
            // Item object. Accept the read-back item name as a convenience.
            if (building != null && ("sorter".equals(building.block.name) || building.config() instanceof Item)) {
                Item item = Vars.content.item(name);
                if (item == null) throw new ConfigValueException("not_found", "Unknown item: " + name);
                return item;
            }
            return name;
        }
        if (value.isBoolean()) return value.asBool();
        if (value.isNumber()) return value.asInt();
        if (value.isObject()) {
            Jval inner = value.get("value");
            if (inner != null && (inner.isObject() || inner.isString())) {
                return configValue(inner, building);
            }
            Jval item = value.get("item");
            if (item != null) {
                Item parsed = Vars.content.item(item.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown item: " + item.asString());
                return parsed;
            }
            Jval liquid = value.get("liquid");
            if (liquid != null) {
                Liquid parsed = Vars.content.liquid(liquid.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown liquid: " + liquid.asString());
                return parsed;
            }
            Jval block = value.get("block");
            if (block != null) {
                Block parsed = Vars.content.block(block.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown block: " + block.asString());
                return parsed;
            }
            Jval unit = value.get("unit");
            if (unit != null) {
                UnitType parsed = Vars.content.unit(unit.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown unit: " + unit.asString());
                return parsed;
            }
            Jval x = value.get("x");
            Jval y = value.get("y");
            if (x != null && y != null) return new Point2(x.asInt(), y.asInt());
        }
        throw new ConfigValueException("bad_request", "Unrecognized config value");
    }

    static class ConfigValueException extends RuntimeException {
        final String code;

        ConfigValueException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    boolean configEquals(Object requested, Object applied) {
        if (requested == null || applied == null) return requested == applied;
        if (requested instanceof Item || applied instanceof Item) {
            return String.valueOf(requested).equals(String.valueOf(applied));
        }
        return requested.equals(applied);
    }

    Jval buildQueueJson() {
        Jval result = Jval.newObject()
                .put("paused", assistant != null && !assistant.updateBuilding())
                .put("build", Jval.newArray())
                .put("deconstruct", Jval.newArray())
                .put("constructionSites", Jval.newArray());
        if (assistant == null) return result;
        for (BuildPlan plan : assistant.plans()) {
            Tile tile = Vars.world.tiles.in(plan.x, plan.y) ? Vars.world.tile(plan.x, plan.y) : null;
            ConstructBlock.ConstructBuild construction = tile != null
                    && tile.build instanceof ConstructBlock.ConstructBuild cb ? cb : null;
            String mode = plan.breaking ? "deconstruct" : "build";
            String state = plan.stuck ? "blocked"
                    : construction != null && (plan.breaking == construction.activeDeconstruct) ? "running"
                    : "queued";
            Jval entry = Jval.newObject()
                    .put("x", plan.x)
                    .put("y", plan.y)
                    .put("mode", mode)
                    .put("block", plan.block == null
                            ? (tile == null ? "" : tile.block().name)
                            : plan.block.name)
                    .put("state", state)
                    .put("progress", construction != null ? construction.progress : plan.progress)
                    .put("constructionSite", construction != null);
            if (construction != null) {
                entry.put("targetBlock", construction.current == null ? "air" : construction.current.name)
                        .put("constructing", !construction.activeDeconstruct)
                        .put("deconstructing", construction.activeDeconstruct);
            }
            if (plan.stuck) {
                entry.put("blockedReason", plan.breaking ? "deconstruct_stuck" : "insufficient_resources");
                if (!plan.breaking && plan.block != null) {
                    Jval missing = Jval.newArray();
                    for (ItemStack stack : plan.block.requirements) {
                        int need = (int) Math.ceil(stack.amount * Vars.state.rules.buildCostMultiplier);
                        int have = assistant.team.items().get(stack.item);
                        if (have < need) missing.add(Jval.newObject().put("item", stack.item.name)
                                .put("have", have).put("need", need));
                    }
                    if (missing.asArray().size > 0) entry.put("missing", missing);
                }
            }
            result.get(mode).add(entry);
            if (construction != null) result.get("constructionSites").add(entry);
        }
        return result;
    }

    void refreshPlanOp(Op plan) {
        if (!"build_plan".equals(plan.kind) || plan.planResults == null) return;
        boolean allTerminal = true;
        boolean anyFailed = false;
        for (Jval row : plan.planResults.asArray()) {
            Jval data = row.get("data");
            String childId = data == null ? "" : data.getString("opId", "");
            Op child = childId.isEmpty() ? null : ops.get(childId);
            if (child == null) {
                allTerminal = false;
                row.put("status", "unknown");
                continue;
            }
            row.put("status", child.status).put("result", child.toJson());
            boolean terminal = !"queued".equals(child.status) && !"running".equals(child.status);
            if (!terminal) allTerminal = false;
            if ("failed".equals(child.status) || "cancelled".equals(child.status)) anyFailed = true;
        }
        if (allTerminal) {
            plan.status = anyFailed ? "failed" : "done";
        } else {
            plan.status = "running";
        }
    }

    Op newOp(String kind) {
        synchronized (ops) {
            pruneOps();
            if (ops.size() >= MAX_OPS) throw new OpCapacityException();
            Op op = new Op();
            op.id = "op-" + (++opSeq);
            op.kind = kind;
            op.status = "queued";
            op.createdTick = Vars.state.tick;
            op.startUnitId = assistant == null ? -1 : assistant.id;
            ops.put(op.id, op);
            return op;
        }
    }

    private void pruneOps() {
        while (ops.size() >= MAX_OPS) {
            Op terminal = null;
            for (Op candidate : ops.values()) {
                boolean finished = !"queued".equals(candidate.status) && !"running".equals(candidate.status);
                if (finished && (terminal == null || candidate.createdTick < terminal.createdTick)) {
                    terminal = candidate;
                }
            }
            // Never evict a live op: clients would get op_not_found for a valid
            // running operation. If every slot is live, newOp rejects with 503.
            if (terminal == null) return;
            ops.remove(terminal.id);
        }
    }

    private String rulesMission() {
        String mission = Vars.state.rules.mission;
        return mission == null ? "" : mission;
    }

    private boolean tutorialStage() {
        return !Vars.state.rules.waveTimer
                && (!rulesMission().trim().isEmpty() || objectivesJson().asArray().size > 0);
    }

    private Jval objectivesJson() {
        Jval objectives = Jval.newArray();
        if (Vars.state.rules.objectives == null) return objectives;
        Seq<mindustry.game.MapObjectives.MapObjective> all = new Seq<>();
        for (mindustry.game.MapObjectives.MapObjective objective : Vars.state.rules.objectives) {
            if (objective != null) all.add(objective);
        }
        for (int i = 0; i < all.size && i < 64; i++) {
            mindustry.game.MapObjectives.MapObjective objective = all.get(i);
            String text = "";
            String details = "";
            try {
                text = objective.text();
                details = objective.details();
            } catch (Throwable ignored) {
            }
            if (text == null || text.startsWith("???")) {
                text = objective.typeName();
            }
            Jval parents = Jval.newArray();
            if (objective.parents != null) {
                for (mindustry.game.MapObjectives.MapObjective parent : objective.parents) {
                    for (int p = 0; p < all.size; p++) {
                        if (all.get(p) == parent) {
                            parents.add(p);
                            break;
                        }
                    }
                }
            }
            Jval entry = Jval.newObject()
                    .put("index", i)
                    .put("type", objective.typeName())
                    .put("text", text == null ? "" : text)
                    .put("details", details == null ? "" : details)
                    .put("completed", objective.isCompleted())
                    .put("hidden", objective.hidden)
                    .put("parents", parents)
                    .put("flagsAdded", stringArray(objective.flagsAdded))
                    .put("flagsRemoved", stringArray(objective.flagsRemoved));
            Jval progress = objectiveProgress(objective);
            if (progress != null) entry.put("progress", progress);
            objectives.add(entry);
        }
        return objectives;
    }

    private Jval stringArray(String[] values) {
        Jval result = Jval.newArray();
        if (values != null) for (String value : values) result.add(value);
        return result;
    }

    private Jval objectiveProgress(mindustry.game.MapObjectives.MapObjective objective) {
        Team team = assistant != null ? assistant.team : Vars.state.rules.defaultTeam;
        if (objective instanceof mindustry.game.MapObjectives.BuildCountObjective build) {
            return Jval.newObject()
                    .put("current", countTeamBlocks(team, build.block))
                    .put("target", build.count)
                    .put("unit", "blocks");
        }
        if (objective instanceof mindustry.game.MapObjectives.CoreItemObjective core) {
            return Jval.newObject()
                    .put("current", core.item == null ? 0 : team.items().get(core.item))
                    .put("target", core.amount)
                    .put("item", core.item == null ? "" : core.item.name);
        }
        if (objective instanceof mindustry.game.MapObjectives.ItemObjective item) {
            return Jval.newObject()
                    .put("current", item.item == null ? 0 : team.items().get(item.item))
                    .put("target", item.amount)
                    .put("item", item.item == null ? "" : item.item.name);
        }
        if (objective instanceof mindustry.game.MapObjectives.UnitCountObjective unit) {
            return Jval.newObject()
                    .put("current", countTeamUnits(team, unit.unit))
                    .put("target", unit.count)
                    .put("unit", unit.unit == null ? "" : unit.unit.name);
        }
        if (objective instanceof mindustry.game.MapObjectives.TimerObjective timer) {
            String display = timer.text();
            return Jval.newObject()
                    .put("current", -1)
                    .put("target", timer.duration)
                    .put("unit", "seconds")
                    .put("display", display == null ? "" : display)
                    .put("progressAvailable", false)
                    .put("note", "TimerObjective elapsed time is protected by the game; use display countdown");
        }
        if (objective instanceof mindustry.game.MapObjectives.FlagObjective flag) {
            boolean set = flag.flag != null && Vars.state.rules.objectiveFlags.contains(flag.flag);
            return Jval.newObject()
                    .put("current", set ? 1 : 0)
                    .put("target", 1)
                    .put("flag", flag.flag == null ? "" : flag.flag);
        }
        if (objective instanceof mindustry.game.MapObjectives.DestroyBlocksObjective blocks) {
            return Jval.newObject()
                    .put("current", blocks.progress())
                    .put("target", blocks.positions == null ? 0 : blocks.positions.length)
                    .put("unit", "blocks");
        }
        return null;
    }

    private int countTeamBlocks(Team team, Block block) {
        if (block == null) return 0;
        int count = 0;
        for (Building building : Groups.build) {
            if (building.team == team && building.block == block) count++;
        }
        return count;
    }

    private int countTeamUnits(Team team, UnitType type) {
        if (type == null) return 0;
        int count = 0;
        for (Unit unit : team.data().units) {
            if (unit.type == type && !unit.dead) count++;
        }
        return count;
    }

    private Jval researchedJson() {
        Jval result = Jval.newArray();
        if (Vars.state.rules.researched != null) {
            for (UnlockableContent content : Vars.state.rules.researched) result.add(content.name);
        }
        return result;
    }

    private Jval objectiveFlagsJson() {
        Jval flags = Jval.newArray();
        if (Vars.state.rules.objectiveFlags != null) {
            for (String flag : Vars.state.rules.objectiveFlags) flags.add(flag);
        }
        return flags;
    }

    boolean sectorCaptured() {
        try {
            return Vars.state.isCampaign()
                    && Vars.state.rules.sector != null
                    && Vars.state.rules.sector.info != null
                    && Vars.state.rules.sector.info.wasCaptured;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Jval powerSummary() {
        Jval result = Jval.newArray();
        Team team = assistant != null ? assistant.team : Vars.state.rules.defaultTeam;
        ArrayList<PowerGraph> graphs = new ArrayList<>();
        for (Building building : Groups.build) {
            if (building == null || building.team != team || building.power == null || building.power.graph == null) continue;
            PowerGraph graph = building.power.graph;
            if (graphs.contains(graph)) continue;
            graphs.add(graph);
            float stored = safeFloat(graph::getBatteryStored);
            float freeCapacity = safeFloat(graph::getBatteryCapacity);
            Jval entry = Jval.newObject()
                    .put("team", team.id)
                    .put("id", graph.getID())
                    .put("produced", safeFloat(graph::getPowerProduced))
                    .put("needed", safeFloat(graph::getPowerNeeded))
                    .put("balance", safeFloat(graph::getPowerBalance))
                    .put("stored", stored)
                    .put("freeCapacity", freeCapacity)
                    .put("capacity", stored + freeCapacity);
            try {
                entry.put("satisfaction", graph.getSatisfaction());
            } catch (Throwable ignored) {
                entry.put("satisfaction", -1f);
            }
            Jval graphBuildings = Jval.newArray();
            for (Building member : graph.all) {
                if (member == null || member.team != team) continue;
                graphBuildings.add(Jval.newObject()
                        .put("id", member.id)
                        .put("block", member.block.name)
                        .put("x", tileOf(member.x))
                        .put("y", tileOf(member.y)));
                if (graphBuildings.asArray().size >= 64) break;
            }
            entry.put("buildings", graphBuildings).put("buildingCount", graphBuildings.asArray().size);
            result.add(entry);
            if (result.asArray().size >= 32) break;
        }
        return result;
    }

    private float safeFloat(java.util.function.Supplier<Float> supplier) {
        try { return supplier.get(); } catch (Throwable ignored) { return 0f; }
    }

    /** Public API coordinates use tile units; fractional values are allowed. */
    static float tileOf(float world) {
        return world / Vars.tilesize;
    }

    static float worldOf(float tile) {
        return tile * Vars.tilesize;
    }

    private Jval rulesJson() {
        Rules rules = Vars.state.rules;
        Jval json = Jval.newObject()
                .put("modeName", rules.modeName == null ? "" : rules.modeName)
                .put("fog", rules.fog)
                .put("staticFog", rules.staticFog)
                .put("mission", rulesMission())
                .put("waveTimer", rules.waveTimer)
                .put("waveSending", rules.waveSending)
                .put("waves", rules.waves)
                .put("winWave", rules.winWave)
                .put("buildSpeedMultiplier", rules.buildSpeedMultiplier)
                .put("deconstructRefundMultiplier", rules.deconstructRefundMultiplier)
                .put("buildCostMultiplier", rules.buildCostMultiplier)
                .put("infiniteResources", rules.infiniteResources)
                .put("teamInfiniteResources", assistant != null && assistant.team.rules().infiniteResources)
                .put("buildCostCharged", !rules.infiniteResources && !(assistant != null && assistant.team.rules().infiniteResources))
                .put("instantBuild", rules.instantBuild)
                .put("blockHealthMultiplier", rules.blockHealthMultiplier)
                .put("unitBuildSpeedMultiplier", rules.unitBuildSpeedMultiplier)
                .put("dropZoneRadius", tileOf(rules.dropZoneRadius))
                .put("enemyCoreBuildRadius", tileOf(rules.enemyCoreBuildRadius))
                .put("polygonCoreProtection", rules.polygonCoreProtection)
                .put("objectives", objectivesJson())
                .put("objectiveFlags", objectiveFlagsJson())
                .put("researched", researchedJson());
        if (rules.sector != null) {
            json.put("sector", Jval.newObject()
                    .put("id", rules.sector.id)
                    .put("name", rules.sector.name())
                    .put("preset", rules.sector.preset == null ? "" : rules.sector.preset.name)
                    .put("captureWave", rules.sector.preset == null ? -1 : rules.sector.preset.captureWave)
                    .put("wasCaptured", rules.sector.info != null && rules.sector.info.wasCaptured));
        }
        return json;
    }

    Jval context(int radius, int since, boolean includeEnemies, int maxUnits, int maxBytes) {
        Team team = assistant != null ? assistant.team : Vars.state.rules.defaultTeam;
        Jval data = Jval.newObject()
                .put("version", VERSION)
                .put("tick", Vars.state.tick)
                .put("timeMs", Time.millis())
                .put("time", Vars.state.tick / 60.0 * 1000.0)
                .put("second", Vars.state.tick / 60f)
                .put("minute", Vars.state.tick / 3600f)
                .put("server", Vars.net.server() || !Vars.net.active())
                .put("client", Vars.net.client())
                .put("map", Vars.state.map == null ? "" : Vars.state.map.name())
                .put("worldWidth", Vars.world.width())
                .put("worldHeight", Vars.world.height())
                .put("wave", Vars.state.wave)
                .put("wavetime", Vars.state.wavetime)
                .put("waveSeconds", Vars.state.wavetime / 60f)
                .put("waveTimer", Vars.state.rules.waveTimer)
                .put("enemies", Vars.state.enemies)
                .put("contentCounts", Jval.newObject()
                        .put("blocks", Vars.content.blocks().size)
                        .put("units", Vars.content.units().size)
                        .put("items", Vars.content.items().size)
                        .put("liquids", Vars.content.liquids().size))
                .put("logic", Jval.newObject()
                        .put("time", Vars.state.tick / 60.0 * 1000.0)
                        .put("tick", Vars.state.tick)
                        .put("second", Vars.state.tick / 60f)
                        .put("minute", Vars.state.tick / 3600f)
                        .put("waveNumber", Vars.state.wave)
                        .put("waveTime", Vars.state.wavetime / 60f)
                        .put("mapw", Vars.world.width())
                        .put("maph", Vars.world.height())
                        .put("server", Vars.net.server() || !Vars.net.active())
                        .put("client", Vars.net.client()))
                .put("team", team.id)
                .put("teamName", team.name)
                .put("paused", Vars.state.isPaused())
                .put("gameOver", Vars.state.gameOver)
                .put("sessionEnded", Vars.state.gameOver)
                .put("won", Vars.state.won)
                .put("captured", sectorCaptured())
                .put("campaign", Vars.state.isCampaign())
                .put("sector", Vars.state.hasSector() ? Vars.state.getSector().name() : "")
                .put("winWave", Vars.state.rules.winWave)
                .put("mission", rulesMission())
                .put("objectives", objectivesJson())
                .put("tutorial", tutorialStage())
                .put("rules", rulesJson())
                .put("power", powerSummary())
                .put("eventsSince", eventSeq);

        Jval eventByType = Jval.newObject();
        int eventsPending = 0;
        synchronized (eventLog) {
            for (Jval event : eventLog) {
                int id = event.getInt("id", 0);
                if (id <= since) continue;
                eventsPending++;
                String type = event.get("type") == null ? "unknown" : event.get("type").asString();
                Jval count = eventByType.get(type);
                eventByType.put(type, (count == null ? 0 : count.asInt()) + 1);
            }
        }
        data.put("eventsPending", eventsPending);
        data.put("eventSummary", Jval.newObject()
                .put("total", eventsPending)
                .put("byType", eventByType));

        Jval assistantJson = Jval.newObject();
        if (assistant != null) {
            assistantJson.put("id", assistant.id)
                    .put("type", assistant.type.name)
                    .put("team", assistant.team.id)
                    .put("x", tileOf(assistant.x))
                    .put("y", tileOf(assistant.y))
                    .put("health", assistant.health)
                    .put("maxHealth", assistant.maxHealth)
                    .put("dead", assistant.dead)
                    .put("isAI", assistant.isAI())
                    .put("isPlayer", assistant.isPlayer())
                    .put("spawnedByCore", assistant.spawnedByCore())
                    .put("isHome", !possessing && assistant == homeBody)
                    .put("possessing", possessing)
                    .put("homeBodyId", homeBody == null ? -1 : homeBody.id)
                    .put("item", assistant.item() == null ? "" : assistant.item().name)
                    .put("itemAmount", assistant.stack == null ? 0 : assistant.stack.amount)
                    .put("boosting", controller != null && controller.boosting)
                    .put("payloads", payloadJson(assistant))
                    .put("payloadUsed", assistant instanceof Payloadc payloadc ? payloadc.payloadUsed() : 0f);
        }
        data.put("assistant", assistantJson);
        data.put("control", controlJson());

        Jval assistantBodies = Jval.newArray();
        for (Unit candidate : Groups.unit) {
            if (!(candidate.controller() instanceof ProbeController)) continue;
            assistantBodies.add(Jval.newObject()
                    .put("id", candidate.id)
                    .put("type", candidate.type.name)
                    .put("team", candidate.team.id)
                    .put("x", tileOf(candidate.x))
                    .put("y", tileOf(candidate.y))
                    .put("health", candidate.health)
                    .put("dead", candidate.dead)
                    .put("isHome", !possessing && candidate == homeBody)
                    .put("controller", candidate.controller().getClass().getSimpleName()));
        }
        data.put("assistantBodies", assistantBodies);

        Jval resources = Jval.newObject();
        Jval resourceCapacity = Jval.newObject();
        Jval resourcesFull = Jval.newArray();
        ItemModule items = team.items();
        int teamCapacity = 0;
        for (CoreBuild core : team.cores()) teamCapacity += core.block.itemCapacity;
        for (Item item : Vars.content.items()) {
            int amount = items.get(item);
            if (amount > 0) resources.put(item.name, amount);
            if (teamCapacity > 0) {
                resourceCapacity.put(item.name, teamCapacity);
                if (amount >= teamCapacity) resourcesFull.add(item.name);
            }
        }
        data.put("resources", resources);
        data.put("resourceCapacity", resourceCapacity);
        data.put("resourcesFull", resourcesFull);

        Jval cores = Jval.newArray();
        for (CoreBuild core : team.cores()) {
            Jval coreData = Jval.newObject()
                    .put("id", core.id)
                    .put("block", core.block.name)
                    .put("x", tileOf(core.x))
                    .put("y", tileOf(core.y))
                    .put("health", core.health)
                    .put("maxHealth", core.block.health)
                    .put("itemCapacity", core.block.itemCapacity)
                    .put("unitType", ((CoreBlock) core.block).unitType.name);
            Jval coreItems = Jval.newObject();
            if (core.items != null) {
                for (Item item : Vars.content.items()) {
                    int amount = core.items.get(item);
                    if (amount > 0) coreItems.put(item.name, amount);
                }
            }
            coreData.put("items", coreItems);
            cores.add(coreData);
        }
        data.put("cores", cores);

        Jval units = Jval.newArray();
        boolean unitsTruncated = false;
        Seq<Unit> teamUnits = team.data().units;
        for (int i = 0; i < teamUnits.size; i++) {
            Unit unit = teamUnits.get(i);
            if (radius > 0 && assistant != null
                    && Math.hypot(unit.x - assistant.x, unit.y - assistant.y) > radius * 8f) continue;
            if (units.asArray().size >= maxUnits) {
                unitsTruncated = true;
                break;
            }
            units.add(Jval.newObject()
                    .put("id", unit.id)
                    .put("type", unit.type.name)
                    .put("team", unit.team.id)
                    .put("x", tileOf(unit.x))
                    .put("y", tileOf(unit.y))
                    .put("health", unit.health)
                    .put("maxHealth", unit.maxHealth)
                    .put("dead", unit.dead)
                    .put("item", unit.item() == null ? "" : unit.item().name)
                    .put("itemAmount", unit.stack == null ? 0 : unit.stack.amount)
                    .put("isAI", unit.isAI()));
        }
        data.put("units", units);
        data.put("unitsTruncated", unitsTruncated);
        data.put("unitCount", team.data().unitCount);
        Jval threats = Jval.newArray();
        boolean threatsTruncated = false;
        Jval nearestThreat = null;
        double nearestThreatDistance = Double.MAX_VALUE;
        int threatCount = 0;
        if (includeEnemies && assistant != null) {
            for (Unit unit : Groups.unit) {
                if (unit.team == team || unit.dead) continue;
                if (!unitVisible(unit)) continue;
                double distance = Math.hypot(unit.x - assistant.x, unit.y - assistant.y);
                if (radius > 0 && distance > radius * 8f) continue;
                Jval entry = Jval.newObject()
                        .put("id", unit.id)
                        .put("type", unit.type.name)
                        .put("team", unit.team.id)
                        .put("x", tileOf(unit.x))
                        .put("y", tileOf(unit.y))
                        .put("health", unit.health)
                        .put("maxHealth", unit.maxHealth)
                        .put("dead", unit.dead);
                threats.add(entry);
                if (distance < nearestThreatDistance) {
                    nearestThreatDistance = distance;
                    nearestThreat = entry;
                }
                if (++threatCount >= 16) {
                    threatsTruncated = true;
                    break;
                }
            }
        }
        data.put("threats", threats).put("threatsTruncated", threatsTruncated)
                .put("enemyCount", Vars.state.enemies);
        if (nearestThreat != null) {
            data.put("nearestThreat", nearestThreat).put("nearestThreatDistance", tileOf((float) nearestThreatDistance));
        }
        int bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
        if (maxBytes > 0) {
            while (bytes > maxBytes && units.asArray().size > 0) {
                units.asArray().remove(units.asArray().size - 1);
                data.put("units", units);
                data.put("unitsTruncated", true);
                bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
            }
            while (bytes > maxBytes && threats.asArray().size > 0) {
                threats.asArray().remove(threats.asArray().size - 1);
                data.put("threats", threats);
                threatsTruncated = true;
                bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
            }
            data.put("threatsTruncated", threatsTruncated);
            data.put("bytesTruncated", bytes > maxBytes);
        }
        data.put("bytes", bytes);

        if (!Vars.state.gameOver) {
            lastContextSnapshot = Jval.newObject()
                    .put("tick", data.get("tick"))
                    .put("wave", data.get("wave"))
                    .put("wavetime", data.get("wavetime"))
                    .put("resources", data.get("resources"))
                    .put("resourceCapacity", data.get("resourceCapacity"))
                    .put("cores", data.get("cores"))
                    .put("assistant", data.get("assistant"));
        } else {
            data.put("finalSnapshot", lastContextSnapshot != null);
            if (lastContextSnapshot != null) data.put("lastSnapshot", lastContextSnapshot);
        }

        return data;
    }

    private void drainWithError(String code, String message) {
        Command command;
        while ((command = queue.poll()) != null) {
            replyError(command, code, message);
        }
    }

    private Jval commandId(Command command) {
        // The client may send numeric ids or tool-call ids such as "f0".
        // Echo the original JSON value; never parse it as an int.
        Jval id = command == null || command.request == null ? null : command.request.get("id");
        return id == null ? Jval.valueOf(0) : id;
    }

    void reply(Command command, Jval data) {
        command.send(Jval.newObject()
                .put("id", commandId(command))
                .put("ok", true)
                .put("data", data));
    }

    void replyError(Command command, String code, String message) {
        replyError(command, code, message, null);
    }

    void replyError(Command command, String code, String message, String placeReason) {
        replyError(command, code, message, placeReason, null);
    }

    void replyError(Command command, String code, String message, String placeReason, Jval placeDetail) {
        Jval error = Jval.newObject().put("code", code).put("message", message);
        if (placeReason != null) error.put("placeReason", placeReason);
        if (placeDetail != null) error.put("placeDetail", placeDetail);
        command.send(Jval.newObject()
                .put("id", commandId(command))
                .put("ok", false)
                .put("error", error));
    }

    private void sampleFlow() {
        if (assistant == null || Vars.state == null || !Vars.state.isGame()) return;
        int count = Vars.content.items().size;
        if (count <= 0) return;
        if (flowLastAmounts == null || flowLastAmounts.length != count) {
            flowLastAmounts = new long[count];
            flowIn = new long[60][count];
            flowOut = new long[60][count];
            for (int i = 0; i < count; i++) flowLastAmounts[i] = assistant.team.items().get(Vars.content.item(i));
            flowLastTick = (long) Vars.state.tick;
            flowObservedBuckets = 0;
            return;
        }
        long now = (long) Vars.state.tick;
        if (now - flowLastTick >= 60) {
            // Start a fresh one-second bucket. A long pause/load jump does not
            // invent production; it simply clears the stale bucket.
            flowBucket = (flowBucket + 1) % 60;
            java.util.Arrays.fill(flowIn[flowBucket], 0L);
            java.util.Arrays.fill(flowOut[flowBucket], 0L);
            flowObservedBuckets = Math.min(60, flowObservedBuckets + 1);
            flowLastTick = now;
        }
        for (int i = 0; i < count; i++) {
            Item item = Vars.content.item(i);
            long amount = assistant.team.items().get(item);
            long delta = amount - flowLastAmounts[i];
            if (delta > 0) flowIn[flowBucket][i] += delta;
            else if (delta < 0) flowOut[flowBucket][i] -= delta;
            flowLastAmounts[i] = amount;
        }
    }

    private void sampleBuildingFlows() {
        if (assistant == null || Vars.state == null || !Vars.state.isGame()) return;
        long now = (long) Vars.state.tick;
        synchronized (buildingFlows) {
            Iterator<Map.Entry<Integer, BuildingFlow>> iterator = buildingFlows.entrySet().iterator();
            while (iterator.hasNext()) {
                BuildingFlow flow = iterator.next().getValue();
                Building building = flow.building;
                if (building == null || building.dead || building.tile == null || building.block == null) {
                    iterator.remove();
                    continue;
                }
                if (!flow.initialized) {
                    initializeBuildingFlow(flow, building, now);
                    continue;
                }
                long elapsed = now - flow.lastTick;
                if (elapsed >= 60) {
                    long steps = elapsed / 60;
                    if (steps >= BUILDING_FLOW_WINDOW) {
                        for (int i = 0; i < BUILDING_FLOW_WINDOW; i++) {
                            Arrays.fill(flow.itemIn[i], 0L);
                            Arrays.fill(flow.itemOut[i], 0L);
                        }
                        Arrays.fill(flow.inserted, 0L);
                        Arrays.fill(flow.delivered, 0L);
                        flow.bucket = 0;
                        flow.observedBuckets = 0;
                    } else {
                        for (int step = 0; step < (int) steps; step++) {
                            flow.bucket = (flow.bucket + 1) % BUILDING_FLOW_WINDOW;
                            Arrays.fill(flow.itemIn[flow.bucket], 0L);
                            Arrays.fill(flow.itemOut[flow.bucket], 0L);
                            flow.inserted[flow.bucket] = 0L;
                            flow.delivered[flow.bucket] = 0L;
                        }
                        flow.observedBuckets = Math.min(BUILDING_FLOW_WINDOW, flow.observedBuckets + (int) steps);
                    }
                    flow.lastTick = now;
                }
                sampleBuildingFlow(flow, building);
            }
        }
    }

    private void initializeBuildingFlow(BuildingFlow flow, Building building, long now) {
        int count = Vars.content.items().size;
        flow.lastItems = new long[count];
        flow.itemIn = new long[BUILDING_FLOW_WINDOW][count];
        flow.itemOut = new long[BUILDING_FLOW_WINDOW][count];
        ItemModule items = building.items;
        for (int i = 0; i < count; i++) {
            flow.lastItems[i] = items == null ? 0L : items.get(Vars.content.item(i));
        }
        if (building instanceof Conveyor.ConveyorBuild belt) {
            copyConveyorQueue(flow, belt);
            flow.initializedQueue = true;
        }
        flow.initialized = true;
        flow.lastTick = now;
        flow.observedBuckets = 0;
    }

    private void sampleBuildingFlow(BuildingFlow flow, Building building) {
        ItemModule items = building.items;
        if (items != null && flow.lastItems != null) {
            int count = Math.min(items.length(), flow.lastItems.length);
            for (int i = 0; i < count; i++) {
                Item item = Vars.content.item(i);
                long amount = items.get(item);
                long delta = amount - flow.lastItems[i];
                if (delta > 0) {
                    flow.itemIn[flow.bucket][i] += delta;
                } else if (delta < 0) {
                    flow.itemOut[flow.bucket][i] -= delta;
                }
                flow.lastItems[i] = amount;
            }
        }
        if (building instanceof Conveyor.ConveyorBuild belt) {
            int len = Math.max(0, Math.min(belt.len, 3));
            if (flow.initializedQueue) {
                if (len > flow.previousQueueLength) {
                    flow.inserted[flow.bucket] += len - flow.previousQueueLength;
                } else if (len < flow.previousQueueLength) {
                    flow.delivered[flow.bucket] += flow.previousQueueLength - len;
                } else if (len > 0) {
                    Item previousHead = flow.previousQueue[flow.previousQueueLength - 1];
                    Item currentHead = belt.ids[len - 1];
                    if (previousHead != currentHead) flow.delivered[flow.bucket]++;
                    Item previousTail = flow.previousQueue[0];
                    Item currentTail = belt.ids[0];
                    if (previousTail != currentTail) flow.inserted[flow.bucket]++;
                }
            }
            copyConveyorQueue(flow, belt);
        }
    }

    private void copyConveyorQueue(BuildingFlow flow, Conveyor.ConveyorBuild belt) {
        int len = Math.max(0, Math.min(belt.len, 3));
        for (int i = 0; i < 3; i++) {
            flow.previousQueue[i] = i < len ? belt.ids[i] : null;
        }
        flow.previousQueueLength = len;
    }

    BuildingFlow registerBuildingFlow(Building building) {
        synchronized (buildingFlows) {
            BuildingFlow flow = buildingFlows.get(building.id);
            if (flow == null || flow.building != building) {
                flow = new BuildingFlow(building.id, building);
                buildingFlows.put(building.id, flow);
                while (buildingFlows.size() > BUILDING_FLOW_MAX_TARGETS) {
                    Iterator<Map.Entry<Integer, BuildingFlow>> iterator = buildingFlows.entrySet().iterator();
                    if (!iterator.hasNext()) break;
                    Map.Entry<Integer, BuildingFlow> oldest = iterator.next();
                    if (oldest.getValue() == flow) {
                        // Do not evict the target just registered.
                        if (!iterator.hasNext()) break;
                        oldest = iterator.next();
                    }
                    iterator.remove();
                }
            }
            flow.lastQueryTick = (long) Vars.state.tick;
            return flow;
        }
    }

    private long sumBuildingBuckets(long[][] values, int item, int windowSeconds, int currentBucket) {
        long total = 0L;
        for (int bucket = 0; bucket < windowSeconds; bucket++) {
            total += values[(currentBucket - bucket + BUILDING_FLOW_WINDOW) % BUILDING_FLOW_WINDOW][item];
        }
        return total;
    }

    Jval buildingFlowJson(BuildingFlow flow, int windowSeconds) {
        Building building = flow.building;
        int count = Vars.content.items().size;
        int available = Math.min(windowSeconds, flow.observedBuckets);
        int denominator = Math.max(1, available);
        Jval result = Jval.newObject()
                .put("target", Jval.newObject()
                        .put("x", building.tile.x)
                        .put("y", building.tile.y)
                        .put("buildingId", building.id))
                .put("block", building.block.name)
                .put("windowSeconds", windowSeconds)
                .put("samples", available)
                .put("partial", available < windowSeconds)
                .put("observedSeconds", available)
                .put("trackingSinceTick", flow.trackingSinceTick)
                .put("source", flow.initializedQueue ? "building-item-delta+conveyor-queue" : "building-item-delta")
                .put("sampleIntervalTicks", 1)
                .put("reliable", flow.initialized);

        Jval items = Jval.newObject();
        Jval acceptedIn = Jval.newObject();
        Jval acceptedOut = Jval.newObject();
        Jval net = Jval.newObject();
        Jval saturated = Jval.newArray();
        if (flow.initialized) {
            int capacity = building.block.itemCapacity;
            boolean capacityFull = capacity > 0 && building.items != null && building.items.total() >= capacity;
            for (int i = 0; i < count; i++) {
                Item item = Vars.content.item(i);
                long in = sumBuildingBuckets(flow.itemIn, i, windowSeconds, flow.bucket);
                long out = sumBuildingBuckets(flow.itemOut, i, windowSeconds, flow.bucket);
                double inRate = in / (double) denominator;
                double outRate = out / (double) denominator;
                Jval entry = Jval.newObject()
                        .put("in", inRate)
                        .put("out", outRate)
                        .put("net", inRate - outRate);
                items.put(item.name, entry);
                acceptedIn.put(item.name, inRate);
                acceptedOut.put(item.name, outRate);
                net.put(item.name, inRate - outRate);
                if (capacityFull && building.items != null && building.items.get(item) > 0) {
                    saturated.add(item.name);
                }
            }
            result.put("capacityFull", capacityFull);
        }
        result.put("items", items)
                .put("acceptedInPerSecond", acceptedIn)
                .put("acceptedOutPerSecond", acceptedOut)
                .put("netPerSecond", net)
                .put("saturated", saturated);

        if (building instanceof Conveyor.ConveyorBuild belt) {
            long inserted = 0L, delivered = 0L;
            for (int bucket = 0; bucket < windowSeconds; bucket++) {
                int index = (flow.bucket - bucket + BUILDING_FLOW_WINDOW) % BUILDING_FLOW_WINDOW;
                inserted += flow.inserted[index];
                delivered += flow.delivered[index];
            }
            result.put("conveyor", Jval.newObject()
                    .put("beltSpeed", belt.block instanceof Conveyor conveyor ? conveyor.displayedSpeed : 0f)
                    .put("insertedPerSecond", inserted / (double) denominator)
                    .put("deliveredPerSecond", delivered / (double) denominator)
                    .put("queueLength", belt.len)
                    .put("blockedReason", conveyorBlockedReason(belt)));
        }
        if (building instanceof Drill.DrillBuild drill) {
            result.put("drill", Jval.newObject()
                    .put("producedPerSecond", drill.lastDrillSpeed * 60f)
                    .put("dominantItem", drill.dominantItem == null ? null : drill.dominantItem.name)
                    .put("dominantItems", drill.dominantItems));
        }
        if (building instanceof ItemBridge.ItemBridgeBuild bridge) {
            Jval bridgeJson = Jval.newObject()
                    .put("link", bridge.link)
                    .put("incoming", Jval.newArray())
                    .put("transportTime", building.block instanceof ItemBridge itemBridge ? itemBridge.transportTime : 0f)
                    .put("transportCounter", bridge.transportCounter)
                    .put("warmup", bridge.warmup)
                    .put("moved", bridge.moved)
                    .put("wasMoved", bridge.wasMoved);
            Jval incoming = Jval.newArray();
            for (int i = 0; i < bridge.incoming.size; i++) {
                incoming.add(bridge.incoming.items[i]);
            }
            bridgeJson.put("incoming", incoming);
            if (building.block instanceof BufferedItemBridge buffered) {
                bridgeJson.put("bufferCapacity", buffered.bufferCapacity)
                        .put("speed", buffered.speed)
                        .put("displayedSpeed", buffered.displayedSpeed);
            }
            result.put("bridge", bridgeJson);
        }
        return result;
    }

    private String conveyorBlockedReason(Conveyor.ConveyorBuild belt) {
        if (belt.len <= 0) return "empty";
        Item head = belt.ids[belt.len - 1];
        if (belt.next == null) return "no_output";
        if (belt.next.team != belt.team) return "output_team";
        if (head != null && !belt.next.acceptItem(belt, head)) return "head_of_line:" + head.name;
        return "moving";
    }

    Jval flowJson(String target, int windowSeconds) {
        int available = Math.min(windowSeconds, flowObservedBuckets);
        int denominator = Math.max(1, available);
        Jval result = Jval.newObject()
                .put("target", target)
                .put("windowSeconds", windowSeconds)
                .put("samples", available)
                .put("partial", available < windowSeconds)
                .put("observedSeconds", available)
                .put("source", "team-item-delta")
                .put("reliable", flowIn != null);
        Jval items = Jval.newObject();
        Jval saturated = Jval.newArray();
        if (flowIn == null || assistant == null) {
            result.put("items", items).put("saturated", saturated);
            return result;
        }
        int count = Vars.content.items().size;
        int capacity = 0;
        for (CoreBuild core : assistant.team.cores()) capacity += core.block.itemCapacity;
        long[] in = new long[count], out = new long[count];
        for (int bucket = 0; bucket < windowSeconds; bucket++) {
            int idx = (flowBucket - bucket + 60) % 60;
            for (int i = 0; i < count; i++) {
                in[i] += flowIn[idx][i];
                out[i] += flowOut[idx][i];
            }
        }
        ItemModule teamItems = assistant.team.items();
        for (int i = 0; i < count; i++) {
            Item item = Vars.content.item(i);
            long amount = teamItems.get(item);
            double inRate = in[i] / (double) denominator;
            double outRate = out[i] / (double) denominator;
            items.put(item.name, Jval.newObject()
                    .put("in", inRate)
                    .put("out", outRate)
                    .put("net", inRate - outRate));
            if (capacity > 0 && amount >= capacity) saturated.add(item.name);
        }
        return result.put("items", items).put("saturated", saturated);
    }

    private boolean mapSnapshotNeeded(long tick) {
        return mapRevision == 0 || tick - lastMapCaptureTick >= 600;
    }

    void captureMapSnapshot(long tick) {
        int width = Vars.world.width();
        int height = Vars.world.height();
        if (width <= 0 || height <= 0) return;
        int cells = width * height;
        short[] blocks = new short[cells];
        short[] teams = new short[cells];
        short[] drops = new short[cells];
        short[] solids = new short[cells];
        short[] floors = new short[cells];
        short[] overlays = new short[cells];
        short[] flags = new short[cells];
        short[] constructionTargets = new short[cells];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                Tile tile = Vars.world.tile(x, y);
                int index = y * width + x;
                if (tile == null) continue;
                boolean discovered = tileDiscovered(x, y);
                boolean visible = tileVisible(x, y);
                if (!discovered) continue;
                Item drop = tile.drop();
                if (drop != null) drops[index] = (short) (drop.id + 1);
                // raw-v2: preserve the game's floor/overlay/block/build model.
                // Undiscovered tiles are all zero. Discovered-but-currently-hidden
                // tiles expose only the discovered flag, never terrain/layers.
                int flagBits = 32;
                if (visible) {
                    floors[index] = (short) tile.floor().id;
                    overlays[index] = (short) tile.overlay().id;
                    blocks[index] = (short) tile.block().id;
                    teams[index] = (short) tile.team().id;
                    if (tile.solid()) flagBits |= 1;
                    if (tile.passable()) flagBits |= 2;
                    if (tile.synthetic()) flagBits |= 4;
                    if (tile.breakable()) flagBits |= 8;
                    if (tile.build instanceof ConstructBlock.ConstructBuild construction
                            && construction.current != null) {
                        constructionTargets[index] = (short) construction.current.id;
                        flagBits |= 16;
                    }
                    solids[index] = (short) (tile.block().solid ? 1 : 0);
                }
                flags[index] = (short) flagBits;
            }
        }
        long revision = ++mapRevision;
        MapSnapshot snapshot = new MapSnapshot(revision, width, height, blocks, teams, drops, solids,
                floors, overlays, flags, constructionTargets);
        synchronized (mapSnapshots) {
            mapSnapshots.put(revision, snapshot);
            while (mapSnapshots.size() > 8) {
                mapSnapshots.remove(mapSnapshots.keySet().iterator().next());
            }
        }
        lastMapCaptureTick = tick;
    }

    MapSnapshot findMapSnapshot(long revision) {
        synchronized (mapSnapshots) {
            return mapSnapshots.get(revision);
        }
    }

    private void startDataServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", DATA_PORT), 0);
            server.createContext("/data", dataPlane::handleData);
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            Log.info("[mindustry-agent] data plane started: " + dataBaseUrl);
        } catch (IOException error) {
            Log.err("[mindustry-agent] data plane failed", error);
        }
    }

    private int configuredSessionPort() {
        String env = System.getenv("PROBE_SESSION_PORT");
        if (env != null) {
            try {
                int value = Integer.parseInt(env);
                if (value >= 1024 && value <= 65535) return value;
            } catch (NumberFormatException ignored) {
            }
        }
        int saved = Core.settings == null ? SESSION_PORT_DEFAULT : Core.settings.getInt(SESSION_PORT_SETTING, SESSION_PORT_DEFAULT);
        return saved >= 1024 && saved <= 65535 ? saved : SESSION_PORT_DEFAULT;
    }

    private String configuredSessionBind() {
        String env = System.getenv("PROBE_SESSION_BIND");
        if (env != null && !env.trim().isEmpty()) return env.trim();
        boolean lan = Core.settings != null && Core.settings.getBool(SESSION_LAN_SETTING, false);
        return lan ? "0.0.0.0" : SESSION_BIND_DEFAULT;
    }

    private boolean startSessionServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(sessionBind, sessionPort), 0);
            server.createContext("/", sessionApi::handleSession);
            server.createContext("/data", dataPlane::handleData);
            server.createContext("/mcp", sessionApi::handleMcp);
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            sessionServer = server;
            Log.info("[mindustry-agent] session API listening on " + sessionBind + ":" + sessionPort);
            for (String url : lanSessionUrls()) {
                Log.info("[mindustry-agent] session LAN URL: " + url);
            }
            return true;
        } catch (IOException error) {
            Log.err("[mindustry-agent] session API failed", error);
            return false;
        }
    }

    boolean applySessionSettings(int port, boolean lan) {
        if (port < 1024 || port > 65535) return false;
        int previousPort = sessionPort;
        String previousBind = sessionBind;
        HttpServer previousServer = sessionServer;
        sessionServer = null;
        if (previousServer != null) previousServer.stop();
        sessionPort = port;
        sessionBind = lan ? "0.0.0.0" : SESSION_BIND_DEFAULT;
        if (Core.settings != null) {
            Core.settings.put(SESSION_PORT_SETTING, port);
            Core.settings.put(SESSION_LAN_SETTING, lan);
        }
        if (!startSessionServer()) {
            sessionPort = previousPort;
            sessionBind = previousBind;
            startSessionServer();
            return false;
        }
        if (EXPOSE_SESSION) writeDiscovery();
        return true;
    }

    java.util.List<String> lanSessionUrls() {
        java.util.List<String> urls = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback()) continue;
                Enumeration<InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
                    if (address.getAddress().length != 4) continue;
                    urls.add("http://" + address.getHostAddress() + ":" + sessionPort);
                }
            }
        } catch (SocketException ignored) {
        }
        if (urls.isEmpty()) urls.add("http://127.0.0.1:" + sessionPort);
        return urls;
    }

    private volatile boolean guideFallbackUsed = false;

    /** Build the category contents directly; the settings dialog already provides the scroll pane and menu. */

    private void startSocket() {
        Thread thread = new Thread(() -> {
            try (ServerSocket server = new ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1"))) {
                writeDiscovery();
                while (true) {
                    Socket socket = server.accept();
                    Thread client = new Thread(() -> clientLoop(socket), "mindustry-agent-client");
                    client.setDaemon(true);
                    client.start();
                }
            } catch (IOException error) {
                Log.err("[mindustry-agent] socket server failed", error);
            }
        }, "mindustry-agent-socket");
        thread.setDaemon(true);
        thread.start();
    }

    private static long currentPid() {
        if (Vars.android) {
            try {
                Class<?> process = Class.forName("android.os.Process");
                Object value = process.getMethod("myPid").invoke(null);
                return value instanceof Number number ? number.longValue() : 0;
            } catch (Throwable ignored) {
                return 0;
            }
        }
        try {
            Class<?> factory = Class.forName("java.lang.management.ManagementFactory");
            Object bean = factory.getMethod("getRuntimeMXBean").invoke(null);
            String name = String.valueOf(bean.getClass().getMethod("getName").invoke(bean));
            int at = name.indexOf('@');
            return Long.parseLong(at > 0 ? name.substring(0, at) : name);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    String requestDataBaseUrl(HttpExchange exchange) {
        return sessionApi.preferredSessionUrl() + "/data";
    }

    void writeDiscovery() {
        try {
            String json = Jval.newObject()
                    .put("port", PORT)
                    .put("token", token)
                    .put("protocol", PROTOCOL_VERSION)
                    .put("version", VERSION)
                    .put("requireAuth", requireAuth)
                    .put("dataPort", DATA_PORT)
                    .put("dataToken", dataToken)
                    .put("dataTokenExpires", dataTokenExpires)
                    .put("dataRateLimit", dataRateLimit)
                    .put("dataBaseUrl", dataBaseUrl)
                    .put("sessionPort", sessionPort)
                    .put("sessionBind", sessionBind)
                    .put("sessionBootstrapToken", EXPOSE_SESSION ? sessionBootstrapToken : "")
                    .put("pid", currentPid())
                    .toString(Jval.Jformat.plain);
            if (Vars.android) {
                // Android cannot use /tmp. Keep discovery in the app data directory;
                // the session prompt still exposes the bootstrap token.
                Fi base = Vars.dataDirectory != null ? Vars.dataDirectory : Core.files.local("mindustry-agent-probe");
                Fi directory = base.child("mindustry-agent-probe");
                directory.mkdirs();
                Fi file = directory.child("bridge-info.json");
                file.writeString(json, false, "UTF-8");
                Log.info("[mindustry-agent] discovery written: " + file.absolutePath());
                return;
            }
            File directory = new File(System.getProperty("java.io.tmpdir"), "mindustry-agent-probe");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException("cannot create discovery directory: " + directory);
            }
            File file = new File(directory, "bridge-info.json");
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(json.getBytes(StandardCharsets.UTF_8));
            }
            try {
                file.setReadable(false, false);
                file.setWritable(false, false);
                file.setReadable(true, true);
                file.setWritable(true, true);
            } catch (Throwable ignored) {
            }
            Log.info("[mindustry-agent] discovery written: " + file);
        } catch (IOException error) {
            Log.err("[mindustry-agent] failed to write discovery file", error);
        }
    }

    private void clientLoop(Socket socket) {
        try (Socket s = socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try {
                    queue.add(new Command(Jval.read(line), out));
                } catch (Throwable error) {
                    synchronized (out) {
                        out.write(Jval.newObject()
                                .put("ok", false)
                                .put("error", Jval.newObject().put("code", "bad_json").put("message", error.toString()))
                                .toString(Jval.Jformat.plain));
                        out.newLine();
                        out.flush();
                    }
                }
            }
        } catch (IOException error) {
            Log.err("[mindustry-agent] client failed", error);
        }
    }

    static final class Command {
        final Jval request;
        final BufferedWriter out;
        final Consumer<Jval> sink;
        volatile boolean started;
        volatile boolean cancelled;

        Command(Jval request, BufferedWriter out) {
            this.request = request;
            this.out = out;
            this.sink = null;
        }

        Command(Jval request, Consumer<Jval> sink) {
            this.request = request;
            this.out = null;
            this.sink = sink;
        }

        void send(Jval response) {
            if (sink != null) {
                sink.accept(response);
                return;
            }
            try {
                synchronized (out) {
                    out.write(response.toString(Jval.Jformat.plain));
                    out.newLine();
                    out.flush();
                }
            } catch (IOException error) {
                Log.err("[mindustry-agent] write failed", error);
            }
        }
    }

    private static final class OpCapacityException extends RuntimeException {
        OpCapacityException() {
            super("too many live operations");
        }
    }

    static final class CommandTimeoutException extends Exception {
        final boolean started;
        CommandTimeoutException(boolean started) {
            super(started ? "game command already started" : "game command not started");
            this.started = started;
        }
    }

    static final class CachedResponse {
        final int status;
        final String body;
        CachedResponse(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    static final class Op {
        String id;
        String kind;
        String status;
        float progress;
        float arriveRadius;
        float startDistance;
        double timeoutTick;
        double createdTick;
        Jval data;
        Unit targetUnit;
        Building targetBuilding;
        Vec2 targetPosition;
        Jval targetTiles;
        Jval planResults;
        java.util.List<String> planChildIds = new java.util.ArrayList<>();
        int buildX;
        int buildY;
        Block buildBlock;
        int mineStartAmount;
        int mineTargetAmount;
        boolean mineUntilFull;
        Item mineItem;
        Tile mineTile;
        int startUnitId;

        Jval toJson() {
            Jval json = Jval.newObject()
                    .put("opId", id)
                    .put("kind", kind)
                    .put("status", status)
                    .put("progress", progress);
            if (data != null) json.put("data", data);
            return json;
        }
    }

    static final class IdleController implements UnitController {
        Unit unit;

        @Override
        public void unit(Unit unit) {
            this.unit = unit;
        }

        @Override
        public Unit unit() {
            return unit;
        }

        @Override
        public void updateUnit() {
        }

        @Override
        public void removed(Unit unit) {
            this.unit = null;
        }
    }

    static final class ProbeController implements UnitController {
        Unit unit;
        volatile Vec2 target;
        volatile Unit followTarget;
        volatile float followDistance = 48f;
        volatile boolean boosting;
        volatile Teamc attackEntity;
        volatile Vec2 attackPosition;
        Vec2 pathTarget;
        List<Vec2> path = Collections.emptyList();
        int pathIndex;

        @Override
        public void unit(Unit unit) {
            this.unit = unit;
        }

        @Override
        public Unit unit() {
            return unit;
        }

        @Override
        public void updateUnit() {
            if (unit == null) return;
            if (unit.type.canBoost) unit.updateBoosting(boosting);

            if (followTarget != null) {
                if (followTarget.dead || followTarget.health <= 0) {
                    followTarget = null;
                } else {
                    float distance = (float) Math.hypot(followTarget.x - unit.x, followTarget.y - unit.y);
                    if (distance > followDistance) {
                        moveToward(new Vec2(followTarget.x, followTarget.y));
                    } else {
                        clearPath();
                    }
                    return;
                }
            }

            if (attackPosition != null) {
                if (attackEntity instanceof Unit targetUnit && (targetUnit.dead || targetUnit.health <= 0)) {
                    attackEntity = null;
                    attackPosition = null;
                } else if (attackEntity instanceof Building targetBuilding && targetBuilding.health <= 0) {
                    attackEntity = null;
                    attackPosition = null;
                } else {
                    float range = 0f;
                    for (var weapon : unit.type.weapons) {
                        range = Math.max(range, weapon.range());
                    }
                    float distance = (float) Math.hypot(attackPosition.x - unit.x, attackPosition.y - unit.y);
                    unit.aimX = attackPosition.x;
                    unit.aimY = attackPosition.y;
                    unit.isShooting = distance <= range;
                    if (distance > Math.max(8f, range * 0.8f)) {
                        moveToward(attackPosition);
                    } else {
                        clearPath();
                    }
                    return;
                }
            }

            if (target == null) {
                clearPath();
                unit.moveAt(new Vec2());
                unit.vel.setZero();
                return;
            }
            moveToward(target);
        }

        void clearPath() {
            pathTarget = null;
            path = Collections.emptyList();
            pathIndex = 0;
        }

        void moveToward(Vec2 destination) {
            if (unit == null) return;
            if (pathTarget == null || Math.hypot(pathTarget.x - destination.x, pathTarget.y - destination.y) > 4f) {
                pathTarget = new Vec2(destination);
                path = findPath(destination);
                pathIndex = 0;
            }
            while (pathIndex < path.size()
                    && Math.hypot(path.get(pathIndex).x - unit.x, path.get(pathIndex).y - unit.y) < 6f) {
                pathIndex++;
            }
            Vec2 waypoint = pathIndex < path.size() ? path.get(pathIndex) : destination;
            if (Math.hypot(waypoint.x - unit.x, waypoint.y - unit.y) < 1f && pathIndex >= path.size()) {
                if (target != null && Math.hypot(target.x - unit.x, target.y - unit.y) < 1f) target = null;
                unit.moveAt(new Vec2());
                return;
            }
            unit.moveAt(new Vec2(waypoint).sub(unit.x, unit.y).limit(unit.speed()));
        }

        List<Vec2> findPath(Vec2 destination) {
            if (unit == null || unit.type.flying || unit.dead) return Collections.emptyList();
            int width = Vars.world.width();
            int height = Vars.world.height();
            int startX = Math.max(0, Math.min(width - 1, (int) (unit.x / 8f)));
            int startY = Math.max(0, Math.min(height - 1, (int) (unit.y / 8f)));
            int goalX = Math.max(0, Math.min(width - 1, (int) (destination.x / 8f)));
            int goalY = Math.max(0, Math.min(height - 1, (int) (destination.y / 8f)));
            int start = startY * width + startX;
            int goal = goalY * width + goalX;
            if (start == goal) return Collections.emptyList();

            boolean[] visited = new boolean[width * height];
            int[] previous = new int[width * height];
            Arrays.fill(previous, -1);
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(start);
            visited[start] = true;
            int[] offsetsX = { 1, -1, 0, 0, 1, 1, -1, -1 };
            int[] offsetsY = { 0, 0, 1, -1, 1, -1, 1, -1 };
            boolean found = false;
            while (!queue.isEmpty() && !found) {
                int current = queue.poll();
                int cx = current % width;
                int cy = current / width;
                for (int i = 0; i < offsetsX.length; i++) {
                    int nx = cx + offsetsX[i];
                    int ny = cy + offsetsY[i];
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int next = ny * width + nx;
                    if (visited[next]) continue;
                    if (next != goal) {
                        Tile tile = Vars.world.tile(nx, ny);
                        if (tile == null || tile.block().solid) continue;
                    }
                    if (offsetsX[i] != 0 && offsetsY[i] != 0) {
                        Tile sideA = Vars.world.tile(cx + offsetsX[i], cy);
                        Tile sideB = Vars.world.tile(cx, cy + offsetsY[i]);
                        if (sideA == null || sideB == null || sideA.block().solid || sideB.block().solid) continue;
                    }
                    visited[next] = true;
                    previous[next] = current;
                    if (next == goal) {
                        found = true;
                        break;
                    }
                    queue.add(next);
                }
            }
            if (!found) return Collections.emptyList();
            ArrayList<Vec2> result = new ArrayList<>();
            int current = goal;
            while (current != start && current >= 0) {
                int x = current % width;
                int y = current / width;
                result.add(new Vec2(x * 8f + 4f, y * 8f + 4f));
                current = previous[current];
            }
            java.util.Collections.reverse(result);
            return result;
        }

        @Override
        public void removed(Unit unit) {
            this.unit = null;
            this.target = null;
            this.attackEntity = null;
            this.attackPosition = null;
            this.followTarget = null;
        }
    }
}
