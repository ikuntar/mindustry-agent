package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

import arc.Core;
import arc.Events;
import arc.files.Fi;
import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.math.geom.Vec2;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.ai.UnitStance;
import mindustry.content.Blocks;
import mindustry.content.TechTree;
import mindustry.core.World;
import mindustry.ctype.UnlockableContent;
import mindustry.entities.bullet.BulletType;
import mindustry.entities.units.BuildPlan;
import mindustry.entities.units.UnitController;
import mindustry.game.EventType;
import mindustry.game.Gamemode;
import mindustry.game.Rules;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Groups;
import mindustry.gen.Payloadc;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.logic.LAccess;
import mindustry.logic.Senseable;
import mindustry.mod.Mod;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.type.LiquidStack;
import mindustry.type.PayloadStack;
import mindustry.type.SectorPreset;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.ControlBlock;
import mindustry.world.blocks.defense.ForceProjector;
import mindustry.world.blocks.defense.MendProjector;
import mindustry.world.blocks.defense.OverdriveProjector;
import mindustry.world.blocks.defense.Wall;
import mindustry.world.blocks.defense.turrets.ContinuousTurret;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.LaserTurret;
import mindustry.world.blocks.defense.turrets.LiquidTurret;
import mindustry.world.blocks.defense.turrets.PowerTurret;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.distribution.BufferedItemBridge;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.distribution.DirectionBridge;
import mindustry.world.blocks.distribution.Duct;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.distribution.MassDriver;
import mindustry.world.blocks.distribution.OverflowGate;
import mindustry.world.blocks.distribution.Router;
import mindustry.world.blocks.distribution.Sorter;
import mindustry.world.blocks.distribution.StackConveyor;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.blocks.heat.HeatProducer;
import mindustry.world.blocks.liquid.Conduit;
import mindustry.world.blocks.liquid.LiquidRouter;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.payloads.BuildPayload;
import mindustry.world.blocks.payloads.Payload;
import mindustry.world.blocks.payloads.UnitPayload;
import mindustry.world.blocks.power.Battery;
import mindustry.world.blocks.power.PowerGenerator;
import mindustry.world.blocks.power.PowerGraph;
import mindustry.world.blocks.power.PowerNode;
import mindustry.world.blocks.power.ThermalGenerator;
import mindustry.world.blocks.production.AttributeCrafter;
import mindustry.world.blocks.production.BeamDrill;
import mindustry.world.blocks.production.BurstDrill;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.blocks.production.HeatCrafter;
import mindustry.world.blocks.production.Pump;
import mindustry.world.blocks.production.Separator;
import mindustry.world.blocks.production.SolidPump;
import mindustry.world.blocks.production.WallCrafter;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.storage.StorageBlock;
import mindustry.world.blocks.storage.Unloader;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.consumers.ConsumeCoolant;
import mindustry.world.consumers.ConsumeItemExplosive;
import mindustry.world.consumers.ConsumeItemFlammable;
import mindustry.world.consumers.ConsumeItemRadioactive;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumeLiquid;
import mindustry.world.consumers.ConsumeLiquidFlammable;
import mindustry.world.consumers.ConsumeLiquids;
import mindustry.world.consumers.ConsumePower;
import mindustry.world.meta.Attribute;
import mindustry.world.modules.ItemModule;

import ai.probe.http.HttpExchange;
import ai.probe.http.HttpServer;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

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
    static final String VERSION = "0.8.0";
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
    static final class DataTokenState {
        final String token;
        final long expires;

        DataTokenState(String token, long expires) {
            this.token = token;
            this.expires = expires;
        }
    }

    final long dataTokenTtlMs = Long.parseLong(
            System.getenv().getOrDefault("PROBE_DATA_TOKEN_TTL_MS", "3600000"));
    volatile DataTokenState dataTokenState = new DataTokenState(
            UUID.randomUUID().toString(),
            System.currentTimeMillis() + dataTokenTtlMs);
    final Object sessionAuthLock = new Object();
    private final Semaphore rawSocketPermits = new Semaphore(16);
    private static final int RAW_LINE_TIMEOUT_MS = 15000;
    private final long rawSocketIdleTimeoutMs = Math.max(0L, Long.parseLong(
            System.getenv().getOrDefault("PROBE_SOCKET_IDLE_TIMEOUT_MS", "120000")));
    private volatile boolean shutdownHookRegistered = false;
    private volatile File activeDiscoveryFile = null;
    volatile String sessionBootstrapToken = UUID.randomUUID().toString();
    volatile String sessionToken = "";
    volatile boolean sessionBootstrapUsed = false;
    volatile String mcpSessionId = "";
    final boolean requireAuth = !"0".equals(System.getenv("PROBE_REQUIRE_AUTH"));

    DataTokenState currentDataToken() {
        return dataTokenState;
    }

    synchronized DataTokenState rotateDataToken(boolean updateDiscovery) {
        DataTokenState next = new DataTokenState(
                UUID.randomUUID().toString(),
                System.currentTimeMillis() + dataTokenTtlMs);
        dataTokenState = next;
        if (updateDiscovery) writeDiscovery();
        return next;
    }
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
    private static final int FLOW_WINDOW = 60;
    private static final int FLOW_BUCKETS = FLOW_WINDOW + 1;
    private long flowLastTick = -1;
    private long[] flowLastAmounts;
    private long[][] flowIn;
    private long[][] flowOut;
    private int flowBucket = 0;
    private int flowObservedBuckets = 0;

    private static final int BUILDING_FLOW_MAX_TARGETS = 32;
    private static final int BUILDING_FLOW_WINDOW = 60;
    private static final int BUILDING_FLOW_BUCKETS = BUILDING_FLOW_WINDOW + 1;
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
        float previousHeadY = -1f;
        float previousTailY = -1f;
        long[] inserted = new long[BUILDING_FLOW_BUCKETS];
        long[] delivered = new long[BUILDING_FLOW_BUCKETS];

        BuildingFlow(int buildingId, Building building) {
            this.buildingId = buildingId;
            this.building = building;
            this.trackingSinceTick = (long) Vars.state.tick;
        }
    }
    final String dataBaseUrl = System.getenv().getOrDefault(
            "PROBE_DATA_BASE", "http://127.0.0.1:" + DATA_PORT + "/data");

    final ConcurrentLinkedQueue<Command> queue = new ConcurrentLinkedQueue<>();
    final Map<String, Op> ops = new ConcurrentHashMap<>();
    final Map<String, CachedResponse> idempotentResponses = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedResponse> eldest) {
            return size() > 256;
        }
    };
    final Map<String, CompletableFuture<CachedResponse>> idempotentInFlight = new ConcurrentHashMap<>();
    boolean lastPaused = false;
    boolean pauseKnown = false;
    volatile boolean inGameState = false;
    volatile boolean pausedState = false;
    volatile boolean gameOverState = false;
    volatile boolean wonState = false;
    volatile boolean capturedState = false;
    volatile long worldEpoch = 0L;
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
        // new UnitType(...) already registers itself once via Content.<init>().
        UnitType type = new UnitType("ai-" + baseName);
        for (java.lang.reflect.Field field : UnitType.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            String name = field.getName();
            if (name.equals("name") || name.equals("id") || name.equals("minfo")
                    || name.equals("localizedName") || name.equals("description")
                    || name.equals("details") || name.equals("techNode")) continue;
            try {
                Object value = field.get(base);
                if (name.equals("weapons") || name.equals("abilities") || name.equals("commands")) {
                    if (value instanceof Seq<?> seq) {
                        field.set(type, new Seq<>(seq));
                        continue;
                    }
                } else if (name.equals("immunities") && value instanceof ObjectSet<?> set) {
                    ObjectSet<Object> copy = new ObjectSet<>();
                    for (Object item : set) copy.add(item);
                    field.set(type, copy);
                    continue;
                }
                field.set(type, value);
            } catch (Throwable ignored) {
            }
        }
        type.techNode = null;
        type.playerControllable = false;
        type.useUnitCap = false;
        type.alwaysUnlocked = true;
        type.hidden = true;
        return type;
    }

    @Override
    public void loadContent() {
        for (String baseName : new String[]{"alpha", "beta", "gamma", "evoke", "incite", "emanate"}) {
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
        controlledBuilding = null;
        controllingBuilding = false;
        savedBuildingController = null;
        autoRespawn = true;
        controller = null;
        synchronized (ops) {
            ops.clear();
        }
        synchronized (eventLog) {
            eventLog.clear();
            eventSeq = 0;
            worldEpoch++;
            eventLog.notifyAll();
        }
        lastWave = Vars.state.wave;
        pauseKnown = false;
        pausedState = false;
        inGameState = Vars.state.isGame();
        gameOverState = Vars.state.isGame() && Vars.state.gameOver;
        wonState = Vars.state.isGame() && Vars.state.won;
        capturedState = sectorCaptured();
        synchronized (idempotentResponses) {
            idempotentResponses.clear();
        }
        idempotentInFlight.clear();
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
        synchronized (sessionAuthLock) {
            sessionBootstrapToken = UUID.randomUUID().toString();
            sessionBootstrapUsed = false;
        }
        writeDiscovery();
        Log.info("[mindustry-agent] bootstrap token rotated after world load");
        Log.info("[mindustry-agent] world loaded, waiting for requests");
    }

    <T> T runOnGameThread(java.util.function.Supplier<T> task) throws Exception {
        CompletableFuture<T> future = new CompletableFuture<>();
        Command command = new Command(
                () -> {
                    try {
                        future.complete(task.get());
                    } catch (Throwable error) {
                        future.completeExceptionally(error);
                    }
                },
                (code, msg) -> future.completeExceptionally(new GameTaskException(code, msg)));
        queue.add(command);
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException error) {
            boolean started;
            synchronized (command) {
                started = command.started;
                if (!started) command.cancelled = true;
            }
            throw new CommandTimeoutException(started);
        } catch (java.util.concurrent.ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Exception ex) throw ex;
            if (cause instanceof Error err) throw err;
            throw new RuntimeException(cause);
        }
    }

    private void update() {
        if (!Vars.state.isGame()) {
            inGameState = false;
            pausedState = false;
            gameOverState = false;
            wonState = false;
            capturedState = false;
            drainWithError("no_world", "No game is loaded");
            return;
        }

        inGameState = true;
        gameOverState = Vars.state.gameOver;
        wonState = Vars.state.won;
        capturedState = sectorCaptured();
        lastUpdateAt = System.currentTimeMillis();
        lastUpdateTick = (long) Vars.state.tick;
        detectPauseChange();
        detectWaveChange();
        if (controllingBuilding && (controlledBuilding == null || !controlledBuilding.isValid() || controlledBuilding.dead)) {
            controlledBuilding = null;
            controllingBuilding = false;
            savedBuildingController = null;
        }
        if (possessing && (assistant == null || assistant.dead || !assistant.isValid())) {
            possessing = false;
            savedController = null;
            assistant = null;
            controller = null;
        }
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
                    if (command.task == null) {
                        command.send(Jval.newObject()
                                .put("id", commandId(command))
                                .put("ok", false)
                                .put("error", Jval.newObject()
                                        .put("code", "not_executed")
                                        .put("message", "Command timed out before the game thread picked it up")));
                    }
                    continue;
                }
                command.started = true;
            }
            if (command.task != null) {
                try {
                    command.task.run();
                } catch (Throwable error) {
                    Log.err("[mindustry-agent] internal game task failed", error);
                }
                continue;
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
                    assistant.controlWeapons(false);
                    assistant.isShooting = false;
                } else if ("follow".equals(op.kind)) {
                    controller.followTarget = null;
                } else if ("deconstruct".equals(op.kind)) {
                    controller.target = null;
                    if (assistant != null) assistant.clearBuilding();
                } else if ("repair".equals(op.kind)) {
                    controller.repairTarget = null;
                    assistant.controlWeapons(false);
                    assistant.isShooting = false;
                } else if ("build".equals(op.kind)) {
                    if (assistant != null) assistant.clearBuilding();
                } else if ("mine".equals(op.kind)) {
                    assistant.mineTile = null;
                }
                continue;
            }
            if ("attack".equals(op.kind)) {
                if (op.targetUnit != null || op.targetBuilding != null) {
                    boolean gone = op.targetUnit != null
                            ? (op.targetUnit.dead || !op.targetUnit.isValid() || op.targetUnit.health <= 0f)
                            : (!op.targetBuilding.isValid() || op.targetBuilding.health <= 0f);
                    float health = gone ? 0f : (op.targetUnit != null ? op.targetUnit.health : op.targetBuilding.health);
                    if (gone) {
                        op.status = "done";
                        op.progress = 1f;
                        op.data = Jval.newObject().put("targetHealth", 0f);
                        controller.attackEntity = null;
                        controller.attackPosition = null;
                        assistant.controlWeapons(false);
                        assistant.isShooting = false;
                    } else {
                        op.data = Jval.newObject().put("targetHealth", health);
                    }
                } else if (op.targetPosition != null) {
                    float range = 0f;
                    for (var weapon : assistant.type.weapons) range = Math.max(range, weapon.range());
                    float distance = (float) Math.hypot(op.targetPosition.x - assistant.x, op.targetPosition.y - assistant.y);
                    if (distance <= range) {
                        if (op.attackInRangeStartTick < 0) {
                            op.attackInRangeStartTick = Vars.state.tick;
                        }
                        double elapsed = Vars.state.tick - op.attackInRangeStartTick;
                        int duration = Math.max(1, op.attackDurationTicks);
                        op.progress = Math.max(0f, Math.min(0.99f, (float) (elapsed / duration)));
                        if (elapsed >= duration) {
                            op.status = "done";
                            op.progress = 1f;
                            op.data = Jval.newObject()
                                    .put("kind", "position")
                                    .put("x", tileOf(op.targetPosition.x))
                                    .put("y", tileOf(op.targetPosition.y))
                                    .put("inRange", true)
                                    .put("durationTicks", duration);
                            controller.attackPosition = null;
                            assistant.controlWeapons(false);
                            assistant.isShooting = false;
                        }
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
                if (target != null && target.block() == op.buildBlock
                        && (target.build == null || target.team() == assistant.team)) {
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
                float range = healRange(assistant);
                if (op.targetBuilding == null || op.targetBuilding.health <= 0f || !op.targetBuilding.isValid()) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "target_gone");
                    if (controller != null) controller.repairTarget = null;
                    assistant.controlWeapons(false);
                    assistant.isShooting = false;
                } else if (Math.hypot(op.targetBuilding.x - assistant.x, op.targetBuilding.y - assistant.y) > range) {
                    op.status = "failed";
                    op.progress = 0f;
                    op.data = Jval.newObject().put("code", "out_of_range");
                    if (controller != null) controller.repairTarget = null;
                    assistant.controlWeapons(false);
                    assistant.isShooting = false;
                } else if (op.targetBuilding.health >= op.targetBuilding.maxHealth) {
                    op.status = "done";
                    op.progress = 1f;
                    op.data = Jval.newObject()
                            .put("x", op.targetBuilding.tile.x)
                            .put("y", op.targetBuilding.tile.y)
                            .put("health", op.targetBuilding.health)
                            .put("maxHealth", op.targetBuilding.maxHealth);
                    if (controller != null) controller.repairTarget = null;
                    assistant.controlWeapons(false);
                    assistant.isShooting = false;
                } else {
                    if (controller != null) controller.repairTarget = op.targetBuilding;
                    op.data = Jval.newObject()
                            .put("x", op.targetBuilding.tile.x)
                            .put("y", op.targetBuilding.tile.y)
                            .put("health", op.targetBuilding.health)
                            .put("maxHealth", op.targetBuilding.maxHealth);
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
                .put("maxHealth", building.maxHealth)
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
            Jval incomingTiles = Jval.newArray();
            for (int i = 0; i < bridge.incoming.size; i++) {
                int packed = bridge.incoming.items[i];
                incoming.add(packed);
                if (packed != -1) {
                    Point2 unpacked = Point2.unpack(packed);
                    incomingTiles.add(Jval.newObject().put("x", unpacked.x).put("y", unpacked.y));
                }
            }
            Jval bridgeJson = Jval.newObject()
                    .put("link", bridge.link)
                    .put("incoming", incoming)
                    .put("incomingTiles", incomingTiles)
                    .put("transportTime", building.block instanceof ItemBridge itemBridge ? itemBridge.transportTime : 0f)
                    .put("transportCounter", bridge.transportCounter)
                    .put("warmup", bridge.warmup)
                    .put("moved", bridge.moved)
                    .put("wasMoved", bridge.wasMoved);
            if (bridge.link != -1) {
                Point2 linkPos = Point2.unpack(bridge.link);
                bridgeJson.put("linkTile", Jval.newObject().put("x", linkPos.x).put("y", linkPos.y));
            } else {
                bridgeJson.put("linkTile", Jval.NULL);
            }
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

    static float healRange(Unit unit) {
        if (unit == null || unit.type == null) return 0f;
        float range = 0f;
        for (Weapon weapon : unit.type.weapons) {
            if (weapon != null && weapon.bullet != null
                    && (weapon.bullet.healPercent > 0f || weapon.bullet.healAmount > 0f)) {
                range = Math.max(range, weapon.range());
            }
        }
        return range > 0f ? range : unit.type.range;
    }

    void supersedeOps(String... kinds) {
        for (Op existing : ops.values()) {
            if (!"running".equals(existing.status) && !"queued".equals(existing.status)) continue;
            for (String kind : kinds) {
                if (kind.equals(existing.kind)) {
                    existing.status = "cancelled";
                    existing.progress = 0f;
                    existing.data = Jval.newObject().put("code", "superseded");
                    break;
                }
            }
        }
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
        Vec2 controllerTarget = controller.target;
        if (controllerTarget == null) return;

        for (Op op : ops.values()) {
            if (!"move".equals(op.kind) || !"running".equals(op.status)) continue;
            Vec2 target = op.moveTarget != null ? op.moveTarget : controllerTarget;
            float distance = (float) Math.hypot(target.x - assistant.x, target.y - assistant.y);
            op.progress = Math.max(0f, Math.min(0.99f, 1f - distance / Math.max(1f, op.startDistance)));
            if (distance <= op.arriveRadius) {
                op.status = "done";
                op.progress = 1f;
                op.data = Jval.newObject()
                        .put("x", tileOf(assistant.x))
                        .put("y", tileOf(assistant.y));
                if (controller.target != null && (op.moveTarget == null || controller.target.epsilonEquals(op.moveTarget, 0.01f))) {
                    controller.target = null;
                    assistant.moveAt(new Vec2());
                    assistant.vel.setZero();
                }
            }
        }
    }

    private void handle(Command command) {
        Jval request = command.request;
        String op = request.getString("op", "");

        if (requireAuth && !"hello".equals(op) && !HttpResponses.constantTimeEquals(token, request.getString("token", ""))) {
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
            if (writerToken.isEmpty() || !HttpResponses.constantTimeEquals(writerToken, supplied) || System.currentTimeMillis() >= writerExpires) {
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

        if (pausedState && !OpRegistry.isReadOnly(op) && !"resume".equals(op)
                && !("set_game_paused".equals(op) && !request.getBool("paused", true))
                && !("build_queue".equals(op) && "get".equals(request.getString("action", "get")))) {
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
        if ("set_game_paused".equals(op)) {
            metaActions.handleSetGamePaused(command, request, op);
            return;
        }
        if ("get_map_summary".equals(op)) {
            readActions.handleGetMapSummary(command, request, op);
            return;
        }
        if ("get_context".equals(op)) {
            readActions.handleGetContext(command, request, op);
            return;
        }
        if ("get_action_status".equals(op)) {
            readActions.handleGetActionStatus(command, request, op);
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
        if ("get_wave_info".equals(op)) {
            readActions.handleGetWaveInfo(command, request, op);
            return;
        }
        if ("find_resources".equals(op)) {
            readActions.handleFindResources(command, request, op);
            return;
        }
        if ("list_buildings".equals(op)) {
            readActions.handleListBuildings(command, request, op);
            return;
        }
        if ("get_capabilities".equals(op)) {
            readActions.handleGetCapabilities(command, request, op);
            return;
        }
        if ("scan_entities".equals(op)) {
            readActions.handleScanEntities(command, request, op);
            return;
        }
        if ("get_tiles".equals(op)) {
            readActions.handleGetTiles(command, request, op);
            return;
        }
        if ("transfer_items".equals(op)) {
            buildActions.handleTransferItems(command, request, op);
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
        if ("unit_ability".equals(op)) {
            unitActions.handleUnitAbility(command, request, op);
            return;
        }
        if ("control".equals(op)) {
            unitActions.handleControl(command, request, op);
            return;
        }
        if ("stop_action".equals(op)) {
            unitActions.handleStopAction(command, request, op);
            return;
        }
        if ("build_queue".equals(op)) {
            buildActions.handleBuildQueue(command, request, op);
            return;
        }
        if ("get_flow".equals(op)) {
            readActions.handleGetFlow(command, request, op);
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
        if ("move_to".equals(op)) {
            unitActions.handleMoveTo(command, request, op);
            return;
        }
        if ("build".equals(op)) {
            buildActions.handleBuild(command, request, op);
            return;
        }
        if ("list_controllable_blocks".equals(op)) {
            readActions.handleListControllableBlocks(command, request, op);
            return;
        }
        if ("rotate_data_token".equals(op)) {
            metaActions.handleRotateDataToken(command, request, op);
            return;
        }
        // Debug/test fixtures (already gated by OpRegistry.isDebug && DEBUG_OPS above).
        if ("spawn_ally".equals(op)) {
            debugActions.handleSpawnAlly(command, request, op);
            return;
        }
        if ("set_type_player_controllable".equals(op)) {
            debugActions.handleSetTypePlayerControllable(command, request, op);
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
        if ("set_floor".equals(op)) {
            debugActions.handleSetFloor(command, request, op);
            return;
        }
        if ("damage_building".equals(op)) {
            debugActions.handleDamageBuilding(command, request, op);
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

    static Jval finiteOrNull(float value) {
        return Float.isFinite(value) ? Jval.valueOf(value) : Jval.NULL;
    }

    static float finiteOrZero(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    private Jval ammoJson(String kind, String name, BulletType bullet) {
        return Jval.newObject()
                .put(kind, name)
                .put("ammoMultiplier", finiteOrZero(bullet.ammoMultiplier))
                .put("ammoPerItem", finiteOrZero(bullet.ammoMultiplier))
                .put("reloadMultiplier", finiteOrZero(bullet.reloadMultiplier))
                .put("rangeChange", finiteOrZero(tileOf(bullet.rangeChange)))
                .put("damage", finiteOrZero(bullet.damage))
                .put("splashDamage", finiteOrZero(bullet.splashDamage))
                .put("lifetime", finiteOrNull(bullet.lifetime))
                .put("speed", finiteOrZero(bullet.speed))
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
        } else if (turret instanceof PowerTurret powerTurret && powerTurret.shootType != null) {
            ammoTypes.add(ammoJson("energy", "power", powerTurret.shootType));
        } else if (turret instanceof LaserTurret laserTurret && laserTurret.shootType != null) {
            ammoTypes.add(ammoJson("energy", "power", laserTurret.shootType));
        } else if (turret instanceof ContinuousTurret continuousTurret && continuousTurret.shootType != null) {
            ammoTypes.add(ammoJson("energy", "power", continuousTurret.shootType));
        }
        result.put("inaccuracy", turret.inaccuracy)
                .put("shots", turret.shoot == null ? 1 : turret.shoot.shots);
        if (turret.heatRequirement > 0f) result.put("heatRequirement", turret.heatRequirement);
        if (ammoTypes.asArray().size > 0) result.put("ammoTypes", ammoTypes);
        return result;
    }

    static String blockRoleStatic(Block block) {
        if (block instanceof Drill || block instanceof BeamDrill || block instanceof BurstDrill) return "drill";
        if (block instanceof Pump) return "pump";
        if (block instanceof Turret) return "turret";
        if (block instanceof CoreBlock) return "core";
        if (block instanceof UnitFactory || block instanceof Reconstructor || block instanceof UnitAssembler) return "unit-factory";
        if (block instanceof GenericCrafter || block instanceof Separator || block instanceof WallCrafter) return "factory";
        if (block instanceof PowerGenerator || block instanceof PowerNode || block instanceof Battery) return "power";
        if (block instanceof Conveyor || block instanceof Duct || block instanceof StackConveyor) return "conveyor";
        if (block instanceof ItemBridge || block instanceof MassDriver || block instanceof Sorter
                || block instanceof Router || block instanceof OverflowGate || block instanceof Unloader
                || block instanceof DirectionBridge) return "distribution";
        if (block instanceof Conduit || block instanceof LiquidRouter) return "liquid";
        if (block instanceof StorageBlock) return "storage";
        if (block instanceof Wall) return "wall";
        if (block instanceof LogicBlock) return "logic";
        if (block instanceof MendProjector || block instanceof ForceProjector || block instanceof OverdriveProjector) return "effect";
        return "block";
    }

    private String blockRole(Block block) {
        return blockRoleStatic(block);
    }

    static Jval floorAttributesJson(Floor floor) {
        Jval attrs = Jval.newObject();
        if (floor == null || floor.attributes == null) return attrs;
        for (Attribute attr : Attribute.all) {
            float val = floor.attributes.get(attr);
            if (val != 0f) attrs.put(attr.name, val);
        }
        return attrs;
    }

    static Jval floorMetaJson(Floor floor) {
        return Jval.newObject()
                .put("name", floor.name)
                .put("itemDrop", floor.itemDrop == null ? "" : floor.itemDrop.name)
                .put("dropHardness", floor.itemDrop == null ? -1 : floor.itemDrop.hardness)
                .put("liquidDrop", floor.liquidDrop == null ? "" : floor.liquidDrop.name)
                .put("liquidMultiplier", floor.liquidMultiplier)
                .put("wallOre", floor.wallOre)
                .put("isLiquid", floor.isLiquid)
                .put("isDeep", floor.isDeep())
                .put("drownTime", finiteOrNull(floor.drownTime))
                .put("speedMultiplier", finiteOrZero(floor.speedMultiplier))
                .put("attributes", floorAttributesJson(floor));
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
                .put("itemCapacity", block.itemCapacity)
                .put("liquidCapacity", block.liquidCapacity)
                .put("floating", block.floating)
                .put("fogRadius", block.fogRadius)
                .put("placeableLiquid", block.placeableLiquid)
                .put("requiresWater", block.requiresWater)
                .put("unitCapModifier", block.unitCapModifier)
                .put("absorbLasers", block.absorbLasers)
                .put("insulated", block.insulated);
        if (block instanceof Floor floor) {
            result.put("floor", floorMetaJson(floor));
        }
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
            } else if (consume instanceof ConsumeItemFlammable flammable) {
                Jval valid = Jval.newArray();
                for (Item item : Vars.content.items()) {
                    if (item.flammability >= flammable.minFlammability) valid.add(item.name);
                }
                inputs.add(Jval.newObject()
                        .put("kind", "flammable_item")
                        .put("minFlammability", flammable.minFlammability)
                        .put("validItems", valid)
                        .put("optional", consume.optional)
                        .put("booster", consume.booster));
            } else if (consume instanceof ConsumeItemRadioactive radioactive) {
                Jval valid = Jval.newArray();
                for (Item item : Vars.content.items()) {
                    if (item.radioactivity >= radioactive.minRadioactivity) valid.add(item.name);
                }
                inputs.add(Jval.newObject()
                        .put("kind", "radioactive_item")
                        .put("minRadioactivity", radioactive.minRadioactivity)
                        .put("validItems", valid)
                        .put("optional", consume.optional)
                        .put("booster", consume.booster));
            } else if (consume instanceof ConsumeItemExplosive explosive) {
                Jval valid = Jval.newArray();
                for (Item item : Vars.content.items()) {
                    if (item.explosiveness >= explosive.minExplosiveness) valid.add(item.name);
                }
                inputs.add(Jval.newObject()
                        .put("kind", "explosive_item")
                        .put("minExplosiveness", explosive.minExplosiveness)
                        .put("validItems", valid)
                        .put("optional", consume.optional)
                        .put("booster", consume.booster));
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
            } else if (consume instanceof ConsumeLiquidFlammable flammableLiquid) {
                inputs.add(Jval.newObject()
                        .put("kind", "flammable_liquid")
                        .put("minFlammability", flammableLiquid.minFlammability)
                        .put("amount", flammableLiquid.amount)
                        .put("amountPerSecond", flammableLiquid.amount * 60f)
                        .put("optional", consume.optional)
                        .put("booster", consume.booster));
            } else if (consume instanceof ConsumeCoolant coolant) {
                inputs.add(Jval.newObject()
                        .put("kind", "coolant")
                        .put("amount", coolant.amount)
                        .put("amountPerSecond", coolant.amount * 60f)
                        .put("maxTemp", coolant.maxTemp)
                        .put("maxFlammability", coolant.maxFlammability)
                        .put("allowLiquid", coolant.allowLiquid)
                        .put("allowGas", coolant.allowGas)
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
            float liquidPerSecond = pump instanceof SolidPump
                    ? pump.pumpAmount * 60f
                    : pump.pumpAmount * 60f * pump.size * pump.size;
            result.put("pumpAmountPerTick", finiteOrZero(pump.pumpAmount))
                    .put("liquidPerSecond", finiteOrNull(liquidPerSecond))
                    .put("liquidSource", "tile.floor.liquidDrop; query get_tile/get_tiles");
        }
        if (block.consPower != null) {
            ConsumePower power = block.consPower;
            result.put("power", Jval.newObject()
                    .put("usagePerTick", finiteOrNull(power.usage))
                    .put("usePerSecond", finiteOrNull(power.usage * 60f))
                    .put("capacity", finiteOrZero(power.capacity))
                    .put("buffered", power.buffered));
        }
        if (block instanceof PowerGenerator generator) {
            result.put("powerProductionPerSecond", finiteOrNull(generator.powerProduction * 60f));
        }
        if (block instanceof PowerNode node) {
            result.put("laserRangeTiles", node.laserRange)
                    .put("maxNodes", node.maxNodes);
        }
        if (block instanceof ItemBridge bridge) {
            result.put("rangeTiles", bridge.range);
        }
        if (block instanceof MassDriver driver) {
            result.put("rangeTiles", tileOf(driver.range))
                    .put("reloadTicks", driver.reload);
        }
        if (block instanceof Duct duct) {
            result.put("speedTicks", duct.speed)
                    .put("itemsPerSecond", duct.speed > 0f ? 60f / duct.speed : 0f);
        }
        if (block instanceof StackConveyor stack) {
            result.put("speed", stack.speed)
                    .put("itemsPerSecond", stack.speed * 60f * stack.itemCapacity);
        }
        if (block instanceof AttributeCrafter attrCrafter && attrCrafter.attribute != null) {
            result.put("attribute", attrCrafter.attribute.name)
                    .put("baseEfficiency", attrCrafter.baseEfficiency)
                    .put("minEfficiency", attrCrafter.minEfficiency);
        }
        if (block instanceof ThermalGenerator thermal && thermal.attribute != null) {
            result.put("attribute", thermal.attribute.name)
                    .put("minEfficiency", thermal.minEfficiency);
        }
        if (block instanceof SolidPump solidPump && solidPump.attribute != null) {
            result.put("attribute", solidPump.attribute.name)
                    .put("baseEfficiency", solidPump.baseEfficiency);
        }
        if (block instanceof MendProjector mend) {
            result.put("rangeTiles", tileOf(mend.range))
                    .put("healPercent", mend.healPercent)
                    .put("reloadTicks", mend.reload)
                    .put("phaseBoost", mend.phaseBoost)
                    .put("phaseRangeBoostTiles", tileOf(mend.phaseRangeBoost));
        }
        if (block instanceof ForceProjector force) {
            result.put("radiusTiles", tileOf(force.radius))
                    .put("shieldHealth", force.shieldHealth)
                    .put("phaseRadiusBoostTiles", tileOf(force.phaseRadiusBoost))
                    .put("phaseShieldBoost", force.phaseShieldBoost);
        }
        if (block instanceof OverdriveProjector overdrive) {
            result.put("rangeTiles", tileOf(overdrive.range))
                    .put("speedBoost", overdrive.speedBoost)
                    .put("speedBoostPhase", overdrive.speedBoostPhase)
                    .put("phaseRangeBoostTiles", tileOf(overdrive.phaseRangeBoost));
        }
        if (block instanceof HeatCrafter heatCrafter) {
            result.put("heatRequirement", heatCrafter.heatRequirement);
        }
        if (block instanceof HeatProducer heatProducer) {
            result.put("heatOutput", heatProducer.heatOutput);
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
                        String payloadType = stack.item instanceof UnitType ? "unit"
                                : stack.item instanceof Block ? "block"
                                : stack.item.getContentType().name();
                        requirements.add(Jval.newObject()
                                .put("item", stack.item.name)
                                .put("type", payloadType)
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
            result.put("armor", wall.armor)
                    .put("chanceDeflect", wall.chanceDeflect)
                    .put("absorbLasers", wall.absorbLasers)
                    .put("insulated", wall.insulated);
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
                    .put("reloadTicks", finiteOrZero(weapon.reload))
                    .put("display", weapon.display)
                    .put("controllable", weapon.controllable)
                    .put("rotate", weapon.rotate)
                    .put("inaccuracy", finiteOrZero(weapon.inaccuracy))
                    .put("shootCone", finiteOrZero(weapon.shootCone));
            try {
                entry.put("range", finiteOrZero(tileOf(weapon.range())));
            } catch (Throwable ignored) {
                entry.put("range", 0f);
            }
            try {
                entry.put("shotsPerSecond", finiteOrZero(weapon.shotsPerSec()));
            } catch (Throwable ignored) {
                entry.put("shotsPerSecond", 0f);
            }
            try {
                entry.put("dpsEstimate", finiteOrZero(weapon.dps()));
            } catch (Throwable ignored) {
                entry.put("dpsEstimate", 0f);
            }
            BulletType bullet = weapon.bullet;
            if (bullet != null) {
                entry.put("damage", bullet.damage);
                entry.put("bullet", Jval.newObject()
                        .put("type", bullet.getClass().getSimpleName())
                        .put("damage", finiteOrZero(bullet.damage))
                        .put("splashDamage", finiteOrZero(bullet.splashDamage))
                        .put("splashDamageRadius", finiteOrZero(tileOf(bullet.splashDamageRadius)))
                        .put("speed", finiteOrZero(bullet.speed))
                        .put("lifetimeTicks", finiteOrNull(bullet.lifetime))
                        .put("range", finiteOrZero(tileOf(bullet.range)))
                        .put("hitSize", finiteOrZero(tileOf(bullet.hitSize)))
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
                .put("buildRange", tileOf(type.buildRange))
                .put("canHeal", type.canHeal)
                .put("targetAir", type.targetAir)
                .put("targetGround", type.targetGround)
                .put("naval", type.naval)
                .put("hovering", type.hovering)
                .put("canDrown", type.canDrown)
                .put("hitSize", tileOf(type.hitSize))
                .put("fogRadius", type.fogRadius)
                .put("mineSpeed", type.mineSpeed)
                .put("mineTier", type.mineTier)
                .put("mineRange", tileOf(type.mineRange))
                .put("itemCapacity", type.itemCapacity)
                .put("payloadCapacity", type.payloadCapacity)
                .put("canBoost", type.canBoost);
    }

    Jval contentJson(String type, String query, String role, boolean unlockedOnly, int offset, int limit) {
        String q = query == null ? "" : query.toLowerCase();
        String roleFilter = role == null ? "" : role.toLowerCase();
        int safeOffset = Math.max(0, offset);
        int safeLimit = limit <= 0 ? 0 : Math.min(2000, limit);
        Jval data = Jval.newObject();
        Jval counts = Jval.newObject();
        Jval returned = Jval.newObject();
        Jval truncated = Jval.newObject();
        Jval nextOffsets = Jval.newObject();
        if ("all".equals(type) || "blocks".equals(type)) {
            Jval blocks = Jval.newArray();
            int total = 0;
            for (Block block : Vars.content.blocks()) {
                if (!matches(block.name, q)) continue;
                if (!roleFilter.isEmpty() && !roleFilter.equals(blockRoleStatic(block))) continue;
                if (unlockedOnly && !block.unlockedNowHost()) continue;
                if (total >= safeOffset && (safeLimit == 0 || blocks.asArray().size < safeLimit)) {
                    Jval requirements = Jval.newArray();
                    for (ItemStack stack : block.requirements) {
                        requirements.add(Jval.newObject()
                                .put("item", stack.item.name)
                                .put("amount", stack.amount));
                    }
                    blocks.add(Jval.newObject()
                            .put("name", block.name)
                            .put("id", block.id)
                            .put("size", block.size)
                            .put("health", block.health)
                            .put("armor", block.armor)
                            .put("requirements", requirements)
                            .put("researched", block.unlockedNowHost())
                            .put("researchCost", researchJson(block))
                            .put("meta", contentMeta(block))
                            .put("parameters", blockParameters(block)));
                }
                total++;
            }
            boolean isTrunc = safeOffset + blocks.asArray().size < total;
            data.put("blocks", blocks);
            counts.put("blocks", total);
            returned.put("blocks", blocks.asArray().size);
            truncated.put("blocks", isTrunc);
            nextOffsets.put("blocks", isTrunc ? safeOffset + blocks.asArray().size : -1);
        }
        if ("all".equals(type) || "units".equals(type)) {
            Jval units = Jval.newArray();
            java.util.HashSet<Integer> seenUnits = new java.util.HashSet<>();
            int total = 0;
            for (UnitType unit : Vars.content.units()) {
                if (!matches(unit.name, q)) continue;
                if (!seenUnits.add((int) unit.id)) continue;
                if (unlockedOnly && !unit.unlockedNowHost()) continue;
                if (total >= safeOffset && (safeLimit == 0 || units.asArray().size < safeLimit)) {
                    units.add(Jval.newObject()
                            .put("name", unit.name)
                            .put("id", unit.id)
                            .put("health", unit.health)
                            .put("flying", unit.flying)
                            .put("playerControllable", unit.playerControllable)
                            .put("researched", unit.unlockedNowHost())
                            .put("researchCost", researchJson(unit))
                            .put("meta", contentMeta(unit))
                            .put("parameters", unitParameters(unit)));
                }
                total++;
            }
            boolean isTrunc = safeOffset + units.asArray().size < total;
            data.put("units", units);
            counts.put("units", total);
            returned.put("units", units.asArray().size);
            truncated.put("units", isTrunc);
            nextOffsets.put("units", isTrunc ? safeOffset + units.asArray().size : -1);
        }
        if ("all".equals(type) || "items".equals(type)) {
            Jval items = Jval.newArray();
            int total = 0;
            for (Item item : Vars.content.items()) {
                if (!matches(item.name, q)) continue;
                if (unlockedOnly && !item.unlockedNowHost()) continue;
                if (total >= safeOffset && (safeLimit == 0 || items.asArray().size < safeLimit)) {
                    items.add(Jval.newObject().put("name", item.name).put("id", item.id)
                            .put("meta", contentMeta(item))
                            .put("parameters", itemParameters(item)));
                }
                total++;
            }
            boolean isTrunc = safeOffset + items.asArray().size < total;
            data.put("items", items);
            counts.put("items", total);
            returned.put("items", items.asArray().size);
            truncated.put("items", isTrunc);
            nextOffsets.put("items", isTrunc ? safeOffset + items.asArray().size : -1);
        }
        if ("all".equals(type) || "liquids".equals(type)) {
            Jval liquids = Jval.newArray();
            int total = 0;
            for (Liquid liquid : Vars.content.liquids()) {
                if (!matches(liquid.name, q)) continue;
                if (unlockedOnly && !liquid.unlockedNowHost()) continue;
                if (total >= safeOffset && (safeLimit == 0 || liquids.asArray().size < safeLimit)) {
                    liquids.add(Jval.newObject().put("name", liquid.name).put("id", liquid.id)
                            .put("meta", contentMeta(liquid))
                            .put("parameters", liquidParameters(liquid)));
                }
                total++;
            }
            boolean isTrunc = safeOffset + liquids.asArray().size < total;
            data.put("liquids", liquids);
            counts.put("liquids", total);
            returned.put("liquids", liquids.asArray().size);
            truncated.put("liquids", isTrunc);
            nextOffsets.put("liquids", isTrunc ? safeOffset + liquids.asArray().size : -1);
        }
        data.put("counts", counts).put("returned", returned).put("truncated", truncated).put("offset", safeOffset).put("nextOffset", nextOffsets);
        return data;
    }

    Jval logicBuildJson(LogicBlock.LogicBuild logic) {
        Jval links = Jval.newArray();
        if (logic.links != null) {
            for (LogicBlock.LogicLink link : logic.links) {
                if (link == null) continue;
                links.add(Jval.newObject()
                        .put("x", link.x)
                        .put("y", link.y)
                        .put("name", link.name == null ? "" : link.name)
                        .put("valid", link.valid));
            }
        }
        return Jval.newObject()
                .put("code", logic.code == null ? "" : logic.code)
                .put("links", links);
    }

    Jval unitFactoryStatusJson(UnitFactory.UnitFactoryBuild factoryBuild) {
        UnitFactory factory = (UnitFactory) factoryBuild.block;
        int planIdx = factoryBuild.currentPlan;
        String unitName = "";
        float timeTicks = 0f;
        String blockedReason = "none";
        if (planIdx < 0 || planIdx >= factory.plans.size) {
            blockedReason = "no_plan";
        } else {
            UnitFactory.UnitPlan plan = factory.plans.get(planIdx);
            if (plan != null && plan.unit != null) {
                unitName = plan.unit.name;
                timeTicks = plan.time;
                if (factoryBuild.team.data().countType(plan.unit) >= mindustry.entities.Units.getCap(factoryBuild.team)) {
                    blockedReason = "unit_cap_reached";
                } else if (plan.requirements != null) {
                    for (ItemStack stack : plan.requirements) {
                        if (factoryBuild.items == null || factoryBuild.items.get(stack.item) < stack.amount) {
                            blockedReason = "missing_items";
                            break;
                        }
                    }
                }
                if ("none".equals(blockedReason) && factoryBuild.progress() >= 0.99f) {
                    blockedReason = "exit_blocked";
                }
            }
        }
        return Jval.newObject()
                .put("currentPlan", planIdx)
                .put("unit", unitName)
                .put("progress", factoryBuild.progress())
                .put("timeTicks", timeTicks)
                .put("blockedReason", blockedReason);
    }

    Jval commandAiJson(Unit unit) {
        if (!(unit.controller() instanceof mindustry.ai.types.CommandAI ai)) return null;
        Jval stances = Jval.newArray();
        for (UnitStance stance : Vars.content.unitStances()) {
            if (stance != null && ai.hasStance(stance)) stances.add(stance.name);
        }
        Jval targetPos = ai.targetPos == null ? Jval.NULL
                : Jval.newObject().put("x", tileOf(ai.targetPos.x)).put("y", tileOf(ai.targetPos.y));
        int targetUnitId = ai.attackTarget instanceof Unit targetUnit ? targetUnit.id : -1;
        int targetBuildingId = ai.attackTarget instanceof Building targetBuilding ? targetBuilding.id
                : ai.targetBuild != null ? ai.targetBuild.id : -1;
        return Jval.newObject()
                .put("command", ai.command == null ? "" : ai.command.name)
                .put("targetPos", targetPos)
                .put("targetUnitId", targetUnitId)
                .put("targetBuildingId", targetBuildingId)
                .put("queueLength", ai.commandQueue == null ? 0 : ai.commandQueue.size)
                .put("stances", stances);
    }

    Jval unitStatusesJson(Unit unit) {
        Jval statuses = Jval.newArray();
        for (mindustry.type.StatusEffect effect : Vars.content.statusEffects()) {
            if (effect != null && unit.hasEffect(effect)) {
                statuses.add(effect.name);
            }
        }
        return statuses;
    }

    String captureBuildingsNdjson() {
        StringBuilder out = new StringBuilder();
        for (Building building : Groups.build) {
            if (building == null || !building.isValid() || !buildingVisible(building)) continue;
            Jval row = buildingJson(building);
            if (building.power != null && building.power.graph != null) {
                row.put("powerNetId", building.power.graph.getID());
            }
            if (building instanceof LogicBlock.LogicBuild logic) {
                row.put("logic", logicBuildJson(logic));
            }
            if (building instanceof UnitFactory.UnitFactoryBuild factoryBuild) {
                row.put("factory", unitFactoryStatusJson(factoryBuild));
            }
            out.append(row.toString(Jval.Jformat.plain)).append('\n');
        }
        return out.toString();
    }

    String captureUnitsNdjson() {
        StringBuilder out = new StringBuilder();
        for (Unit unit : Groups.unit) {
            if (unit == null || !unit.isValid() || !unitVisible(unit)) continue;
            Jval row = Jval.newObject()
                    .put("id", unit.id)
                    .put("type", unit.type.name)
                    .put("team", unit.team.id)
                    .put("x", tileOf(unit.x))
                    .put("y", tileOf(unit.y))
                    .put("health", unit.health)
                    .put("maxHealth", unit.maxHealth)
                    .put("dead", unit.dead)
                    .put("isAI", unit.isAI())
                    .put("isPlayer", unit.isPlayer())
                    .put("flying", unit.type.flying)
                    .put("item", unit.item() == null ? "" : unit.item().name)
                    .put("itemAmount", unit.stack == null ? 0 : unit.stack.amount)
                    .put("controller", unit.controller() == null ? "" : unit.controller().getClass().getSimpleName())
                    .put("unit", unitJson(unit))
                    .put("statuses", unitStatusesJson(unit))
                    .put("payloads", payloadJson(unit));
            Jval aiJson = commandAiJson(unit);
            if (aiJson != null) row.put("commandAI", aiJson);
            out.append(row.toString(Jval.Jformat.plain)).append('\n');
        }
        return out.toString();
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
        if (controlledBuilding == null || !controlledBuilding.isValid() || controlledBuilding.dead) {
            controllingBuilding = false;
            controlledBuilding = null;
            savedBuildingController = null;
            replyError(command, "not_controlling_building", "Controlled building is no longer valid");
            return;
        }
        if (!(controlledBuilding instanceof Turret.TurretBuild turret)) {
            replyError(command, "not_controllable", "Controlled building is not a TurretBuild");
            return;
        }
        Jval target = request.get("target");
        if (target == null || !target.isObject()) {
            replyError(command, "bad_request", "Missing target");
            return;
        }
        if (target.get("unitId") != null) {
            Unit targetUnit = findUnit(target);
            if (targetUnit == null) {
                replyError(command, "unit_not_found", "Target unit not found");
                return;
            }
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
        if (target.get("buildingId") != null) {
            Building targetBuilding = findBuilding(target);
            if (targetBuilding == null) {
                replyError(command, "building_not_found", "Target building not found");
                return;
            }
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
        if (target.get("x") != null && target.get("y") != null) {
            if (!target.get("x").isNumber() || !target.get("y").isNumber()) {
                replyError(command, "bad_request", "Target x/y must be numeric");
                return;
            }
            float txTile = target.get("x").asFloat();
            float tyTile = target.get("y").asFloat();
            if (Float.isNaN(txTile) || Float.isNaN(tyTile) || Float.isInfinite(txTile) || Float.isInfinite(tyTile)) {
                replyError(command, "out_of_bounds", "Target is outside the map");
                return;
            }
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
        replyError(command, "bad_request", "Target must contain unitId, buildingId, or x/y");
    }

    Unit findUnit(Jval target) {
        if (target == null) return null;
        Jval unitId = target.get("unitId");
        if (unitId == null) unitId = target.get("id");
        if (unitId == null || !unitId.isNumber()) return null;
        int id = unitId.asInt();
        Unit unit = Groups.unit.getByID(id);
        return unit != null && unitVisible(unit) ? unit : null;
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
        if (buildingId != null && buildingId.isNumber()) {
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
        if (x != null && y != null && x.isNumber() && y.isNumber()) {
            int tx = (int) Math.floor(x.asFloat());
            int ty = (int) Math.floor(y.asFloat());
            if (!Vars.world.tiles.in(tx, ty)) return null;
            Tile tile = Vars.world.tile(tx, ty);
            Building building = tile == null ? null : tile.build;
            return building != null && buildingVisible(building) ? building : null;
        }
        return null;
    }

    Object configValue(Jval value, Building building) {
        return configValue(value, building == null ? null : building.block, building);
    }

    Object configValue(Jval value, Block targetBlock, Building building) {
        if (value == null || value.isNull()) return null;
        if (value.isString()) {
            String name = value.asString();
            // Item-selection blocks accept the item name directly even before
            // a previous item has been configured.
            boolean expectsItem = (targetBlock != null && (
                    "sorter".equals(targetBlock.name)
                            || "inverted-sorter".equals(targetBlock.name)
                            || "unloader".equals(targetBlock.name)
                            || "item-source".equals(targetBlock.name)))
                    || (building != null && building.config() instanceof Item);
            if (expectsItem) {
                Item item = Vars.content.item(name);
                if (item == null) throw new ConfigValueException("not_found", "Unknown item: " + name);
                return item;
            }
            boolean isLogic = targetBlock instanceof LogicBlock || building instanceof LogicBlock.LogicBuild;
            if (isLogic) {
                Seq<LogicBlock.LogicLink> links = building instanceof LogicBlock.LogicBuild logic
                        ? logic.relativeConnections()
                        : new Seq<>();
                return LogicBlock.compress(name, links);
            }
            return name;
        }
        if (value.isBoolean()) return value.asBool();
        if (value.isNumber()) return value.asInt();
        if (value.isObject()) {
            Jval inner = value.get("value");
            if (inner != null && (inner.isObject() || inner.isString() || inner.isBoolean() || inner.isNumber() || inner.isNull())) {
                return configValue(inner, targetBlock, building);
            }
            Jval enabled = value.get("enabled");
            if (enabled != null && enabled.isBoolean()) return enabled.asBool();
            Jval text = value.get("text");
            if (text != null && text.isString()) return text.asString();
            Jval code = value.get("code");
            if (code != null && code.isString()) {
                if (building instanceof LogicBlock.LogicBuild logic) {
                    return LogicBlock.compress(code.asString(), logic.relativeConnections());
                }
                if (targetBlock instanceof LogicBlock) {
                    return LogicBlock.compress(code.asString(), new Seq<>());
                }
                return code.asString();
            }
            Jval item = value.get("item");
            if (item != null && item.isString()) {
                Item parsed = Vars.content.item(item.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown item: " + item.asString());
                return parsed;
            }
            Jval liquid = value.get("liquid");
            if (liquid != null && liquid.isString()) {
                Liquid parsed = Vars.content.liquid(liquid.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown liquid: " + liquid.asString());
                return parsed;
            }
            Jval block = value.get("block");
            if (block != null && block.isString()) {
                Block parsed = Vars.content.block(block.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown block: " + block.asString());
                return parsed;
            }
            Jval unit = value.get("unit");
            if (unit != null && unit.isString()) {
                UnitType parsed = Vars.content.unit(unit.asString());
                if (parsed == null) throw new ConfigValueException("not_found", "Unknown unit: " + unit.asString());
                return parsed;
            }
            if (isPowerNodeLinkToggle(value, building)) {
                return Point2.pack(value.getInt("x", 0), value.getInt("y", 0));
            }
            Jval x = value.get("x");
            Jval y = value.get("y");
            if (x != null && y != null && x.isNumber() && y.isNumber()) {
                if ((building instanceof ItemBridge.ItemBridgeBuild || building instanceof MassDriver.MassDriverBuild)
                        || (targetBlock instanceof ItemBridge || targetBlock instanceof MassDriver)) {
                    if (building != null) {
                        return new Point2(x.asInt() - building.tileX(), y.asInt() - building.tileY());
                    }
                    return new Point2(x.asInt(), y.asInt());
                }
                return new Point2(x.asInt(), y.asInt());
            }
        }
        if (value.isArray() && building instanceof PowerNode.PowerNodeBuild) {
            Point2[] rel = new Point2[value.asArray().size];
            for (int i = 0; i < value.asArray().size; i++) {
                Jval entry = value.asArray().get(i);
                if (entry == null || !entry.isObject() || entry.get("x") == null || entry.get("y") == null) {
                    throw new ConfigValueException("bad_request", "PowerNode array entries must be {x,y} objects");
                }
                rel[i] = new Point2(entry.getInt("x", 0) - building.tileX(), entry.getInt("y", 0) - building.tileY());
            }
            return rel;
        }
        throw new ConfigValueException("bad_request", "Unrecognized config value");
    }

    private static boolean isPowerNodeLinkToggle(Jval value, Building building) {
        return building instanceof PowerNode.PowerNodeBuild
                && value != null && value.isObject()
                && value.get("x") != null && value.get("y") != null
                && value.get("x").isNumber() && value.get("y").isNumber();
    }

    static class ConfigValueException extends RuntimeException {
        final String code;

        ConfigValueException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    boolean configEquals(Object requested, Object applied) {
        return configEquals(requested, applied, null);
    }

    boolean configEquals(Object requested, Object applied, Building building) {
        if (building instanceof LogicBlock.LogicBuild logic) {
            if (requested instanceof String code) return code.equals(logic.code);
            if (requested instanceof byte[] a && applied instanceof byte[] b) return Arrays.equals(a, b);
        }
        if (requested instanceof byte[] a && applied instanceof byte[] b) {
            return Arrays.equals(a, b);
        }
        if (building instanceof ItemBridge.ItemBridgeBuild || building instanceof MassDriver.MassDriverBuild) {
            if (requested == null) {
                return applied instanceof Integer i ? i == -1 : applied == null;
            }
            if (requested instanceof Point2 rel && applied instanceof Point2 appliedRel) {
                return rel.x == appliedRel.x && rel.y == appliedRel.y;
            }
            if (requested instanceof Point2 rel && applied instanceof Integer packed) {
                return Point2.pack(rel.x + building.tileX(), rel.y + building.tileY()) == packed;
            }
        }
        if (building instanceof PowerNode.PowerNodeBuild && requested instanceof Point2[] reqPoints && applied instanceof Point2[] appPoints) {
            if (reqPoints.length != appPoints.length) return false;
            java.util.HashSet<Integer> expected = new java.util.HashSet<>();
            for (Point2 p : reqPoints) expected.add(Point2.pack(p.x, p.y));
            for (Point2 p : appPoints) {
                if (!expected.contains(Point2.pack(p.x, p.y))) return false;
            }
            return true;
        }
        if (requested instanceof Point2[] a && applied instanceof Point2[] b) {
            return Arrays.equals(a, b);
        }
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
            if (!row.getBool("ok", false)) {
                anyFailed = true;
                if (row.get("status") == null) row.put("status", "failed");
                continue;
            }
            Jval data = row.get("data");
            String childId = data == null ? "" : data.getString("opId", "");
            if (childId.isEmpty()) {
                // Synchronous idempotent result (e.g. alreadyPresent) is already terminal.
                row.put("status", "done");
                continue;
            }
            Op child = ops.get(childId);
            if (child == null) {
                // Child op was evicted from the bounded op table; do not stall forever.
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

    private Jval powerSummary(boolean includeBuildings) {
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
            float producedPerSecond = safeFloat(graph::getLastPowerProduced) * 60f;
            float neededPerSecond = safeFloat(graph::getLastPowerNeeded) * 60f;
            float balancePerSecond = safeFloat(graph::getPowerBalance) * 60f;
            Jval entry = Jval.newObject()
                    .put("team", team.id)
                    .put("id", graph.getID())
                    .put("produced", producedPerSecond)
                    .put("needed", neededPerSecond)
                    .put("balance", balancePerSecond)
                    .put("producedPerSecond", producedPerSecond)
                    .put("neededPerSecond", neededPerSecond)
                    .put("balancePerSecond", balancePerSecond)
                    .put("stored", stored)
                    .put("freeCapacity", freeCapacity)
                    .put("capacity", stored + freeCapacity);
            try {
                entry.put("satisfaction", graph.getSatisfaction());
            } catch (Throwable ignored) {
                entry.put("satisfaction", -1f);
            }
            int buildingCount = 0;
            if (includeBuildings) {
                Jval graphBuildings = Jval.newArray();
                for (Building member : graph.all) {
                    if (member == null || member.team != team) continue;
                    buildingCount++;
                    if (graphBuildings.asArray().size < 64) {
                        graphBuildings.add(Jval.newObject()
                                .put("id", member.id)
                                .put("block", member.block.name)
                                .put("x", tileOf(member.x))
                                .put("y", tileOf(member.y)));
                    }
                }
                entry.put("buildings", graphBuildings);
            } else {
                for (Building member : graph.all) {
                    if (member != null && member.team == team) buildingCount++;
                }
            }
            entry.put("buildingCount", buildingCount);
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
        return context("full", radius, since, includeEnemies, maxUnits, maxBytes);
    }

    Jval context(String detail, int radius, int since, boolean includeEnemies, int maxUnits, int maxBytes) {
        boolean isSummary = "summary".equals(detail);
        boolean isFull = "full".equals(detail);
        Team team = assistant != null ? assistant.team : Vars.state.rules.defaultTeam;
        Jval objectivesAll = objectivesJson();
        Jval data = Jval.newObject()
                .put("version", VERSION)
                .put("detail", detail)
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
                .put("tutorial", tutorialStage())
                .put("power", powerSummary(isFull))
                .put("eventsSince", eventSeq);
        if (isFull) {
            data.put("contentCounts", Jval.newObject()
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
                            .put("client", Vars.net.client()));
        }
        if (isSummary) {
            Jval activeObjectives = Jval.newArray();
            for (Jval obj : objectivesAll.asArray()) {
                if (!obj.getBool("completed", false) && !obj.getBool("hidden", false)) {
                    activeObjectives.add(obj);
                }
            }
            data.put("activeObjectives", activeObjectives);
        } else {
            Jval rulesObj = rulesJson();
            if (!isFull) {
                rulesObj.remove("researched");
                rulesObj.remove("objectives");
            }
            data.put("objectives", objectivesAll).put("rules", rulesObj);
        }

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

        if (!isSummary) {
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
        }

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
                    .put("maxHealth", core.maxHealth)
                    .put("itemCapacity", core.block.itemCapacity)
                    .put("unitType", ((CoreBlock) core.block).unitType.name);
            if (!isSummary) {
                Jval coreItems = Jval.newObject();
                if (core.items != null) {
                    for (Item item : Vars.content.items()) {
                        int amount = core.items.get(item);
                        if (amount > 0) coreItems.put(item.name, amount);
                    }
                }
                coreData.put("items", coreItems);
            }
            cores.add(coreData);
        }
        data.put("cores", cores);

        Jval units = Jval.newArray();
        boolean unitsTruncated = false;
        if (!isSummary) {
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
        }
        data.put("unitCount", team.data().unitCount);
        data.put("unitCap", mindustry.entities.Units.getCap(team));
        Jval unitCountsByType = Jval.newObject();
        java.util.HashSet<Integer> seenCountTypes = new java.util.HashSet<>();
        for (UnitType ut : Vars.content.units()) {
            if (!seenCountTypes.add((int) ut.id)) continue;
            int count = team.data().countType(ut);
            if (count > 0) unitCountsByType.put(ut.name, count);
        }
        data.put("unitCountsByType", unitCountsByType);

        Jval players = Jval.newArray();
        for (mindustry.gen.Player player : Groups.player) {
            if (player == null) continue;
            Unit pUnit = player.unit();
            if (player.team() != team && (pUnit == null || !unitVisible(pUnit))) continue;
            players.add(Jval.newObject()
                    .put("name", player.name() == null ? "" : player.name())
                    .put("team", player.team().id)
                    .put("dead", player.dead())
                    .put("unitId", pUnit == null ? -1 : pUnit.id)
                    .put("unitType", pUnit == null ? "" : pUnit.type.name)
                    .put("x", tileOf(player.x))
                    .put("y", tileOf(player.y)));
        }
        data.put("players", players);

        Jval enemyCores = Jval.newArray();
        for (mindustry.game.Teams.TeamData teamData : Vars.state.teams.active) {
            if (teamData == null || teamData.team == team || teamData.team == Team.derelict) continue;
            for (CoreBuild enemyCore : teamData.cores) {
                if (enemyCore == null || !enemyCore.isValid() || !buildingVisible(enemyCore)) continue;
                enemyCores.add(Jval.newObject()
                        .put("id", enemyCore.id)
                        .put("team", enemyCore.team.id)
                        .put("teamName", enemyCore.team.name)
                        .put("block", enemyCore.block.name)
                        .put("x", tileOf(enemyCore.x))
                        .put("y", tileOf(enemyCore.y))
                        .put("tileX", enemyCore.tile.x)
                        .put("tileY", enemyCore.tile.y)
                        .put("health", enemyCore.health)
                        .put("maxHealth", enemyCore.maxHealth));
            }
        }
        data.put("enemyCores", enemyCores);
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
                if (distance < nearestThreatDistance) {
                    nearestThreatDistance = distance;
                    nearestThreat = entry;
                }
                if (!isSummary) {
                    if (threatCount < 16) {
                        threats.add(entry);
                        threatCount++;
                    } else {
                        threatsTruncated = true;
                    }
                }
            }
        }
        if (!isSummary) {
            data.put("threats", threats).put("threatsTruncated", threatsTruncated);
        }
        data.put("enemyCount", Vars.state.enemies);
        if (nearestThreat != null) {
            data.put("nearestThreat", nearestThreat).put("nearestThreatDistance", tileOf((float) nearestThreatDistance));
        }
        int bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
        if (maxBytes > 0) {
            Jval powerArr = data.get("power");
            if (bytes > maxBytes && powerArr != null && powerArr.isArray()) {
                for (Jval graph : powerArr.asArray()) {
                    if (graph.get("buildings") != null) {
                        graph.remove("buildings");
                    }
                }
                bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
            }
            Jval rulesVal = data.get("rules");
            if (bytes > maxBytes && rulesVal != null && rulesVal.isObject() && rulesVal.get("researched") != null) {
                rulesVal.remove("researched");
                bytes = data.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8).length;
            }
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
            if (!isSummary) data.put("threatsTruncated", threatsTruncated);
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
            if (command.task != null) {
                if (command.taskFailure != null) {
                    command.taskFailure.accept(code, message);
                }
                continue;
            }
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
        replyError(command, code, message, null, null, null);
    }

    void replyError(Command command, String code, String message, String placeReason) {
        replyError(command, code, message, placeReason, null, null);
    }

    void replyError(Command command, String code, String message, String placeReason, Jval placeDetail) {
        replyError(command, code, message, placeReason, placeDetail, null);
    }

    void replyErrorWithDetail(Command command, String code, String message, Jval detail) {
        replyError(command, code, message, null, null, detail);
    }

    void replyError(Command command, String code, String message, String placeReason, Jval placeDetail, Jval detail) {
        Jval error = ErrorCatalog.build(code, message);
        if (placeReason != null) error.put("placeReason", placeReason);
        if (placeDetail != null) error.put("placeDetail", placeDetail);
        if (detail != null) error.put("detail", detail);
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
            flowIn = new long[FLOW_BUCKETS][count];
            flowOut = new long[FLOW_BUCKETS][count];
            for (int i = 0; i < count; i++) flowLastAmounts[i] = assistant.team.items().get(Vars.content.item(i));
            flowLastTick = (long) Vars.state.tick;
            flowObservedBuckets = 0;
            return;
        }
        long now = (long) Vars.state.tick;
        long elapsed = now - flowLastTick;
        if (elapsed >= 60) {
            long steps = elapsed / 60;
            if (steps >= FLOW_WINDOW) {
                for (int i = 0; i < FLOW_BUCKETS; i++) {
                    Arrays.fill(flowIn[i], 0L);
                    Arrays.fill(flowOut[i], 0L);
                }
                flowBucket = 0;
                flowObservedBuckets = 0;
                flowLastTick = now;
            } else {
                for (int step = 0; step < (int) steps; step++) {
                    flowBucket = (flowBucket + 1) % FLOW_BUCKETS;
                    Arrays.fill(flowIn[flowBucket], 0L);
                    Arrays.fill(flowOut[flowBucket], 0L);
                }
                flowObservedBuckets = Math.min(FLOW_WINDOW, flowObservedBuckets + (int) steps);
                flowLastTick += steps * 60;
            }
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
                        for (int i = 0; i < BUILDING_FLOW_BUCKETS; i++) {
                            Arrays.fill(flow.itemIn[i], 0L);
                            Arrays.fill(flow.itemOut[i], 0L);
                        }
                        Arrays.fill(flow.inserted, 0L);
                        Arrays.fill(flow.delivered, 0L);
                        flow.bucket = 0;
                        flow.observedBuckets = 0;
                        flow.lastTick = now;
                    } else {
                        for (int step = 0; step < (int) steps; step++) {
                            flow.bucket = (flow.bucket + 1) % BUILDING_FLOW_BUCKETS;
                            Arrays.fill(flow.itemIn[flow.bucket], 0L);
                            Arrays.fill(flow.itemOut[flow.bucket], 0L);
                            flow.inserted[flow.bucket] = 0L;
                            flow.delivered[flow.bucket] = 0L;
                        }
                        flow.observedBuckets = Math.min(BUILDING_FLOW_WINDOW, flow.observedBuckets + (int) steps);
                        flow.lastTick += steps * 60;
                    }
                }
                sampleBuildingFlow(flow, building);
            }
        }
    }

    private void initializeBuildingFlow(BuildingFlow flow, Building building, long now) {
        int count = Vars.content.items().size;
        flow.lastItems = new long[count];
        flow.itemIn = new long[BUILDING_FLOW_BUCKETS][count];
        flow.itemOut = new long[BUILDING_FLOW_BUCKETS][count];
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
                float headY = len > 0 && belt.ys != null && belt.ys.length >= len ? belt.ys[len - 1] : -1f;
                float tailY = len > 0 && belt.ys != null && belt.ys.length >= 1 ? belt.ys[0] : -1f;
                if (len > flow.previousQueueLength) {
                    flow.inserted[flow.bucket] += len - flow.previousQueueLength;
                } else if (len < flow.previousQueueLength) {
                    flow.delivered[flow.bucket] += flow.previousQueueLength - len;
                } else if (len > 0) {
                    Item previousHead = flow.previousQueue[flow.previousQueueLength - 1];
                    Item currentHead = belt.ids[len - 1];
                    if (previousHead != currentHead || (flow.previousHeadY >= 0f && headY < flow.previousHeadY - 0.05f)) {
                        flow.delivered[flow.bucket]++;
                    }
                    Item previousTail = flow.previousQueue[0];
                    Item currentTail = belt.ids[0];
                    if (previousTail != currentTail || (flow.previousTailY >= 0f && tailY < flow.previousTailY - 0.05f)) {
                        flow.inserted[flow.bucket]++;
                    }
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
        flow.previousHeadY = len > 0 && belt.ys != null && belt.ys.length >= len ? belt.ys[len - 1] : -1f;
        flow.previousTailY = len > 0 && belt.ys != null && belt.ys.length >= 1 ? belt.ys[0] : -1f;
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

    private long sumBuildingBuckets(long[][] values, int item, int available, int currentBucket) {
        if (available <= 0) {
            return values[currentBucket][item];
        }
        long total = 0L;
        for (int k = 0; k < available; k++) {
            total += values[(currentBucket - 1 - k + BUILDING_FLOW_BUCKETS) % BUILDING_FLOW_BUCKETS][item];
        }
        return total;
    }

    private long sumBuildingScalar(long[] values, int available, int currentBucket) {
        if (available <= 0) {
            return values[currentBucket];
        }
        long total = 0L;
        for (int k = 0; k < available; k++) {
            total += values[(currentBucket - 1 - k + BUILDING_FLOW_BUCKETS) % BUILDING_FLOW_BUCKETS];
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
                long in = sumBuildingBuckets(flow.itemIn, i, available, flow.bucket);
                long out = sumBuildingBuckets(flow.itemOut, i, available, flow.bucket);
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
            long inserted = sumBuildingScalar(flow.inserted, available, flow.bucket);
            long delivered = sumBuildingScalar(flow.delivered, available, flow.bucket);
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
            Jval incoming = Jval.newArray();
            Jval incomingTiles = Jval.newArray();
            for (int i = 0; i < bridge.incoming.size; i++) {
                int packed = bridge.incoming.items[i];
                incoming.add(packed);
                if (packed != -1) {
                    Point2 unpacked = Point2.unpack(packed);
                    incomingTiles.add(Jval.newObject().put("x", unpacked.x).put("y", unpacked.y));
                }
            }
            Jval bridgeJson = Jval.newObject()
                    .put("link", bridge.link)
                    .put("incoming", incoming)
                    .put("incomingTiles", incomingTiles)
                    .put("transportTime", building.block instanceof ItemBridge itemBridge ? itemBridge.transportTime : 0f)
                    .put("transportCounter", bridge.transportCounter)
                    .put("warmup", bridge.warmup)
                    .put("moved", bridge.moved)
                    .put("wasMoved", bridge.wasMoved);
            if (bridge.link != -1) {
                Point2 linkPos = Point2.unpack(bridge.link);
                bridgeJson.put("linkTile", Jval.newObject().put("x", linkPos.x).put("y", linkPos.y));
            } else {
                bridgeJson.put("linkTile", Jval.NULL);
            }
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
        if (available <= 0) {
            for (int i = 0; i < count; i++) {
                in[i] += flowIn[flowBucket][i];
                out[i] += flowOut[flowBucket][i];
            }
        } else {
            for (int k = 0; k < available; k++) {
                int idx = (flowBucket - 1 - k + FLOW_BUCKETS) % FLOW_BUCKETS;
                for (int i = 0; i < count; i++) {
                    in[i] += flowIn[idx][i];
                    out[i] += flowOut[idx][i];
                }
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

    void refreshMapSnapshotIfStale(long minTicks) {
        long tick = (long) Vars.state.tick;
        if (mapRevision == 0 || tick - lastMapCaptureTick >= minTicks) {
            captureMapSnapshot(tick);
        }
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
        short[] rotations = new short[cells];
        Arrays.fill(rotations, (short) -1);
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
                // raw-v2 / raw-v3: preserve the game's floor/overlay/block/build model.
                // Undiscovered tiles are all zero (rotation=-1). Discovered-but-currently-hidden
                // tiles expose only the discovered flag, never terrain/layers.
                int flagBits = 32;
                if (visible) {
                    floors[index] = (short) tile.floor().id;
                    overlays[index] = (short) tile.overlay().id;
                    blocks[index] = (short) tile.block().id;
                    teams[index] = (short) tile.team().id;
                    if (tile.build != null) {
                        rotations[index] = (short) Math.floorMod(tile.build.rotation, 4);
                    }
                    if (tile.solid()) flagBits |= 1;
                    if (tile.passable()) flagBits |= 2;
                    if (tile.synthetic()) flagBits |= 4;
                    if (tile.breakable()) flagBits |= 8;
                    if (tile.build instanceof ConstructBlock.ConstructBuild construction
                            && construction.current != null) {
                        constructionTargets[index] = (short) construction.current.id;
                        flagBits |= 16;
                    }
                    solids[index] = (short) (tile.solid() ? 1 : 0);
                }
                flags[index] = (short) flagBits;
            }
        }
        long revision = ++mapRevision;
        MapSnapshot snapshot = new MapSnapshot(revision, width, height, fogActive(), blocks, teams, drops, solids,
                floors, overlays, rotations, flags, constructionTargets);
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
            server.setExecutor(HttpServer.newDaemonExecutor("mindustry-agent-data"));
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
            server.setExecutor(HttpServer.newDaemonExecutor("mindustry-agent-session"));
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
        if (!startSessionServer()) {
            sessionPort = previousPort;
            sessionBind = previousBind;
            startSessionServer();
            return false;
        }
        if (Core.settings != null) {
            Core.settings.put(SESSION_PORT_SETTING, port);
            Core.settings.put(SESSION_LAN_SETTING, lan);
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

    /** Build the category contents directly; the settings dialog already provides the scroll pane and menu. */

    private void startSocket() {
        Thread thread = new Thread(() -> {
            try (ServerSocket server = new ServerSocket()) {
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 50);
                writeDiscovery();
                while (true) {
                    Socket socket = server.accept();
                    if (!rawSocketPermits.tryAcquire()) {
                        try {
                            socket.close();
                        } catch (IOException ignored) {
                        }
                        continue;
                    }
                    try {
                        socket.setSoTimeout(RAW_LINE_TIMEOUT_MS);
                    } catch (IOException ignored) {
                    }
                    try {
                        Thread client = new Thread(() -> clientLoop(socket), "mindustry-agent-client");
                        client.setDaemon(true);
                        client.start();
                    } catch (Throwable error) {
                        rawSocketPermits.release();
                        try {
                            socket.close();
                        } catch (IOException ignored) {
                        }
                        Log.err("[mindustry-agent] failed to start client thread", error);
                    }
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
        if (exchange != null) {
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (host != null) {
                String trimmed = host.trim();
                List<String> allowed = new ArrayList<>();
                allowed.add("127.0.0.1:" + sessionPort);
                allowed.add("localhost:" + sessionPort);
                allowed.add("[::1]:" + sessionPort);
                if ("0.0.0.0".equals(sessionBind)) {
                    for (String url : lanSessionUrls()) {
                        if (url.startsWith("http://")) {
                            allowed.add(url.substring("http://".length()));
                        }
                    }
                } else if (sessionBind != null && !sessionBind.isEmpty()) {
                    allowed.add(sessionBind + ":" + sessionPort);
                }
                for (String entry : allowed) {
                    if (trimmed.equalsIgnoreCase(entry)) {
                        return "http://" + entry + "/data";
                    }
                }
            }
        }
        return sessionApi.preferredSessionUrl() + "/data";
    }

    private static boolean isSymbolicLink(File file) {
        try {
            Class<?> filesClass = Class.forName("java.nio.file.Files");
            Class<?> pathClass = Class.forName("java.nio.file.Path");
            Object path = File.class.getMethod("toPath").invoke(file);
            Object result = filesClass.getMethod("isSymbolicLink", pathClass).invoke(null, path);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean atomicReplace(File source, File target) {
        try {
            Class<?> filesClass = Class.forName("java.nio.file.Files");
            Class<?> pathClass = Class.forName("java.nio.file.Path");
            Class<?> copyOptionClass = Class.forName("java.nio.file.CopyOption");
            Class<? extends Enum> standardOpt = (Class<? extends Enum>) Class.forName("java.nio.file.StandardCopyOption");
            Object options = java.lang.reflect.Array.newInstance(copyOptionClass, 2);
            java.lang.reflect.Array.set(options, 0, Enum.valueOf(standardOpt, "REPLACE_EXISTING"));
            java.lang.reflect.Array.set(options, 1, Enum.valueOf(standardOpt, "ATOMIC_MOVE"));
            Object srcPath = File.class.getMethod("toPath").invoke(source);
            Object dstPath = File.class.getMethod("toPath").invoke(target);
            filesClass.getMethod("move", pathClass, pathClass, options.getClass()).invoke(null, srcPath, dstPath, options);
            return true;
        } catch (Throwable ignored) {
            return source.renameTo(target);
        }
    }

    private static void setOwnerOnlyPermissions(File file, boolean directory) {
        try {
            file.setReadable(false, false);
            file.setWritable(false, false);
            if (directory) file.setExecutable(false, false);
            file.setReadable(true, true);
            file.setWritable(true, true);
            if (directory) file.setExecutable(true, true);
        } catch (Throwable ignored) {
        }
    }

    private void registerDiscoveryShutdownHook(File file) {
        activeDiscoveryFile = file;
        if (shutdownHookRegistered) return;
        synchronized (this) {
            if (shutdownHookRegistered) return;
            shutdownHookRegistered = true;
            try {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    File current = activeDiscoveryFile;
                    if (current != null && current.exists() && !isSymbolicLink(current)) {
                        current.delete();
                    }
                }, "mindustry-agent-cleanup"));
            } catch (Throwable ignored) {
            }
        }
    }

    void writeDiscovery() {
        try {
            DataTokenState data = currentDataToken();
            String json = Jval.newObject()
                    .put("port", PORT)
                    .put("token", token)
                    .put("protocol", PROTOCOL_VERSION)
                    .put("version", VERSION)
                    .put("requireAuth", requireAuth)
                    .put("dataPort", DATA_PORT)
                    .put("dataToken", data.token)
                    .put("dataTokenExpires", data.expires)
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
            String overridePath = System.getenv("PROBE_DISCOVERY");
            File file = (overridePath != null && !overridePath.trim().isEmpty())
                    ? new File(overridePath.trim())
                    : new File(new File(System.getProperty("java.io.tmpdir"), "mindustry-agent-probe"), "bridge-info.json");
            File directory = file.getParentFile();
            if (directory != null) {
                if (directory.exists() && isSymbolicLink(directory)) {
                    throw new IOException("refusing symlink discovery directory: " + directory);
                }
                if (!directory.exists() && !directory.mkdirs()) {
                    throw new IOException("cannot create discovery directory: " + directory);
                }
                setOwnerOnlyPermissions(directory, true);
            }
            if (file.exists() && isSymbolicLink(file)) {
                throw new IOException("refusing symlink discovery file: " + file);
            }
            File temp = File.createTempFile("bridge-info-", ".tmp", directory);
            boolean moved = false;
            try {
                setOwnerOnlyPermissions(temp, false);
                try (FileOutputStream output = new FileOutputStream(temp)) {
                    output.write(json.getBytes(StandardCharsets.UTF_8));
                }
                if (!atomicReplace(temp, file)) {
                    throw new IOException("failed to replace discovery file: " + file);
                }
                moved = true;
                setOwnerOnlyPermissions(file, false);
            } finally {
                if (!moved) temp.delete();
            }
            registerDiscoveryShutdownHook(file);
            Log.info("[mindustry-agent] discovery written: " + file);
        } catch (IOException error) {
            Log.err("[mindustry-agent] failed to write discovery file", error);
        }
    }

    private static final int MAX_RAW_LINE_BYTES = 1024 * 1024;

    private String readBoundedLine(InputStream input) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        long idleStarted = System.currentTimeMillis();
        int value;
        while (true) {
            try {
                value = input.read();
            } catch (SocketTimeoutException error) {
                if (buffer.size() > 0) throw error;
                if (rawSocketIdleTimeoutMs > 0 && System.currentTimeMillis() - idleStarted >= rawSocketIdleTimeoutMs) {
                    throw new IdleTimeoutException();
                }
                continue;
            }
            if (value == -1) break;
            if (value == '\n') break;
            if (value != '\r') buffer.write(value);
            if (buffer.size() > MAX_RAW_LINE_BYTES) {
                throw new LineTooLongException();
            }
        }
        if (value == -1 && buffer.size() == 0) return null;
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class LineTooLongException extends IOException {
        LineTooLongException() {
            super("line too long");
        }
    }

    private static final class IdleTimeoutException extends IOException {
        IdleTimeoutException() {
            super("idle timeout");
        }
    }

    private void clientLoop(Socket socket) {
        try (Socket s = socket;
             InputStream in = new java.io.BufferedInputStream(s.getInputStream());
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (true) {
                try {
                    line = readBoundedLine(in);
                } catch (IdleTimeoutException error) {
                    break;
                } catch (LineTooLongException error) {
                    synchronized (out) {
                        out.write(Jval.newObject()
                                .put("ok", false)
                                .put("error", Jval.newObject().put("code", "line_too_long").put("message", "request line exceeds 1 MiB"))
                                .toString(Jval.Jformat.plain));
                        out.newLine();
                        out.flush();
                    }
                    break;
                }
                if (line == null) break;
                if (line.trim().isEmpty()) continue;
                Jval parsed;
                try {
                    parsed = Jval.read(line);
                } catch (Throwable error) {
                    // Reject and close immediately on non-JSON input to block
                    // cross-protocol browser HTTP-to-TCP CSRF requests.
                    synchronized (out) {
                        out.write(Jval.newObject()
                                .put("ok", false)
                                .put("error", Jval.newObject().put("code", "bad_json").put("message", error.toString()))
                                .toString(Jval.Jformat.plain));
                        out.newLine();
                        out.flush();
                    }
                    break;
                }
                if (parsed == null || !parsed.isObject()) {
                    synchronized (out) {
                        out.write(Jval.newObject()
                                .put("ok", false)
                                .put("error", Jval.newObject().put("code", "bad_json").put("message", "request must be a JSON object"))
                                .toString(Jval.Jformat.plain));
                        out.newLine();
                        out.flush();
                    }
                    break;
                }
                String rawOp = parsed.getString("op", "");
                if ("mcp_meta".equals(rawOp) || "mcp_call".equals(rawOp)
                        || "mcp_read_resource".equals(rawOp) || "mcp_get_prompt".equals(rawOp)) {
                    Jval resp = handleRawMcpOp(parsed, rawOp);
                    synchronized (out) {
                        out.write(resp.toString(Jval.Jformat.plain));
                        out.newLine();
                        out.flush();
                    }
                    continue;
                }
                queue.add(new Command(parsed, out));
            }
        } catch (IOException error) {
            Log.err("[mindustry-agent] client failed", error);
        } finally {
            rawSocketPermits.release();
        }
    }

    static final class Command {
        final Jval request;
        final BufferedWriter out;
        final Consumer<Jval> sink;
        final Runnable task;
        final BiConsumer<String, String> taskFailure;
        volatile boolean started;
        volatile boolean cancelled;

        Command(Jval request, BufferedWriter out) {
            this.request = request;
            this.out = out;
            this.sink = null;
            this.task = null;
            this.taskFailure = null;
        }

        Command(Jval request, Consumer<Jval> sink) {
            this.request = request;
            this.out = null;
            this.sink = sink;
            this.task = null;
            this.taskFailure = null;
        }

        Command(Runnable task, BiConsumer<String, String> taskFailure) {
            this.request = null;
            this.out = null;
            this.sink = null;
            this.task = task;
            this.taskFailure = taskFailure;
        }

        void send(Jval response) {
            if (sink != null) {
                sink.accept(response);
                return;
            }
            if (out == null) return;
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

    static final class GameTaskException extends Exception {
        final String code;
        GameTaskException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static final class OpCapacityException extends RuntimeException {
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
        final String fingerprint;
        CachedResponse(int status, String body, String fingerprint) {
            this.status = status;
            this.body = body;
            this.fingerprint = fingerprint;
        }
    }

    static final class Op {
        String id;
        String kind;
        String status;
        float progress;
        float arriveRadius;
        float startDistance;
        Vec2 moveTarget;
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
        int attackDurationTicks;
        double attackInRangeStartTick = -1;

        Jval toJson() {
            Jval json = Jval.newObject()
                    .put("opId", id)
                    .put("kind", kind)
                    .put("async", true)
                    .put("status", status)
                    .put("progress", progress);
            if (data != null) json.put("data", data);
            return json;
        }
    }

    private Jval handleRawMcpOp(Jval parsed, String rawOp) {
        Jval id = parsed.get("id") == null ? Jval.valueOf(0) : parsed.get("id");
        if (requireAuth && !HttpResponses.constantTimeEquals(token, parsed.getString("token", ""))) {
            return Jval.newObject().put("id", id).put("ok", false)
                    .put("error", ErrorCatalog.build("unauthorized", "Missing or invalid probe token"));
        }
        if ("mcp_meta".equals(rawOp)) {
            return Jval.newObject().put("id", id).put("ok", true).put("data", sessionApi.mcpMetaJson());
        }
        if ("mcp_read_resource".equals(rawOp)) {
            String uri = parsed.getString("uri", "");
            Jval content = sessionApi.readMcpResource(uri);
            if (content == null) {
                return Jval.newObject().put("id", id).put("ok", false)
                        .put("error", ErrorCatalog.build("not_found", "Unknown resource: " + uri));
            }
            return Jval.newObject().put("id", id).put("ok", true)
                    .put("data", Jval.newObject().put("contents", Jval.newArray().add(content)));
        }
        if ("mcp_get_prompt".equals(rawOp)) {
            String name = parsed.getString("name", "");
            Jval prompt = sessionApi.getMcpPrompt(name);
            if (prompt == null) {
                return Jval.newObject().put("id", id).put("ok", false)
                        .put("error", ErrorCatalog.build("not_found", "Unknown prompt: " + name));
            }
            return Jval.newObject().put("id", id).put("ok", true).put("data", prompt);
        }
        // mcp_call runs on the socket client thread so it never deadlocks the game thread.
        String toolName = parsed.getString("name", "");
        Jval arguments = parsed.get("arguments");
        if (requireWriter && !OpRegistry.isReadOnly(toolName)) {
            String supplied = parsed.getString("writerToken", "");
            if (writerToken.isEmpty() || !HttpResponses.constantTimeEquals(writerToken, supplied)
                    || System.currentTimeMillis() >= writerExpires) {
                return Jval.newObject().put("id", id).put("ok", false)
                        .put("error", ErrorCatalog.build("writer_required", "A writer lease is required for this operation"));
            }
        }
        Jval result = sessionApi.executeMcpToolCall(toolName, arguments, "raw-socket");
        return Jval.newObject().put("id", id).put("ok", true).put("data", result);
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
        volatile Building repairTarget;
        Vec2 pathTarget;
        List<Vec2> path = Collections.emptyList();
        int pathIndex;
        double lastPathTick = -100;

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

            if (repairTarget != null) {
                if (!repairTarget.isValid() || repairTarget.health <= 0f || repairTarget.health >= repairTarget.maxHealth) {
                    repairTarget = null;
                    unit.controlWeapons(false);
                    unit.isShooting = false;
                } else {
                    float range = healRange(unit);
                    if (unit.within(repairTarget, range)) {
                        unit.aim(repairTarget);
                        unit.controlWeapons(true);
                        unit.isShooting = true;
                    } else {
                        unit.controlWeapons(false);
                        unit.isShooting = false;
                    }
                    clearPath();
                    unit.moveAt(new Vec2());
                    unit.vel.setZero();
                    return;
                }
            }

            if (followTarget != null) {
                if (followTarget.dead || !followTarget.isValid() || followTarget.health <= 0) {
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
                if (attackEntity instanceof Unit targetUnit && (targetUnit.dead || !targetUnit.isValid() || targetUnit.health <= 0)) {
                    attackEntity = null;
                    attackPosition = null;
                    unit.controlWeapons(false);
                    unit.isShooting = false;
                } else if (attackEntity instanceof Building targetBuilding && (!targetBuilding.isValid() || targetBuilding.health <= 0)) {
                    attackEntity = null;
                    attackPosition = null;
                    unit.controlWeapons(false);
                    unit.isShooting = false;
                } else {
                    if (attackEntity != null) {
                        attackPosition.set(attackEntity.getX(), attackEntity.getY());
                    }
                    float range = 0f;
                    for (var weapon : unit.type.weapons) {
                        range = Math.max(range, weapon.range());
                    }
                    float distance = (float) Math.hypot(attackPosition.x - unit.x, attackPosition.y - unit.y);
                    boolean inRange = distance <= range;
                    unit.aim(attackPosition.x, attackPosition.y);
                    unit.controlWeapons(inRange);
                    unit.isShooting = inRange;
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
            boolean needRepath = pathTarget == null
                    || (Math.hypot(pathTarget.x - destination.x, pathTarget.y - destination.y) > 4f
                    && Vars.state.tick - lastPathTick >= 10);
            if (needRepath) {
                pathTarget = new Vec2(destination);
                lastPathTick = Vars.state.tick;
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
            int startX = Math.max(0, Math.min(width - 1, World.toTile(unit.x)));
            int startY = Math.max(0, Math.min(height - 1, World.toTile(unit.y)));
            int goalX = Math.max(0, Math.min(width - 1, World.toTile(destination.x)));
            int goalY = Math.max(0, Math.min(height - 1, World.toTile(destination.y)));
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
            int expanded = 0;
            final int maxExpanded = 16384;
            while (!queue.isEmpty() && !found && expanded < maxExpanded) {
                int current = queue.poll();
                expanded++;
                int cx = current % width;
                int cy = current / width;
                for (int i = 0; i < offsetsX.length; i++) {
                    int nx = cx + offsetsX[i];
                    int ny = cy + offsetsY[i];
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int next = ny * width + nx;
                    if (visited[next]) continue;
                    if (next != goal) {
                        if (!unit.canPass(nx, ny)) continue;
                    }
                    if (offsetsX[i] != 0 && offsetsY[i] != 0) {
                        if (!unit.canPass(cx + offsetsX[i], cy) || !unit.canPass(cx, cy + offsetsY[i])) continue;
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
                result.add(new Vec2(x * 8f, y * 8f));
                current = previous[current];
            }
            java.util.Collections.reverse(result);
            return result;
        }

        @Override
        public void removed(Unit unit) {
            if (this.unit != unit) return;
            this.unit = null;
            this.target = null;
            this.attackEntity = null;
            this.attackPosition = null;
            this.followTarget = null;
            this.repairTarget = null;
        }
    }
}
