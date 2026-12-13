package dev.felle.optimizations.diag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot, opt-in automated in-world benchmark runner for unattended Lunar Client testing.
 *
 * <p>Completely inactive during normal gameplay: {@link #installIfRequested(Path)} checks once for
 * {@code config/fellesopt-autobench-oneshot.json} and returns immediately without registering any listener
 * when absent. When present, it deletes the trigger file immediately on read, creates a disposable Overworld
 * (or joins {@code serverAddress} for dedicated multiplayer benchmarks), runs a deterministic flight/spin/weather
 * recording with {@link GameplayRecorder}, restores user options, and exits cleanly.
 *
 * <p>It drives only the world it asked for. A trigger older than {@link #TRIGGER_LIFETIME_MS} is discarded, and a
 * failed connection or any other world disarms it, so it can never send commands to a server the player joins.
 */
public final class AutoBenchRunner {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptAutoBench");
    private static final String TRIGGER_FILE = "fellesopt-autobench-oneshot.json";
    private static final long TRIGGER_LIFETIME_MS = 10 * 60_000L;
    private static final int WORLD_TIMEOUT_TICKS = 20 * 90;

    private enum Stage { WAIT_TITLE, WAIT_WORLD, SETUP, RECORDING, SHUTDOWN, DONE }

    private final String scenario;
    private FlightFloor marker;
    private int flightTicks;
    private final int durationSec;
    private final int fpsCap; // 0 = preserve user setting
    private final double flySpeedBps;
    private final float yawSpinDps;
    private final float pitchDeg;
    private final boolean rain;
    private final long seed;
    private final int renderDistance; // 0 = preserve user setting
    private final int simDistance; // 0 = preserve user setting
    private final int warmupTicks;
    private final String serverAddress; // null = singleplayer disposable world
    private final List<String> setupCommands;
    private final boolean recordJfr;
    private final Path jfrOutputPath;
    private Recording jfrRecording;

    private Stage stage = Stage.WAIT_TITLE;
    private int waitTicks;
    private int origFpsLimit = -1;
    private boolean origVsync;
    private boolean origPauseOnLostFocus;
    private int origRenderDistance;
    private int origSimDistance;
    private boolean optionsSaved;
    private int ticksWithoutWorld;
    private double flightX = 0.5;
    private float currentYaw = -90.0f;
    private String worldFolder;

    private AutoBenchRunner(
        String scenario, int durationSec, int fpsCap, double flySpeedBps, float yawSpinDps, float pitchDeg,
        boolean rain, long seed, int renderDistance, int simDistance, int warmupTicks,
        String serverAddress, List<String> setupCommands, boolean recordJfr, Path jfrOutputPath
    ) {
        this.scenario = scenario;
        this.durationSec = Math.max(5, durationSec);
        this.fpsCap = fpsCap;
        this.flySpeedBps = Math.max(0.0, flySpeedBps);
        this.yawSpinDps = yawSpinDps;
        this.pitchDeg = pitchDeg;
        this.rain = rain;
        this.seed = seed;
        this.renderDistance = renderDistance;
        this.simDistance = simDistance;
        this.warmupTicks = Math.max(20, warmupTicks);
        this.serverAddress = (serverAddress != null && !serverAddress.isBlank()) ? serverAddress.trim() : null;
        this.setupCommands = setupCommands;
        this.recordJfr = recordJfr;
        this.jfrOutputPath = jfrOutputPath;
    }

    public static void installIfRequested(Path configDir) {
        Path trigger = configDir.resolve(TRIGGER_FILE);
        if (!Files.exists(trigger)) {
            return;
        }
        try {
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(trigger).toMillis();
            String raw = Files.readString(trigger, StandardCharsets.UTF_8);
            Files.deleteIfExists(trigger);
            if (age < 0 || age > TRIGGER_LIFETIME_MS) {
                LOG.warn("AutoBench trigger is {} minutes old (a benchmark that never launched); ignored", age / 60_000L);
                return;
            }
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            String scenario = obj.has("scenario") ? obj.get("scenario").getAsString() : "explore";
            if (!scenario.matches("[A-Za-z0-9._-]{1,120}")) throw new IllegalArgumentException("Invalid scenario name");
            int durationSec = obj.has("durationSec") ? obj.get("durationSec").getAsInt() : 30;
            int fpsCap = obj.has("fpsCap") ? obj.get("fpsCap").getAsInt() : 0;
            double flySpeed = obj.has("flySpeed") ? obj.get("flySpeed").getAsDouble() : 36.0;
            float yawSpinDps = obj.has("yawSpinDps") ? obj.get("yawSpinDps").getAsFloat() : 0.0f;
            float pitchDeg = obj.has("pitchDeg") ? obj.get("pitchDeg").getAsFloat() : 12.0f;
            boolean rain = obj.has("rain") && obj.get("rain").getAsBoolean();
            long seed = obj.has("seed") ? obj.get("seed").getAsLong() : 20261207L;
            int rd = obj.has("renderDistance") ? obj.get("renderDistance").getAsInt() : 0;
            int sd = obj.has("simDistance") ? obj.get("simDistance").getAsInt() : 0;
            int warmupTicks = obj.has("warmupTicks") ? obj.get("warmupTicks").getAsInt() : 80;
            String serverAddress = obj.has("serverAddress") && !obj.get("serverAddress").isJsonNull()
                ? obj.get("serverAddress").getAsString() : null;
            if (!localTarget(serverAddress)) throw new IllegalArgumentException("Only a loopback server is supported");
            List<String> setupCommands = null;
            if (obj.has("setupCommands") && obj.get("setupCommands").isJsonArray()) {
                setupCommands = new ArrayList<>();
                JsonArray arr = obj.getAsJsonArray("setupCommands");
                for (JsonElement el : arr) {
                    if (el.isJsonPrimitive()) setupCommands.add(el.getAsString());
                }
            }
            boolean jfr = obj.has("jfr") && obj.get("jfr").getAsBoolean();
            // A/B switch for counterbalanced runs; it lasts only for this benchmark session and no config is edited.
            if (obj.has("disableShadowInstancing") && obj.get("disableShadowInstancing").getAsBoolean()) {
                System.setProperty("fellesopt.disableShadowInstancing", "true");
            }
            if (obj.has("disableReflectionInstancing") && obj.get("disableReflectionInstancing").getAsBoolean()) {
                System.setProperty("fellesopt.disableReflectionInstancing", "true");
            }
            if (obj.has("freshShadowStates") && obj.get("freshShadowStates").getAsBoolean()) {
                System.setProperty("fellesvisuals.sunShadows.freshStates", "true");
            }
            Path jfrOut = configDir.getParent().resolve("fellesoptimizations").resolve("autobench-" + scenario + ".jfr");
            AutoBenchRunner runner = new AutoBenchRunner(
                scenario, durationSec, fpsCap, flySpeed, yawSpinDps, pitchDeg,
                rain, seed, rd, sd, warmupTicks, serverAddress, setupCommands, jfr, jfrOut
            );
            if (obj.has("markerFloor") && obj.get("markerFloor").getAsBoolean()) {
                if (serverAddress == null || !scenario.matches("targetlab-server-[a-zA-Z0-9_-]+")
                        || durationSec != 35 || flySpeed != 32 || pitchDeg != 90 || yawSpinDps != 0) {
                    throw new IllegalArgumentException("Expected a loopback marker flight");
                }
                runner.marker = new FlightFloor(serverAddress, jfrOut.resolveSibling("flight-" + scenario + ".csv"));
            }
            LOG.info("AutoBench armed (one-shot consumed): scenario={} duration={}s fpsCap={} flySpeed={}b/s yawSpin={}dps rain={} server={}",
                scenario, durationSec, fpsCap, flySpeed, yawSpinDps, rain, serverAddress == null ? "singleplayer" : serverAddress);
            ClientTickEvents.END_CLIENT_TICK.register(runner::tick);
        } catch (Throwable t) {
            LOG.error("AutoBench trigger failed to parse; aborting automation cleanly", t);
        }
    }

    private void tick(Minecraft client) {
        if (stage == Stage.DONE) return;
        client.getFramerateLimitTracker().onInputReceived();
        if (stage == Stage.WAIT_WORLD || stage == Stage.SETUP || stage == Stage.RECORDING) {
            boolean inWorld = client.level != null && client.player != null;
            ticksWithoutWorld = inWorld ? 0 : ticksWithoutWorld + 1;
            var server = client.getCurrentServer();
            boolean disconnected = client.gui.screen() instanceof DisconnectedScreen;
            var integrated = client.getSingleplayerServer();
            String joinedWorld = integrated == null ? null
                : integrated.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
            String reason = disarmReason(serverAddress, server == null ? null : server.ip, worldFolder, joinedWorld,
                inWorld, disconnected, ticksWithoutWorld);
            if (reason != null) {
                disarm(client, reason, !inWorld);
                return;
            }
        }
        if (waitTicks > 0) {
            waitTicks--;
            if (stage == Stage.RECORDING) {
                stepCamera(client);
            }
            return;
        }
        switch (stage) {
            case WAIT_TITLE -> {
                var screen = client.gui.screen();
                if (client.level != null || screen == null || client.gui.overlay() != null) return;
                LOG.info("AutoBench detected main menu screen: {}", screen.getClass().getName());
                origFpsLimit = client.options.framerateLimit().get();
                origVsync = client.options.enableVsync().get();
                origPauseOnLostFocus = client.options.pauseOnLostFocus;
                origRenderDistance = client.options.renderDistance().get();
                origSimDistance = client.options.simulationDistance().get();
                optionsSaved = true;

                client.options.pauseOnLostFocus = false;
                if (fpsCap > 0) {
                    client.options.enableVsync().set(false);
                    client.options.framerateLimit().set(fpsCap);
                }
                if (renderDistance > 0) client.options.renderDistance().set(renderDistance);
                if (simDistance > 0) client.options.simulationDistance().set(simDistance);

                if (serverAddress != null) {
                    LOG.info("AutoBench connecting to dedicated server '{}'", serverAddress);
                    ServerAddress addr = ServerAddress.parseString(serverAddress);
                    ServerData data = new ServerData("FellesAutoBench", serverAddress, ServerData.Type.OTHER);
                    ConnectScreen.startConnecting(screen, client, addr, data, false, null);
                } else {
                    worldFolder = "FellesAutoBench-" + scenario + "-" + (System.currentTimeMillis() % 100000L);
                    var settings = new LevelSettings(
                        worldFolder, GameType.CREATIVE,
                        new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                        true, WorldDataConfiguration.DEFAULT
                    );
                    LOG.info("AutoBench creating disposable world '{}' (seed={})", worldFolder, seed);
                    client.createWorldOpenFlows().createFreshLevel(
                        worldFolder, settings,
                        new WorldOptions(seed, true, false),
                        WorldPresets::createNormalWorldDimensions,
                        screen
                    );
                }
                stage = Stage.WAIT_WORLD;
                waitTicks = 40;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null) return;
                if (serverAddress == null && client.getSingleplayerServer() == null) return;
                if (client.gui.screen() != null) return;
                if (setupCommands != null) {
                    for (String cmd : setupCommands) {
                        sendCmd(client, cmd);
                    }
                } else if (serverAddress == null) {
                    sendCmd(client, "gamemode spectator");
                    sendCmd(client, "tp @s 0.5 140.0 0.5 -90 " + pitchDeg);
                    sendCmd(client, "time set 6000");
                    sendCmd(client, rain ? "weather rain 9999" : "weather clear 9999");
                }
                flightX = client.player.getX();
                currentYaw = client.player.getYRot();
                stage = Stage.SETUP;
                waitTicks = warmupTicks;
            }
            case SETUP -> {
                if (client.player == null) return;
                // Starting Flight Recorder stalls the client; do it first and let that settle before measuring frames.
                if (recordJfr && jfrRecording == null) {
                    try {
                        Files.createDirectories(jfrOutputPath.getParent());
                        jfrRecording = new Recording(Configuration.getConfiguration("profile"));
                        jfrRecording.setDestination(jfrOutputPath);
                        jfrRecording.start();
                        LOG.info("AutoBench in-process JFR started -> {}", jfrOutputPath);
                        waitTicks = 60;
                        return;
                    } catch (Throwable t) {
                        LOG.warn("AutoBench JFR start failed", t);
                        jfrRecording = null;
                    }
                }
                flightX = client.player.getX();
                currentYaw = client.player.getYRot();
                ChunkVisibilityLatency.reset();
                boolean started = GameplayRecorder.start(durationSec, line -> LOG.info("AutoBench record: {}", line));
                if (!started) {
                    LOG.warn("AutoBench could not start GameplayRecorder; shutting down");
                    stage = Stage.SHUTDOWN;
                    return;
                }
                LOG.info("AutoBench recording started: {}s at fpsLimit={}", durationSec, client.options.framerateLimit().get());
                if (marker != null) marker.start();
                stage = Stage.RECORDING;
            }
            case RECORDING -> {
                stepCamera(client);
                if (!GameplayRecorder.busy()) {
                    if (marker != null) marker.close();
                    if (jfrRecording != null) {
                        try {
                            jfrRecording.stop();
                            jfrRecording.close();
                            LOG.info("AutoBench in-process JFR saved -> {}", jfrOutputPath);
                        } catch (Throwable t) {
                            LOG.warn("AutoBench JFR stop failed", t);
                        }
                        jfrRecording = null;
                    }
                    LOG.info("AutoBench recording finished; lastSaved={}", GameplayRecorder.lastSaved());
                    stage = Stage.SHUTDOWN;
                    waitTicks = 20;
                }
            }
            case SHUTDOWN -> {
                restoreOptions(client);
                stage = Stage.DONE;
                LOG.info("AutoBench complete; stopping client cleanly.");
                client.stop();
            }
            case DONE -> {}
        }
    }

    private void stepCamera(Minecraft client) {
        if (client.player == null) return;
        boolean returning = marker != null && ++flightTicks > 350;
        if (flySpeedBps > 0.0) {
            double delta = (returning ? -flySpeedBps : flySpeedBps) / 20.0;
            flightX += delta;
            client.player.setPos(flightX, 140.0, 0.5);
            client.player.setDeltaMovement(delta, 0.0, 0.0);
        }
        if (yawSpinDps != 0.0f) {
            currentYaw += yawSpinDps / 20.0f;
            client.player.setYRot(currentYaw);
            client.player.setXRot(pitchDeg);
        } else if (flySpeedBps > 0.0) {
            client.player.setYRot(returning ? 90.0f : -90.0f);
            client.player.setXRot(pitchDeg);
        }
    }

    private void restoreOptions(Minecraft client) {
        if (!optionsSaved) return;
        client.options.pauseOnLostFocus = origPauseOnLostFocus;
        if (origFpsLimit > 0) client.options.framerateLimit().set(origFpsLimit);
        client.options.enableVsync().set(origVsync);
        client.options.renderDistance().set(origRenderDistance);
        client.options.simulationDistance().set(origSimDistance);
        client.options.save();
    }

    static boolean localTarget(String address) {
        if (address == null) return true;
        if (!address.matches("127[.]0[.]0[.]1:[0-9]{1,5}")) return false;
        int port = Integer.parseInt(address.substring(address.indexOf(':') + 1));
        return port > 0 && port <= 65535;
    }

    /** Why the benchmark must stop acting, or null to carry on. */
    static String disarmReason(String expectedServer, String joinedServer, String expectedWorld, String joinedWorld,
                               boolean inWorld, boolean disconnectScreen, int ticksWithoutWorld) {
        if (inWorld) {
            // A server benchmark runs only on that server; a singleplayer one only in the world it created.
            if (expectedServer != null) {
                return expectedServer.equals(joinedServer) && joinedWorld == null ? null : "a different world was joined";
            }
            return joinedServer == null && expectedWorld != null && expectedWorld.equals(joinedWorld)
                ? null : "a different world was joined";
        }
        if (expectedServer != null && disconnectScreen) return "the connection to the benchmark server failed";
        return ticksWithoutWorld > WORLD_TIMEOUT_TICKS ? "no world appeared" : null;
    }

    /** @param closeClient true when this window holds nothing but the failed benchmark */
    private void disarm(Minecraft client, String reason, boolean closeClient) {
        if (marker != null) marker.close();
        LOG.warn("AutoBench disarmed: {}", reason);
        if (jfrRecording != null) {
            jfrRecording.close();
            jfrRecording = null;
        }
        restoreOptions(client);
        stage = Stage.DONE;
        if (closeClient) client.stop();
    }

    private static void sendCmd(Minecraft client, String cmd) {
        if (client.player != null && client.player.connection != null) {
            client.player.connection.sendCommand(cmd);
        }
    }
}
