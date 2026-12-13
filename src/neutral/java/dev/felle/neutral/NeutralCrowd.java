package dev.felle.neutral;

import com.mojang.blaze3d.systems.RenderSystem;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.level.Level;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Independent, development-only fixed crowd measurement. */
public final class NeutralCrowd implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesNeutralCrowd");
    private static final long SEED = 20261117L;
    private static final double CAMERA_X = -30.5, CAMERA_Z = 0.5;
    private static final float YAW = -90, PITCH = 20;
    private static final int COLUMNS = 16;
    private static final int MAX_FRAMES = 300_000;
    private static NeutralCrowd active;

    private final int crowd = property("neutralCount", 192, 0, 250);
    private final int seconds = property("neutralSeconds", 15, 2, 60);
    private final int windows = property("neutralWindows", 3, 1, 5);
    private final int warmup = property("neutralWarmupTicks", 400, 20, 1200);
    private final String runId = UUID.randomUUID().toString();
    private final ArrayList<Window> samples = new ArrayList<>();
    private final StringBuilder metadata = new StringBuilder();
    private Stage stage = Stage.TITLE;
    private int ticks, wait, ground, completedCrowdWindows;
    private Window current;
    private long previousEnd;
    private byte previousFlags;
    private boolean crowdVerified;
    private int observedDimensions, stableTicks;
    private final boolean observeFight = Boolean.getBoolean("fellesopt.neutralFight");
    private final long[] frameTimes = new long[32000];
    private int frameCount;
    private long firstFrameWall;
    private int leastVisiblePlayers = Integer.MAX_VALUE;
    private boolean capturingFight;
    private ReloadAudit reloadAudit;

    private enum Stage { TITLE, JOIN, WORLD, RECOVERY, POSITION, EMPTY_WARMUP, EMPTY, CROWD_WARMUP, CROWD, RELOAD, DONE }
    private final String recovery = System.getProperty("fellesopt.neutralRecovery", "");
    private int recoveryStep;
    private String beforeConfirmation;

    @Override public void onInitializeClient() {
        active = this;
        if (ReloadAudit.CYCLES != 0) reloadAudit = new ReloadAudit();
        if (TerrainWitness.ENABLED) TerrainWitness.register();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (stage == Stage.DONE) return;
            try {
                tick(client);
            } catch (Exception failure) {
                stage = Stage.DONE;
                LOG.error("Neutral benchmark failed in " + client.gameDirectory, failure);
                Runtime.getRuntime().halt(1);
            }
        });
    }

    private void tick(Minecraft client) throws Exception {
        if (++ticks > 20 * 60 * 10) throw new IllegalStateException("Timed out in " + stage);
        if (client.player != null && (observeFight || stage.ordinal() >= Stage.EMPTY_WARMUP.ordinal())) {
            client.getFramerateLimitTracker().onInputReceived();
        }
        if (wait > 0) {
            wait--;
            return;
        }
        switch (stage) {
            case JOIN -> {
                if (client.gui.screen() instanceof DisconnectedScreen || ticks > 20 * (observeFight ? 200 : 100)) {
                    throw new IllegalStateException("Loopback join failed at dimension " + observedDimensions);
                }
                if (observedDimensions == 3 && TerrainWitness.ENABLED) {
                    if (TerrainWitness.tick(client)) {
                        if (Boolean.getBoolean("fellesopt.traceChunkPipeline")) {
                            var meter = Class.forName("dev.felle.optimizations.diag.ChunkVisibilityLatency");
                            LOG.info("WITNESS_TRACE fadeMs={} {}", net.minecraft.util.Util.toMillis(
                                client.options.chunkSectionFadeInTime().get()), meter.getMethod("summary").invoke(null));
                        }
                        stage = Stage.DONE;
                        client.stop();
                    }
                    return;
                }
                var expected = observedDimensions == 1 ? Level.NETHER : Level.OVERWORLD;
                if (client.level == null || client.player == null || client.getConnection() == null
                        || client.getSingleplayerServer() != null || client.gui.screen() != null
                        || client.level.dimension() != expected
                        || !client.level.hasChunkAt(client.player.blockPosition())) {
                    if (capturingFight) throw new IllegalStateException("Lost spectator world during recording");
                    stableTicks = 0;
                    return;
                }
                if (observeFight && observedDimensions == 0) {
                    int bots = 0;
                    for (var player : client.level.players())
                        if (player != client.player && player.isAlive() && !player.isRemoved()
                                && player.getGameProfile().name().startsWith("CombatBot_")) bots++;
                    if (!client.player.isSpectator() || Math.abs(client.player.getY() - 16) > 0.1
                            || Math.abs(client.player.getX() - 0.5) > 0.1 || Math.abs(client.player.getZ() + 13.5) > 0.1
                            || Math.abs(client.player.getXRot() - 32) > 0.1 || bots < 450) {
                        if (capturingFight) throw new IllegalStateException("Rosters changed during recording");
                        stableTicks = 0;
                        return;
                    }
                    if (++stableTicks < 100) return;
                    leastVisiblePlayers = Math.min(leastVisiblePlayers, bots);
                    capturingFight = true;
                    if (frameCount < 2 || frameTimes[frameCount-1] - frameTimes[0] < 15_000_000_000L) return;
                    capturingFight = false;
                    try (var writer = Files.newBufferedWriter(client.gameDirectory.toPath().resolve("neutral-frames.csv"))) {
                        writer.write("frame,nanos\n");
                        for (int i = 0; i < frameCount; i++) writer.write(i + "," + frameTimes[i] + "\n");
                    }
                    LOG.info("WITNESS_FIGHT wall={} trackedMin={} frames={} width={} height={} cap={} vsync={} yaw={} pitch={}",
                        firstFrameWall, leastVisiblePlayers, frameCount, client.getWindow().getWidth(),
                        client.getWindow().getHeight(), client.options.framerateLimit().get(), client.options.enableVsync().get(),
                        client.player.getYRot(), client.player.getXRot());
                }
                if (++stableTicks >= 40) {
                    LOG.info("LOOPBACK_READY {} {}", ++observedDimensions, expected);
                    stableTicks = 0;
                    if (observedDimensions == 3 && TerrainWitness.ENABLED) {
                        // Only the disposable post-fight marker pass. Chat can cover a color strip.
                        client.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
                        LOG.info("WITNESS_MARKERS chatHidden={}",
                            client.options.chatVisibility().get() == net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
                        TerrainWitness.begin();
                    } else if (observedDimensions == 3) {
                        stage = Stage.DONE;
                        client.stop();
                    }
                }
            }
            case TITLE -> {
                var screen = client.gui.screen();
                boolean title = screen instanceof TitleScreen || screen != null
                    && screen.getClass().getSimpleName().contains("TitleScreen");
                if (!title || client.gui.overlay() != null) return;
                verifyTreatment();
                if (Boolean.getBoolean("fellesopt.neutralBackground")) {
                    // Window.focused starts true until an SDL event arrives. Check the actual native flags.
                    long flags = org.lwjgl.sdl.SDLVideo.SDL_GetWindowFlags(client.getWindow().handle());
                    if ((flags & org.lwjgl.sdl.SDLVideo.SDL_WINDOW_HIDDEN) == 0
                            || (flags & org.lwjgl.sdl.SDLVideo.SDL_WINDOW_INPUT_FOCUS) != 0)
                        throw new IllegalStateException("Expected a hidden test window, SDL flags=" + flags);
                    LOG.info("NEUTRAL_BACKGROUND verified");
                }
                client.options.pauseOnLostFocus = false;
                int port = Integer.getInteger("fellesopt.neutralJoinPort", 0);
                if (port != 0) {
                    if (observeFight) {
                        client.options.enableVsync().set(false);
                        client.options.framerateLimit().set(260);
                    }
                    if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid port");
                    String address = "127.0.0.1:" + port;
                    stage = Stage.JOIN;
                    ConnectScreen.startConnecting(screen, client, ServerAddress.parseString(address),
                        new ServerData("Disposable loopback", address, ServerData.Type.OTHER), false, null);
                    return;
                }
                if (recovery.isEmpty()) {
                    client.options.renderDistance().set(12);
                    client.options.simulationDistance().set(12);
                    client.options.enableVsync().set(false);
                    client.options.framerateLimit().set(260);
                } else if (recovery.equals("preset") || recovery.equals("unbound")) {
                    client.options.renderDistance().set(12);
                    client.options.simulationDistance().set(10);
                    client.options.save();
                }
                var settings = new LevelSettings("Neutral Crowd " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows().createFreshLevel("neutral-" + runId, settings,
                    new WorldOptions(SEED, false, false), WorldPresets::createTestWorldDimensions, client.gui.screen());
                stage = Stage.WORLD;
            }
            case WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null
                    || client.gui.screen() != null || client.gui.overlay() != null) return;
                wait = 60;
                stage = recovery.isEmpty() ? Stage.POSITION : Stage.RECOVERY;
            }
            case RECOVERY -> {
                if (client.getSingleplayerServer() == null || client.player == null)
                    throw new IllegalStateException("Expected a disposable integrated world");
                if (client.gui.overlay() != null || client.gui.screen() != null) return;
                Path config = client.gameDirectory.toPath().resolve("config");
                Path undo = config.resolve("fellesoptimizations-preset-undo.json");
                int distance = client.options.renderDistance().get();
                int simulation = client.options.simulationDistance().get();
                LOG.info("RECOVERY_STEP {} {} render={} sim={} undo={}", recovery, recoveryStep, distance, simulation, Files.exists(undo));
                if (recovery.startsWith("audit-")) {
                    if (PresetAudit.step(client, recovery, recoveryStep++, undo)) {
                        LOG.info("RECOVERY_DONE {}", recovery);
                        stage = Stage.DONE;
                        client.stop();
                    } else wait = 50;
                    return;
                }
                switch (recovery) {
                    case "preset" -> {
                        if (recoveryStep == 0) {
                            if (Files.exists(undo) || distance != 12 || simulation != 10) throw new IllegalStateException("Unexpected preset inputs");
                            client.player.connection.sendCommand("fellesopt preset apply low");
                        } else if (recoveryStep == 1) {
                            if (!Files.isRegularFile(undo) || distance != 6 || simulation != 5) throw new IllegalStateException("Preset not applied");
                            client.player.connection.sendCommand("fellesopt preset undo");
                        } else {
                            if (Files.exists(undo) || distance != 12 || simulation != 10) throw new IllegalStateException("Undo incomplete");
                            client.player.connection.sendCommand("fellesopt preset undo-migration");
                        }
                    }
                    case "unbound" -> {
                        if (distance != 12 || simulation != 10 || Files.exists(undo))
                            throw new IllegalStateException("Legacy restore changed graphics or undo state");
                        String json = Files.readString(config.resolve("fellesoptimizations.json"));
                        if (recoveryStep == 0) {
                            beforeConfirmation = json;
                            client.player.connection.sendCommand("fellesopt preset undo-migration");
                        } else if (recoveryStep == 1) {
                            if (!json.equals(beforeConfirmation)) throw new IllegalStateException("Restored without confirmation");
                            client.player.connection.sendCommand("fellesopt preset undo-migration confirm-legacy");
                        } else if (json.equals(beforeConfirmation)) {
                            throw new IllegalStateException("Explicit restore was ignored");
                        }
                    }
                    case "restart" -> {
                        if (Files.exists(undo) || distance != 12 || simulation != 10) throw new IllegalStateException("Restart mismatch");
                    }
                    case "startup" -> {
                        if (Files.exists(undo)) throw new IllegalStateException("Unexpected option undo");
                    }
                    default -> throw new IllegalArgumentException("Invalid recovery test");
                }
                if (recovery.equals("restart") || recovery.equals("startup") || ++recoveryStep == 3) {
                    LOG.info("RECOVERY_DONE {}", recovery);
                    stage = Stage.DONE;
                    client.stop();
                } else wait = 50;
            }
            case POSITION -> {
                ground = client.level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
                metadata(client);
                command(client, "time set 6000", "weather clear", "gamemode spectator",
                    String.format(Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f %.1f", CAMERA_X, ground + 10.0, CAMERA_Z, YAW, PITCH),
                    "tick freeze");
                wait = warmup;
                stage = Stage.EMPTY_WARMUP;
            }
            case EMPTY_WARMUP -> {
                if (reloadAudit != null) {
                    verifyScene(client, 0);
                    spawn(client);
                    stage = Stage.RELOAD;
                    wait = 50;
                    return;
                }
                if (!client.getWindow().isFocused()) {
                    wait = warmup;
                    return;
                }
                verifyScene(client, 0);
                begin("empty");
                stage = Stage.EMPTY;
            }
            case EMPTY -> {
                if (!current.complete) return;
                spawn(client);
                wait = warmup;
                stage = Stage.CROWD_WARMUP;
            }
            case CROWD_WARMUP -> {
                if (!client.getWindow().isFocused()) {
                    wait = warmup;
                    return;
                }
                verifyScene(client, crowd);
                if (!crowdVerified) {
                    Screenshot.grab(client.gameDirectory, "neutral-crowd-" + runId + ".png",
                        client.gameRenderer.mainRenderTarget(), 1, message -> LOG.info("{}", message.getString()));
                    crowdVerified = true;
                    wait = 20;
                    return;
                }
                begin("crowd-" + (completedCrowdWindows + 1));
                stage = Stage.CROWD;
            }
            case CROWD -> {
                if (!current.complete) return;
                verifyScene(client, crowd);
                if (++completedCrowdWindows == windows) {
                    stage = Stage.DONE;
                    write(client.gameDirectory.toPath());
                    client.stop();
                } else {
                    wait = 20;
                    stage = Stage.CROWD_WARMUP;
                }
            }
            case RELOAD -> {
                if (reloadAudit.tick(client)) {
                    verifyScene(client, crowd);
                    stage = Stage.DONE;
                    client.stop();
                }
            }
            case DONE -> { }
        }
    }

    private void verifyScene(Minecraft client, int expected) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            throw new IllegalStateException("The benchmark world is not ready");
        }
        int count = 0;
        for (var entity : client.level.entitiesForRendering()) if (entity.getType() == EntityTypes.MANNEQUIN) count++;
        if (count != expected) throw new IllegalStateException("Expected " + expected + " mannequins, got " + count);
        if (!cameraStable(client)) throw new IllegalStateException("The benchmark camera moved");
    }

    private boolean cameraStable(Minecraft client) {
        var camera = client.gameRenderer.mainCamera();
        var pos = camera.position();
        return Math.abs(pos.x - CAMERA_X) <= 0.05 && Math.abs(pos.y - ground - 10.0 - client.player.getEyeHeight()) <= 0.1
            && Math.abs(pos.z - CAMERA_Z) <= 0.05 && Math.abs(camera.yRot() - YAW) < 0.1
            && Math.abs(camera.xRot() - PITCH) < 0.1;
    }

    private static void command(Minecraft client, String... commands) {
        var server = client.getSingleplayerServer();
        var playerId = client.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) return;
            var source = player.createCommandSourceStack().withSuppressedOutput();
            for (String command : commands) server.getCommands().performPrefixedCommand(source, command);
        });
    }

    private void spawn(Minecraft client) {
        String equipment = "mainhand:{id:'minecraft:diamond_sword'},offhand:{id:'minecraft:totem_of_undying'},"
            + "head:{id:'minecraft:diamond_helmet'},chest:{id:'minecraft:diamond_chestplate'},"
            + "legs:{id:'minecraft:diamond_leggings'},feet:{id:'minecraft:diamond_boots'}";
        if (reloadAudit != null && ReloadAudit.LAYERED) {
            equipment = equipment.replace("{id:'minecraft:totem_of_undying'}",
                "{id:'minecraft:shield',components:{'minecraft:base_color':'blue','minecraft:banner_patterns':["
                + "{pattern:'minecraft:stripe_center',color:'white'},{pattern:'minecraft:cross',color:'red'},"
                + "{pattern:'minecraft:border',color:'black'}],'minecraft:enchantment_glint_override':1b}}")
                .replace("{id:'minecraft:diamond_chestplate'}",
                    "{id:'minecraft:diamond_chestplate',components:{'minecraft:trim':{material:'minecraft:gold',"
                    + "pattern:'minecraft:spire'},'minecraft:enchantment_glint_override':1b}}");
        }
        String[] commands = new String[crowd];
        for (int i = 0; i < crowd; i++) {
            int row = i / COLUMNS, col = i % COLUMNS;
            double x = -8.0 + 2.2 * row, z = (col - 7.5) * 1.6;
            int yaw = 75 + 10 * ((row + col) % 4);
            commands[i] = String.format(Locale.ROOT,
                "summon minecraft:mannequin %.2f %d %.2f {Rotation:[%df,0f],immovable:1b,hide_description:1b,equipment:{%s}}",
                x, ground, z, yaw, equipment);
        }
        command(client, commands);
    }

    private void begin(String label) {
        current = new Window(label);
        previousEnd = 0;
        samples.add(current);
    }

    public static void frameEnd(Minecraft client) {
        if (TerrainWitness.ENABLED) TerrainSubmission.poll();
        NeutralCrowd run = active;
        if (run != null && run.capturingFight) {
            if (client.gui.screen() != null || client.gui.overlay() != null || client.isPaused()
                    || client.player == null || run.frameCount >= run.frameTimes.length)
                throw new IllegalStateException("Invalid spectator frame");
            if (run.frameCount == 0) run.firstFrameWall = System.currentTimeMillis();
            run.frameTimes[run.frameCount++] = System.nanoTime();
        }
        if (TerrainWitness.ENABLED && run != null && run.stage == Stage.JOIN) TerrainWitness.capture(client);
        if (run == null || run.current == null || run.current.complete) return;
        Window window = run.current;
        long now = System.nanoTime();
        byte frameFlags = (byte) ((!client.getWindow().isFocused() ? 1 : 0)
            | (client.gui.screen() != null || client.gui.overlay() != null || client.isPaused() ? 2 : 0)
            | (client.player == null || !run.cameraStable(client) ? 4 : 0));
        if (run.previousEnd == 0) {
            window.start = now;
        } else {
            int slot = window.size++;
            window.intervals[slot] = now - run.previousEnd;
            window.flags[slot] = (byte) (frameFlags | run.previousFlags);
            window.complete = now - window.start >= run.seconds * 1_000_000_000L || window.size == MAX_FRAMES;
        }
        run.previousEnd = now;
        run.previousFlags = frameFlags;
    }

    private void verifyTreatment() throws Exception {
        FabricLoader loader = FabricLoader.getInstance();
        if (loader.isModLoaded("sodium") == Boolean.getBoolean("fellesopt.neutralNoSodium")) {
            throw new IllegalStateException("The selected Sodium treatment does not match the loaded mods");
        }
        var actual = loader.getModContainer("fellesoptimizations");
        String expected = System.getProperty("fellesopt.neutralJar");
        if (expected == null) {
            if (actual.isPresent()) throw new IllegalStateException("The absent treatment loaded FellesOptimizations");
            metadata.append("treatment=absent\n");
        } else {
            Path jar = Path.of(expected).toRealPath();
            var origins = actual.orElseThrow(() -> new IllegalStateException("The selected Felles JAR did not load"))
                .getOrigin().getPaths();
            if (origins.size() != 1 || !Files.isSameFile(origins.getFirst(), jar)) {
                throw new IllegalStateException("Expected FellesOptimizations from " + jar + ", got " + origins);
            }
            metadata.append("treatment=packaged\nfelles.sha256=").append(sha256(jar)).append('\n');
        }
    }

    private void metadata(Minecraft client) throws Exception {
        metadata.append("started=").append(Instant.now()).append("\nrun=").append(runId)
            .append("\nseed=").append(SEED).append("\nmannequins=").append(crowd)
            .append("\nseconds=").append(seconds).append("\nwindows=").append(windows)
            .append("\nwarmup_ticks=").append(warmup).append("\njava=").append(System.getProperty("java.version"))
            .append("\njvm_flags=").append(ManagementFactory.getRuntimeMXBean().getInputArguments())
            .append("\nrender_distance=").append(client.options.renderDistance().get())
            .append("\nsimulation_distance=").append(client.options.simulationDistance().get())
            .append("\nvsync=").append(client.options.enableVsync().get())
            .append("\nframe_cap=").append(client.options.framerateLimit().get())
            .append("\nframebuffer=").append(client.getWindow().getWidth()).append('x').append(client.getWindow().getHeight())
            .append("\ngpu=").append(RenderSystem.getDevice().getDeviceInfo())
            .append("\nresource_packs=").append(client.getResourcePackRepository().getSelectedIds())
            .append("\nshader_packs_active=").append(shaderPackState())
            .append("\nentity_shadows=").append(client.options.entityShadows().get())
            .append("\nentity_distance_scaling=").append(client.options.entityDistanceScaling().get())
            .append("\nparticles=").append(client.options.particles().get())
            .append("\nbiome_blend=").append(client.options.biomeBlendRadius().get())
            .append("\ntexture_filtering=").append(client.options.textureFiltering().get())
            .append("\nmipmaps=").append(client.options.mipmapLevels().get()).append('\n');
        Path dir = client.gameDirectory.toPath();
        for (String relative : new String[] {"options.txt", "config/sodium-options.json", "config/iris.properties"}) {
            Path file = dir.resolve(relative);
            if (Files.isRegularFile(file)) metadata.append(relative).append(".sha256=").append(sha256(file)).append('\n');
        }
        for (ModContainer mod : FabricLoader.getInstance().getAllMods().stream()
            .sorted(Comparator.comparing(container -> container.getMetadata().getId())).toList()) {
            metadata.append("mod.").append(mod.getMetadata().getId()).append('=')
                .append(mod.getMetadata().getVersion().getFriendlyString()).append('\n');
        }
        Path config = client.gameDirectory.toPath().resolve("config/fellesoptimizations.json");
        if (Files.isRegularFile(config)) metadata.append("felles.config=").append(Files.readString(config).replaceAll("\\R", "")).append('\n');
    }

    private static String shaderPackState() {
        if (!FabricLoader.getInstance().isModLoaded("iris")) return "false";
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object iris = type.getMethod("getInstance").invoke(null);
            return String.valueOf(type.getMethod("isShaderPackInUse").invoke(iris));
        } catch (ReflectiveOperationException | LinkageError error) {
            LOG.warn("Could not read the shader pack state", error);
            return "unknown";
        }
    }

    private void write(Path dir) throws IOException {
        Path output = Files.createDirectory(dir.resolve("neutral-result-" + runId));
        for (Window window : samples) {
            metadata.append("window.").append(window.label).append(".at_sample_limit=")
                .append(window.size == MAX_FRAMES).append('\n');
        }
        Files.writeString(output.resolve("metadata.txt"), metadata);
        try (BufferedWriter raw = Files.newBufferedWriter(output.resolve("frames.csv"));
             BufferedWriter summary = Files.newBufferedWriter(output.resolve("summary.csv"))) {
            raw.write("window,frame,duration_ns,flags\n");
            summary.write("window,scope,frames,duration_ms,mean_ms,p50_ms,p95_ms,p99_ms,p999_ms,one_percent_low_fps,point_one_percent_low_fps\n");
            for (Window window : samples) {
                long[] foreground = new long[window.size];
                int foregroundSize = 0;
                for (int i = 0; i < window.size; i++) {
                    raw.write(window.label + "," + i + "," + window.intervals[i] + "," + window.flags[i] + "\n");
                    if (window.flags[i] == 0) foreground[foregroundSize++] = window.intervals[i];
                }
                writeStats(summary, window.label, "all", Arrays.copyOf(window.intervals, window.size));
                writeStats(summary, window.label, "foreground", Arrays.copyOf(foreground, foregroundSize));
            }
        }
        LOG.info("Neutral crowd results exported to {}", output.toAbsolutePath());
    }

    private static void writeStats(BufferedWriter output, String label, String scope, long[] values) throws IOException {
        if (values.length == 0) {
            output.write(label + "," + scope + ",0,,,,,,,\n");
            return;
        }
        Arrays.sort(values);
        long total = Arrays.stream(values).sum();
        output.write(String.format(Locale.ROOT, "%s,%s,%d,%.3f,%.6f,%.6f,%.6f,%.6f,%.6f,%.3f,%.3f%n", label, scope,
            values.length, total / 1e6, total / 1e6 / values.length, quantile(values, .50), quantile(values, .95),
            quantile(values, .99), quantile(values, .999), low(values, .01), low(values, .001)));
    }

    private static double quantile(long[] values, double percentile) {
        return values[(int) Math.ceil(values.length * percentile) - 1] / 1e6;
    }

    private static double low(long[] sorted, double fraction) {
        int count = (int) Math.ceil(sorted.length * fraction);
        long sum = 0;
        for (int i = sorted.length - count; i < sorted.length; i++) sum += sorted[i];
        return count * 1e9 / sum;
    }

    private static String sha256(Path path) throws Exception {
        try (var stream = new DigestInputStream(Files.newInputStream(path), MessageDigest.getInstance("SHA-256"))) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(stream.getMessageDigest().digest());
        }
    }

    private static int property(String key, int fallback, int min, int max) {
        return Math.clamp(Integer.getInteger("fellesopt." + key, fallback), min, max);
    }

    private static final class Window {
        final String label;
        final long[] intervals = new long[MAX_FRAMES];
        final byte[] flags = new byte[MAX_FRAMES];
        int size;
        long start;
        boolean complete;

        Window(String label) { this.label = label; }
    }
}
