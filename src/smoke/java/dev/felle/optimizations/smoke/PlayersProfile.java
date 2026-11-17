package dev.felle.optimizations.smoke;

import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.diag.GameplayRecorder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development profiling scene (never shipped): {@code ./gradlew runPlayersProfileClient} with Carpet-F in
 * {@code run-players/mods}. Starts a 250-bot Carpet-F FFA in a flat world, watches it from a fixed spectator camera,
 * records 30 s of frames with JFR, then 20 s with the server frozen ({@code /tick freeze}) to separate client cost from
 * the built-in server's. Writes {@code run-players/fellesoptimizations-players.txt} and the JFR file.
 */
public final class PlayersProfile implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizationsPlayersProfile");
    /** Surface height at 0,0, read once the world has loaded (the test-world preset is not the default superflat). */
    private int ground = Integer.MIN_VALUE;
    private static final double CAM_X = -30.5, CAM_Z = 0.5;
    private double camY;
    private static final float YAW = -90f, PITCH = 20f;

    private enum Stage { WAIT_TITLE, WAIT_WORLD, ARENA, WARMUP, RECORD_FIGHT, FREEZE, RECORD_FROZEN, DONE }

    private Stage stage = Stage.WAIT_TITLE;
    private int wait, totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private Recording recording;
    private long entitySum, entitySamples, culledSum, playersInView;
    private int bots = Integer.getInteger("fellesoptimizations.profile.bots", 250);

    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("fellesoptimizations.profile.players")) return;
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (stage == Stage.DONE) return;
            try {
                tick(client);
            } catch (Throwable t) {
                LOG.error("Players profile failed", t);
                report.insert(0, "FAIL " + t + "\n");
                finish(client, 1);
            }
        });
    }

    private void tick(Minecraft client) throws Exception {
        if (++totalTicks > 20 * 60 * 6) throw new IllegalStateException("timed out in " + stage);
        if (client.player != null && stage.ordinal() >= Stage.WARMUP.ordinal()) holdCamera(client);
        if (wait > 0) { wait--; return; }
        switch (stage) {
            case WAIT_TITLE -> {
                var screen = client.gui.screen();
                boolean title = screen instanceof TitleScreen || (screen != null && screen.getClass().getSimpleName().contains("TitleScreen"));
                if (!title || client.gui.overlay() != null) return;
                client.options.pauseOnLostFocus = false;
                client.options.renderDistance().set(12);
                client.options.enableVsync().set(false);
                client.options.framerateLimit().set(260);
                var settings = new LevelSettings("FellesOptimizations Players " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false), true, WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows().createFreshLevel("FellesOptimizations-Players-" + runId, settings,
                    new WorldOptions(20261117L, false, false), WorldPresets::createTestWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                if (ground == Integer.MIN_VALUE) {
                    // Let the spawn chunks arrive, then read the real surface height.
                    ground = Integer.MIN_VALUE + 1;
                    wait = 60;
                    return;
                }
                ground = client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0);
                camY = ground + 10;
                playerCommand(client, "tp @s 0.5 " + ground + " 0.5");
                playerCommand(client, "time set 6000");
                playerCommand(client, "weather clear");
                stage = Stage.ARENA;
                wait = 60;
            }
            case ARENA -> {
                playerCommand(client, "botffa diamond t3 " + bots + " 48 true");
                playerCommand(client, "gamemode spectator");
                stage = Stage.WARMUP;
                wait = 20 * 25;
            }
            case WARMUP -> {
                long players = client.level.players().size();
                report.append(String.format(Locale.ROOT, "players on the client after warm-up: %d%n", players));
                var cam = client.gameRenderer.mainCamera().position();
                long near = client.level.players().stream().filter(pl -> pl.distanceToSqr(cam) < 64 * 64).count();
                var eye = client.level.getBlockState(net.minecraft.core.BlockPos.containing(cam));
                report.append(String.format(Locale.ROOT, "camera %.1f %.1f %.1f yaw %.1f pitch %.1f, block %s, ground height at 0,0: %d, rendered sections %d, players within 64: %d, camera-in-block frames %d, mode %s%n",
                    cam.x, cam.y, cam.z, client.gameRenderer.mainCamera().yRot(), client.gameRenderer.mainCamera().xRot(), eye,
                    client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0),
                    client.levelExtractor.countRenderedSections(), near, EntityCulling.FRAMES_SKIPPED_CAMERA_IN_BLOCK.get(),
                    client.gameMode == null ? "?" : client.gameMode.getPlayerMode()));
                if (players < bots / 2) throw new IllegalStateException("only " + players + " players arrived; is Carpet-F in run-players/mods?");
                Screenshot.grab(client.gameDirectory, "players-" + runId + ".png", client.gameRenderer.mainRenderTarget(), 1, m -> { });
                recording = new Recording(Configuration.getConfiguration("profile"));
                recording.setName("players " + runId);
                recording.start();
                if (!GameplayRecorder.start(30, line -> LOG.info("record: {}", line))) throw new IllegalStateException("recording did not start");
                stage = Stage.RECORD_FIGHT;
            }
            case RECORD_FIGHT -> {
                sampleEntities(client);
                if (GameplayRecorder.busy()) return;
                Path jfr = client.gameDirectory.toPath().resolve("fellesoptimizations/players-" + runId + ".jfr");
                Files.createDirectories(jfr.getParent());
                recording.stop();
                recording.dump(jfr);
                recording.close();
                recording = null;
                Screenshot.grab(client.gameDirectory, "players-" + runId + "-after.png", client.gameRenderer.mainRenderTarget(), 1, m -> { });
                append("FIGHT (bots active, server ticking)", client);
                report.append(String.format(Locale.ROOT, "  entities reaching the occlusion test per frame: %.1f; culled per frame: %.1f; players in level: %d%n",
                    entitySum / (double) Math.max(1, entitySamples), culledSum / (double) Math.max(1, entitySamples), playersInView));
                report.append("JFR: ").append(jfr.toAbsolutePath()).append('\n');
                entitySum = entitySamples = culledSum = 0;
                playerCommand(client, "tick freeze");
                stage = Stage.FREEZE;
                wait = 100;
            }
            case FREEZE -> {
                if (!GameplayRecorder.start(20, line -> LOG.info("record: {}", line))) throw new IllegalStateException("second recording did not start");
                stage = Stage.RECORD_FROZEN;
            }
            case RECORD_FROZEN -> {
                sampleEntities(client);
                if (GameplayRecorder.busy()) return;
                append("FROZEN (/tick freeze: server and entities idle, same scene)", client);
                playerCommand(client, "tick unfreeze");
                playerCommand(client, "botffa stop");
                report.insert(0, "PASS FellesOptimizations players profile " + runId + "\n");
                finish(client, 0);
            }
            case DONE -> { }
        }
    }

    private void sampleEntities(Minecraft client) {
        entitySum += EntityCulling.lastFrameTested();
        culledSum += EntityCulling.lastFrameCulled();
        entitySamples++;
        playersInView = client.level.players().size();
    }

    private void append(String label, Minecraft client) throws Exception {
        var saved = GameplayRecorder.lastSaved();
        if (saved == null) throw new IllegalStateException("no recording saved for " + label);
        var r = saved.result();
        report.append(label).append('\n');
        for (String line : Files.readAllLines(saved.text())) {
            if (line.startsWith("Frames:") || line.startsWith("Frame times:") || line.startsWith("Client ticks:")
                || line.startsWith("Integrated server ticks:") || line.startsWith("Heap") || line.startsWith("GC")) {
                report.append("  ").append(line).append('\n');
            }
        }
        report.append("  report: ").append(saved.text()).append('\n');
    }

    private void holdCamera(Minecraft client) {
        Player p = client.player;
        p.getAbilities().flying = true;
        p.setDeltaMovement(0, 0, 0);
        if (Math.abs(p.getX() - CAM_X) > 0.05 || Math.abs(p.getY() - camY) > 0.05 || Math.abs(p.getZ() - CAM_Z) > 0.05) {
            p.setPos(CAM_X, camY, CAM_Z);
            playerCommand(client, String.format(Locale.ROOT, "tp @s %.2f %.2f %.2f %.1f %.1f", CAM_X, camY, CAM_Z, YAW, PITCH));
        }
        p.setYRot(YAW);
        p.setXRot(PITCH);
        client.getFramerateLimitTracker().onInputReceived();
    }

    /** Runs a command as the singleplayer host, so commands that need "you" (position, player) work. */
    private static void playerCommand(Minecraft client, String cmd) {
        var server = client.getSingleplayerServer();
        var uuid = client.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(uuid);
            if (player != null) server.getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        });
    }

    private void finish(Minecraft client, int code) {
        stage = Stage.DONE;
        try {
            if (recording != null) recording.close();
            Path file = client.gameDirectory.toPath().resolve("fellesoptimizations-players.txt");
            Files.writeString(file, report.toString(), StandardCharsets.UTF_8);
            LOG.info("Players profile written to {}:\n{}", file.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write players profile", e);
        }
        if (code == 0) client.stop();
        else Runtime.getRuntime().halt(code);
    }
}
