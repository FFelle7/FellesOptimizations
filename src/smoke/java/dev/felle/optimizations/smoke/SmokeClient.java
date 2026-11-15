package dev.felle.optimizations.smoke;

import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.diag.Bench;
import dev.felle.optimizations.diag.StatsReport;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated dev-client check, run with {@code ./gradlew runSmokeClient}:
 * creates a fresh creative world, builds a stone wall in the sky, puts entities behind it and in plain sight,
 * and checks that only the hidden ones are culled, that the named one keeps its name tag, that the glowing one is
 * never culled, and that switching the feature off at runtime brings everything back. It also fails when any
 * feature's mixins did not apply. Writes {@code run-smoke/fellesoptimizations-smoke.txt}.
 */
public final class SmokeClient implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizationsSmoke");
    private static final int Y = 200;

    private enum Stage { WAIT_TITLE, WAIT_WORLD, SETTLE, BUILD, WAIT_ENTITIES, SAMPLE_ON, SWITCH_OFF, SAMPLE_OFF, SWITCH_ON, SAMPLE_ON_AGAIN, COMMANDS, BENCH, DONE }

    private Stage stage = Stage.WAIT_TITLE;
    private int ticks, wait, totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();
    private Entity hidden, visible, named, glowing;
    private int samples, hiddenCulled, visibleCulled, namedTagOnly, namedCulled, glowCulled, frameCulledMax, visibleTested;

    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("fellesoptimizations.smoke")) return;
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (stage == Stage.DONE) return;
            try {
                tick(client);
            } catch (Throwable t) {
                fail(client, "unhandled error: " + t);
                LOG.error("Smoke test error", t);
            }
        });
    }

    private void tick(Minecraft client) {
        if (++totalTicks > 20 * 60 * 4) { fail(client, "timed out in stage " + stage); return; }
        if (wait > 0) { wait--; return; }
        if (client.player != null) holdStill(client);
        switch (stage) {
            case WAIT_TITLE -> {
                // FellesVisuals replaces the title screen with its own; accept any title screen.
                var screen = client.gui.screen();
                boolean title = screen instanceof TitleScreen || (screen != null && screen.getClass().getSimpleName().contains("TitleScreen"));
                if (!title || client.gui.overlay() != null) return;
                checkMixins("at the title screen");
                report.append(StatsReport.summaryLine()).append('\n');
                client.options.pauseOnLostFocus = false;
                client.options.renderDistance().set(6);
                var settings = new LevelSettings("FellesOptimizations Smoke " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                LOG.info("Creating smoke world FellesOptimizations-Smoke-{}", runId);
                client.createWorldOpenFlows().createFreshLevel("FellesOptimizations-Smoke-" + runId, settings,
                    new WorldOptions(20261115L, false, false), WorldPresets::createNormalWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                stage = Stage.SETTLE;
                wait = 60;
            }
            case SETTLE -> {
                command(client, "tp @p 0.5 " + Y + " 0.5 -90 0");
                command(client, "time set 6000");
                command(client, "weather clear");
                stage = Stage.BUILD;
                wait = 60;
            }
            case BUILD -> {
                // Stone wall at x = 8 between the camera (x 0.5, facing +x) and x 14.
                command(client, String.format(Locale.ROOT, "fill 8 %d -8 8 %d 8 minecraft:stone", Y - 8, Y + 10));
                String still = "NoAI:1b,NoGravity:1b,Silent:1b,Invulnerable:1b,PersistenceRequired:1b";
                command(client, String.format(Locale.ROOT, "summon pig 14.5 %d 0.5 {%s}", Y, still));
                command(client, String.format(Locale.ROOT, "summon pig 4.5 %d 2.5 {%s}", Y, still));
                command(client, String.format(Locale.ROOT, "summon pig 14.5 %d 3.5 {%s,Glowing:1b}", Y, still));
                command(client, String.format(Locale.ROOT, "summon armor_stand 14.5 %d -2.5 {NoGravity:1b,CustomName:\"Hidden name\",CustomNameVisible:1b}", Y));
                stage = Stage.WAIT_ENTITIES;
                wait = 80;
            }
            case WAIT_ENTITIES -> {
                hidden = find(client, EntityTypes.PIG, 14.5, 0.5);
                visible = find(client, EntityTypes.PIG, 4.5, 2.5);
                glowing = find(client, EntityTypes.PIG, 14.5, 3.5);
                named = find(client, EntityTypes.ARMOR_STAND, 14.5, -2.5);
                if (hidden == null || visible == null || glowing == null || named == null) {
                    if (totalTicks % 40 == 0) LOG.info("Waiting for smoke entities: hidden={} visible={} glowing={} named={}", hidden, visible, glowing, named);
                    return;
                }
                // The scene only means something from the planned spot: re-teleport until the player is there.
                if (Math.abs(client.player.getX() - 0.5) > 0.1 || Math.abs(client.player.getY() - Y) > 0.1 || Math.abs(client.player.getZ() - 0.5) > 0.1) {
                    command(client, "tp @p 0.5 " + Y + " 0.5 -90 0");
                    wait = 20;
                    return;
                }
                report.append(String.format(Locale.ROOT, "entities: hidden=%d visible=%d glowing=%d named=%d%n",
                    hidden.getId(), visible.getId(), glowing.getId(), named.getId()));
                var cam = client.gameRenderer.mainCamera().position();
                report.append(String.format(Locale.ROOT, "camera %.2f %.2f %.2f, player %.2f %.2f %.2f%n", cam.x, cam.y, cam.z,
                    client.player.getX(), client.player.getY(), client.player.getZ()));
                for (Entity e : new Entity[] {hidden, visible, glowing, named}) {
                    report.append(String.format(Locale.ROOT, "  id %d %s at %.2f %.2f %.2f invisible=%s%n", e.getId(), e.getType().toShortString(),
                        e.getX(), e.getY(), e.getZ(), e.isInvisible()));
                }
                EntityCulling.trackTested = true;
                resetSamples();
                stage = Stage.SAMPLE_ON;
                wait = 20;
            }
            case SAMPLE_ON, SAMPLE_ON_AGAIN -> {
                sample();
                if (samples < 60) return;
                String label = stage == Stage.SAMPLE_ON ? "culling on" : "culling on again";
                report.append(summary(label));
                expect(hiddenCulled >= samples * 0.8, label + ": the pig behind the wall should be culled (" + hiddenCulled + "/" + samples + ")");
                expect(visibleCulled == 0, label + ": the pig in plain sight must never be culled (" + visibleCulled + ")");
                expect(glowCulled == 0, label + ": the glowing pig must never be culled (" + glowCulled + ")");
                expect(visibleTested >= samples * 0.8, label + ": the pig in plain sight should reach the test and render (" + visibleTested + "/" + samples + ")");
                expect(namedCulled == 0, label + ": the named armor stand must keep its name tag (" + namedCulled + " culled)");
                expect(namedTagOnly >= samples * 0.8, label + ": the named armor stand should be name-tag-only (" + namedTagOnly + "/" + samples + ")");
                if (stage == Stage.SAMPLE_ON) {
                    screenshot(client, "fellesopt-smoke-" + runId + "-on.png");
                    stage = Stage.SWITCH_OFF;
                    wait = 10;
                } else {
                    stage = Stage.COMMANDS;
                }
            }
            case COMMANDS -> {
                // Through the real chat path: Fabric routes client commands before anything reaches the server.
                expect(ClientCommands.getActiveDispatcher() != null && ClientCommands.getActiveDispatcher().getRoot().getChild("fellesopt") != null,
                    "/fellesopt is not registered");
                client.player.connection.sendCommand("fellesopt stats");
                client.player.connection.sendCommand("fellesopt jvm");
                expect(Bench.start(line -> report.append("bench: ").append(line).append('\n')), "benchmark did not start");
                stage = Stage.BENCH;
            }
            case BENCH -> {
                if (Bench.running()) return;
                expect(report.indexOf("bench: Report written to") >= 0, "benchmark did not write a report");
                expect(Features.ENTITY_CULLING.runtimeEnabled(), "benchmark did not restore entity culling");
                finish(client);
            }
            case SWITCH_OFF -> {
                expect(Features.ENTITY_CULLING.setRuntimeEnabled(false), "entity culling could not be switched off at runtime");
                resetSamples();
                stage = Stage.SAMPLE_OFF;
                wait = 10;
            }
            case SAMPLE_OFF -> {
                sample();
                if (samples < 40) return;
                report.append(summary("culling off"));
                expect(hiddenCulled == 0 && namedTagOnly == 0 && frameCulledMax == 0, "culling off: nothing may be culled (" + hiddenCulled + ", " + frameCulledMax + ")");
                screenshot(client, "fellesopt-smoke-" + runId + "-off.png");
                stage = Stage.SWITCH_ON;
                wait = 10;
            }
            case SWITCH_ON -> {
                expect(Features.ENTITY_CULLING.setRuntimeEnabled(true), "entity culling could not be switched back on");
                resetSamples();
                stage = Stage.SAMPLE_ON_AGAIN;
                wait = 20;
            }
            case DONE -> { }
        }
    }

    private void holdStill(Minecraft client) {
        client.getFramerateLimitTracker().onInputReceived();
        client.player.getAbilities().flying = true;
        client.player.setDeltaMovement(0, 0, 0);
        if (stage.ordinal() >= Stage.BUILD.ordinal()) {
            client.player.setYRot(-90f);
            client.player.setXRot(0f);
        }
    }

    private void resetSamples() {
        samples = hiddenCulled = visibleCulled = namedTagOnly = namedCulled = glowCulled = frameCulledMax = visibleTested = 0;
    }

    private void sample() {
        samples++;
        if (EntityCulling.wasCulledLastFrame(hidden.getId())) hiddenCulled++;
        if (EntityCulling.wasCulledLastFrame(visible.getId())) visibleCulled++;
        if (EntityCulling.wasCulledLastFrame(glowing.getId())) glowCulled++;
        if (EntityCulling.wasCulledLastFrame(named.getId())) namedCulled++;
        if (EntityCulling.wasNameTagOnlyLastFrame(named.getId())) namedTagOnly++;
        if (EntityCulling.wasTestedLastFrame(visible.getId())) visibleTested++;
        frameCulledMax = Math.max(frameCulledMax, EntityCulling.lastFrameCulled());
    }

    private String summary(String label) {
        return String.format(Locale.ROOT, "%s: %d samples, hidden culled %d, visible culled %d (reached the test %d), glowing culled %d, named culled %d, named tag-only %d, max culled/frame %d%n",
            label, samples, hiddenCulled, visibleCulled, visibleTested, glowCulled, namedCulled, namedTagOnly, frameCulledMax);
    }

    private static Entity find(Minecraft client, EntityType<?> type, double x, double z) {
        AABB area = new AABB(x - 0.6, Y - 0.6, z - 0.6, x + 0.6, Y + 2.5, z + 0.6);
        for (Entity e : client.level.entitiesForRendering()) {
            if (e.getType() == type && area.contains(e.position())) return e;
        }
        return null;
    }

    private static void command(Minecraft client, String cmd) {
        IntegratedServer server = client.getSingleplayerServer();
        server.execute(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), cmd));
    }

    private void screenshot(Minecraft client, String name) {
        Screenshot.grab(client.gameDirectory, name, client.gameRenderer.mainRenderTarget(), 1, message -> { });
        report.append("screenshot: ").append(client.gameDirectory.toPath().resolve("screenshots").resolve(name).toAbsolutePath()).append('\n');
    }

    private void checkMixins(String when) {
        for (Feature f : Features.ALL) {
            if (f.gateOpen() && !f.allMixinsApplied()) failures.add(f.id + " mixins not applied " + when + ": " + f.pendingMixins());
            if (f.failure() != null) failures.add(f.id + " failed " + when + ": " + f.failure());
        }
    }

    private void expect(boolean ok, String message) {
        if (!ok) failures.add(message);
    }

    private void finish(Minecraft client) {
        checkMixins("at the end");
        for (Feature f : Features.ALL) expect(f.active(), f.id + " is not active at the end: " + f.status());
        report.append('\n');
        for (String line : StatsReport.lines()) report.append(line).append('\n');
        boolean pass = failures.isEmpty();
        report.insert(0, (pass ? "PASS" : "FAIL") + " FellesOptimizations smoke " + runId + "\n" + String.join("\n", failures) + (failures.isEmpty() ? "" : "\n"));
        write(client);
        stage = Stage.DONE;
        if (pass) {
            LOG.info("FellesOptimizations smoke PASS");
            client.stop();
        } else {
            LOG.error("FellesOptimizations smoke FAIL: {}", failures);
            Runtime.getRuntime().halt(1);
        }
    }

    private void fail(Minecraft client, String message) {
        failures.add(message);
        report.insert(0, "FAIL FellesOptimizations smoke " + runId + "\n" + String.join("\n", failures) + "\n");
        write(client);
        stage = Stage.DONE;
        LOG.error("FellesOptimizations smoke FAIL: {}", failures);
        Runtime.getRuntime().halt(1);
    }

    private void write(Minecraft client) {
        try {
            Path file = client.gameDirectory.toPath().resolve("fellesoptimizations-smoke.txt");
            Files.writeString(file, report.toString(), StandardCharsets.UTF_8);
            LOG.info("Smoke report written to {}:\n{}", file.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write smoke report", e);
        }
    }
}
