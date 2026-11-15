package dev.felle.optimizations.smoke;

import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.compat.FakeHaxCompat;
import dev.felle.optimizations.diag.Bench;
import dev.felle.optimizations.diag.GameplayRecorder;
import dev.felle.optimizations.diag.StatsReport;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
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

    private enum Stage { WAIT_TITLE, WAIT_WORLD, SETTLE, BUILD, WAIT_ENTITIES, SAMPLE_ON, SWITCH_OFF, SAMPLE_OFF, SWITCH_ON, SAMPLE_ON_AGAIN, BLOCK_ONLY, BREAKING, RESTORE_BREAKING, WALL_OPEN, WALL_RESTORE, XRAY_ON, XRAY_OFF, COMMANDS, BENCH, RECORD, RECORD_STOP, RECORD_STOP_RESULT, DONE }

    private Stage stage = Stage.WAIT_TITLE;
    private int ticks, wait, totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();
    private Entity hidden, visible, named, glowing;
    private int samples, hiddenCulled, visibleCulled, namedTagOnly, namedCulled, glowCulled, frameCulledMax, visibleTested;
    private static final BlockPos HIDDEN_CHEST = new BlockPos(14, Y, 6);
    private static final BlockPos HIDDEN_SIGN = new BlockPos(14, Y, -6);
    private static final BlockPos VISIBLE_CHEST = new BlockPos(4, Y, 6);
    private static final BlockPos VISIBLE_SIGN = new BlockPos(4, Y, -4);
    private static final BlockPos BEACON = new BlockPos(14, Y, -8);
    private static final BlockPos NEAR_CHEST = new BlockPos(1, Y + 1, 1);
    private int hiddenChestCulled, hiddenSignCulled, visibleBlockCulled, beaconCulled, nearCulled, blockTested, beaconTested, visibleBlocksTested, nearTested;
    private Object xray;
    private boolean xrayOriginallyActive;
    private Recording recording;
    private List<Boolean> recordFeatureStates;
    private Path movingReport;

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

    private void tick(Minecraft client) throws ReflectiveOperationException {
        if (++totalTicks > 20 * 60 * 6) { fail(client, "timed out in stage " + stage); return; }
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
                // A 120 fps/VSync cap masks extraction savings on this hardware.
                client.options.enableVsync().set(false);
                client.options.framerateLimit().set(260);
                if (Boolean.getBoolean("fellesoptimizations.smoke.profile")) {
                    try {
                        recording = new Recording(Configuration.getConfiguration("profile"));
                        recording.setName("FellesOptimizations smoke " + runId);
                        recording.start();
                    } catch (Exception e) { throw new IllegalStateException("Could not start requested JFR recording", e); }
                }
                var settings = new LevelSettings("FellesOptimizations Smoke " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                LOG.info("Creating smoke world FellesOptimizations-Smoke-{}", runId);
                client.createWorldOpenFlows().createFreshLevel("FellesOptimizations-Smoke-" + runId, settings,
                    new WorldOptions(20261115L, false, false), WorldPresets::createNormalWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                if (FabricLoader.getInstance().isModLoaded("fakehax")) {
                    Class<?> modulesClass = Class.forName("fakehax.systems.modules.Modules");
                    Object modules = modulesClass.getMethod("get").invoke(null);
                    xray = modulesClass.getMethod("get", String.class).invoke(modules, "xray");
                    expect(xray != null, "FakeHax Xray was not found for compatibility test");
                    if (xray != null) {
                        xrayOriginallyActive = (Boolean) xray.getClass().getMethod("isActive").invoke(xray);
                        setXray(false);
                    }
                }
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
                command(client, String.format(Locale.ROOT, "fill 8 %d -12 8 %d 12 minecraft:stone", Y - 8, Y + 10));
                // Busy, repeatable block-entity workload for the per-feature benchmark.
                command(client, String.format(Locale.ROOT, "fill 12 %d -4 19 %d 3 minecraft:chest", Y - 2, Y + 1));
                command(client, "setblock 14 " + Y + " 6 minecraft:chest");
                command(client, "setblock 4 " + Y + " 6 minecraft:chest");
                command(client, "setblock 1 " + (Y + 1) + " 1 minecraft:chest");
                command(client, "setblock 14 " + (Y - 1) + " -6 minecraft:stone");
                command(client, "setblock 14 " + Y + " -6 minecraft:oak_sign");
                command(client, "setblock 4 " + (Y - 1) + " -4 minecraft:stone");
                command(client, "setblock 4 " + Y + " -4 minecraft:oak_sign");
                command(client, "fill 13 " + (Y - 1) + " -9 15 " + (Y - 1) + " -7 minecraft:iron_block");
                command(client, "setblock 14 " + Y + " -8 minecraft:beacon");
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
                BlockEntityCulling.trackTested = true;
                for (BlockPos pos : new BlockPos[] {HIDDEN_CHEST, HIDDEN_SIGN, VISIBLE_CHEST, VISIBLE_SIGN, BEACON, NEAR_CHEST}) {
                    expect(client.level.getBlockEntity(pos) != null, "missing smoke block entity at " + pos);
                }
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
                checkBlocks(label, true);
                if (stage == Stage.SAMPLE_ON) {
                    screenshot(client, "fellesopt-smoke-" + runId + "-on.png");
                    stage = Stage.SWITCH_OFF;
                    wait = 10;
                } else {
                    expect(Features.ENTITY_CULLING.setRuntimeEnabled(false), "could not disable entity culling for independent block test");
                    resetSamples();
                    stage = Stage.BLOCK_ONLY;
                    wait = 20;
                }
            }
            case BLOCK_ONLY -> {
                sample();
                if (samples < 40) return;
                report.append(summary("block culling without entity culling"));
                checkBlocks("independent block culling", true);
                expect(hiddenCulled == 0, "entity culling must be off during independent block test");
                expect(Features.ENTITY_CULLING.setRuntimeEnabled(true), "could not restore entity culling");
                client.level.destroyBlockProgress(123456, HIDDEN_CHEST, 5);
                resetSamples();
                stage = Stage.BREAKING;
                wait = 5;
            }
            case BREAKING -> {
                sample();
                if (samples < 20) return;
                report.append(summary("breaking chest"));
                expect(hiddenChestCulled == 0, "a breaking block entity must never be culled");
                expect(blockTested >= samples * 0.8, "breaking chest must reach the dispatcher");
                client.level.destroyBlockProgress(123456, HIDDEN_CHEST, -1);
                stage = Stage.RESTORE_BREAKING;
                resetSamples();
                wait = 20;
            }
            case RESTORE_BREAKING -> {
                sample();
                if (samples < 20) return;
                expect(hiddenChestCulled >= samples * 0.8, "chest should be culled again when breaking ends");
                command(client, String.format(Locale.ROOT, "fill 8 %d -12 8 %d 12 minecraft:air", Y - 8, Y + 10));
                resetSamples();
                stage = Stage.WALL_OPEN;
                wait = 30;
            }
            case WALL_OPEN -> {
                sample();
                if (samples < 30) return;
                report.append(summary("wall removed"));
                expect(hiddenChestCulled == 0 && hiddenSignCulled == 0, "opening the wall must reveal the block entities");
                expect(blockTested >= samples * 0.8, "newly revealed chest must reach the dispatcher");
                screenshot(client, "fellesopt-smoke-" + runId + "-wall-open.png");
                command(client, String.format(Locale.ROOT, "fill 8 %d -12 8 %d 12 minecraft:stone", Y - 8, Y + 10));
                resetSamples();
                stage = Stage.WALL_RESTORE;
                wait = 30;
            }
            case WALL_RESTORE -> {
                sample();
                if (samples < 30) return;
                checkBlocks("wall restored", true);
                if (xray != null) {
                    setXray(true);
                    resetSamples();
                    stage = Stage.XRAY_ON;
                    wait = 40;
                } else stage = Stage.COMMANDS;
            }
            case XRAY_ON -> {
                sample();
                if (samples < 30) return;
                report.append(summary("FakeHax Xray active"));
                expect(FakeHaxCompat.cullingInhibited(), "Xray must inhibit solid-block culling");
                expect(hiddenChestCulled == 0 && hiddenSignCulled == 0 && hiddenCulled == 0 && namedTagOnly == 0,
                    "both cullers must stand down while Xray is active");
                setXray(false);
                resetSamples();
                stage = Stage.XRAY_OFF;
                wait = 40;
            }
            case XRAY_OFF -> {
                sample();
                if (samples < 30) return;
                report.append(summary("FakeHax Xray disabled"));
                expect(!FakeHaxCompat.cullingInhibited(), "Xray inhibitor must clear after deactivation");
                checkBlocks("after Xray", true);
                expect(hiddenCulled >= samples * 0.8, "entity culling must recover after Xray");
                stage = Stage.COMMANDS;
            }
            case COMMANDS -> {
                // Through the real chat path: Fabric routes client commands before anything reaches the server.
                expect(ClientCommands.getActiveDispatcher() != null && ClientCommands.getActiveDispatcher().getRoot().getChild("fellesopt") != null,
                    "/fellesopt is not registered");
                client.player.connection.sendCommand("fellesopt stats");
                client.player.connection.sendCommand("fellesopt jvm");
                expect(Bench.start(line -> report.append("bench: ").append(line).append('\n')), "benchmark did not start");
                expect(!GameplayRecorder.start(5, line -> report.append("expected recording guard: ").append(line).append('\n')),
                    "gameplay capture must not overlap an automatic on/off benchmark");
                stage = Stage.BENCH;
            }
            case BENCH -> {
                if (Bench.running()) return;
                expect(report.indexOf("bench: Report written to") >= 0, "benchmark did not write a report");
                expect(Features.ENTITY_CULLING.runtimeEnabled(), "benchmark did not restore entity culling");
                expect(Features.BLOCK_ENTITY_CULLING.runtimeEnabled(), "benchmark did not restore block entity culling");
                // Use the real command path for cancellation, the default one-minute capture and manual stopping.
                client.player.connection.sendCommand("fellesopt record 5");
                expect(GameplayRecorder.running(), "record command did not start");
                expect(!Bench.start(line -> report.append("expected bench guard: ").append(line).append('\n')),
                    "automatic on/off benchmark must not change features during capture");
                client.player.connection.sendCommand("fellesopt record status");
                client.player.connection.sendCommand("fellesopt record cancel");
                expect(!GameplayRecorder.busy(), "record cancel did not discard the active capture");
                recordFeatureStates = Features.ALL.stream().map(Feature::runtimeEnabled).toList();
                client.player.connection.sendCommand("fellesopt record");
                expect(GameplayRecorder.running(), "default one-minute record command did not start");
                ticks = 0;
                stage = Stage.RECORD;
            }
            case RECORD -> {
                if (++ticks % 20 == 0) command(client, "tp @p " + (ticks % 40 == 0 ? "0.5" : "3.5") + " " + Y + " 0.5 -90 0");
                if (GameplayRecorder.busy()) return;
                var saved = GameplayRecorder.lastSaved();
                expect(saved != null, "one-minute recording did not save");
                if (saved != null) {
                    var result = saved.result();
                    expect(result.seconds() >= 60 && result.seconds() < 65, "default recording duration must be one minute: " + result.seconds());
                    expect(result.frames().count() > 100 && result.clientTicks().count() > 100 && result.serverTicks().count() > 100,
                        "recording must contain real frame, client-tick and integrated-server samples");
                    expect(saved.cameraDistance() > 20, "capture must continue while the real camera moves: " + saved.cameraDistance());
                    expect(!saved.featureStatesChanged() && recordFeatureStates.equals(Features.ALL.stream().map(Feature::runtimeEnabled).toList()),
                        "recording must preserve feature settings");
                    try {
                        expect(Files.readString(saved.text()).contains("reason: completed"), "automatic completion reason missing");
                        expect(Files.readAllLines(saved.csv()).size() == result.buckets().length + 1, "CSV must contain the full timeline");
                    } catch (Exception e) { throw new IllegalStateException("could not inspect recording outputs", e); }
                    movingReport = saved.text();
                    report.append(String.format(Locale.ROOT, "record: %.3f s, %d frames, %d client ticks, %d server ticks, %.2f camera blocks; %s%n",
                        result.seconds(), result.frames().count(), result.clientTicks().count(), result.serverTicks().count(), saved.cameraDistance(), saved.text()));
                    screenshot(client, "fellesopt-smoke-" + runId + "-record.png");
                }
                client.player.connection.sendCommand("fellesopt record 10");
                expect(GameplayRecorder.running(), "custom-duration recording did not start");
                stage = Stage.RECORD_STOP;
                wait = 20;
            }
            case RECORD_STOP -> {
                client.player.connection.sendCommand("fellesopt record stop");
                stage = Stage.RECORD_STOP_RESULT;
            }
            case RECORD_STOP_RESULT -> {
                if (GameplayRecorder.busy()) return;
                var saved = GameplayRecorder.lastSaved();
                expect(saved != null && !saved.text().equals(movingReport), "manual stop must save a distinct partial report");
                if (saved != null) {
                    expect(saved.result().seconds() >= .5 && saved.result().seconds() < 10, "manual stop must finish before the requested duration");
                    try { expect(Files.readString(saved.text()).contains("reason: stopped by command"), "manual stop reason missing"); }
                    catch (Exception e) { throw new IllegalStateException("could not inspect partial report", e); }
                    report.append("record partial: ").append(saved.text()).append('\n');
                }
                finish(client);
            }
            case SWITCH_OFF -> {
                expect(Features.ENTITY_CULLING.setRuntimeEnabled(false), "entity culling could not be switched off at runtime");
                expect(Features.BLOCK_ENTITY_CULLING.setRuntimeEnabled(false), "block entity culling could not be switched off at runtime");
                resetSamples();
                stage = Stage.SAMPLE_OFF;
                wait = 10;
            }
            case SAMPLE_OFF -> {
                sample();
                if (samples < 40) return;
                report.append(summary("culling off"));
                expect(hiddenCulled == 0 && namedTagOnly == 0 && frameCulledMax == 0, "culling off: nothing may be culled (" + hiddenCulled + ", " + frameCulledMax + ")");
                checkBlocks("culling off", false);
                screenshot(client, "fellesopt-smoke-" + runId + "-off.png");
                stage = Stage.SWITCH_ON;
                wait = 10;
            }
            case SWITCH_ON -> {
                expect(Features.ENTITY_CULLING.setRuntimeEnabled(true), "entity culling could not be switched back on");
                expect(Features.BLOCK_ENTITY_CULLING.setRuntimeEnabled(true), "block entity culling could not be switched back on");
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
        hiddenChestCulled = hiddenSignCulled = visibleBlockCulled = beaconCulled = nearCulled = blockTested = beaconTested = 0;
        visibleBlocksTested = nearTested = 0;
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
        if (BlockEntityCulling.wasCulledLastFrame(HIDDEN_CHEST)) hiddenChestCulled++;
        if (BlockEntityCulling.wasCulledLastFrame(HIDDEN_SIGN)) hiddenSignCulled++;
        if (BlockEntityCulling.wasCulledLastFrame(VISIBLE_CHEST) || BlockEntityCulling.wasCulledLastFrame(VISIBLE_SIGN)) visibleBlockCulled++;
        if (BlockEntityCulling.wasCulledLastFrame(BEACON)) beaconCulled++;
        if (BlockEntityCulling.wasCulledLastFrame(NEAR_CHEST)) nearCulled++;
        if (BlockEntityCulling.wasTestedLastFrame(HIDDEN_CHEST)) blockTested++;
        if (BlockEntityCulling.wasTestedLastFrame(BEACON)) beaconTested++;
        if (BlockEntityCulling.wasTestedLastFrame(VISIBLE_CHEST) && BlockEntityCulling.wasTestedLastFrame(VISIBLE_SIGN)) visibleBlocksTested++;
        if (BlockEntityCulling.wasTestedLastFrame(NEAR_CHEST)) nearTested++;
    }

    private String summary(String label) {
        return String.format(Locale.ROOT, "%s: %d samples, hidden culled %d, visible culled %d (reached the test %d), glowing culled %d, named culled %d, named tag-only %d, max culled/frame %d%n  blocks: hidden chest %d (tested %d), hidden sign %d, visible %d (tested %d), beacon %d (tested %d), near %d (tested %d)%n",
            label, samples, hiddenCulled, visibleCulled, visibleTested, glowCulled, namedCulled, namedTagOnly, frameCulledMax,
            hiddenChestCulled, blockTested, hiddenSignCulled, visibleBlockCulled, visibleBlocksTested, beaconCulled, beaconTested, nearCulled, nearTested);
    }

    private void checkBlocks(String label, boolean enabled) {
        expect(visibleBlockCulled == 0 && beaconCulled == 0 && nearCulled == 0, label + ": visible, global and nearby block entities must stay visible");
        if (enabled) {
            expect(hiddenChestCulled >= samples * 0.8 && hiddenSignCulled >= samples * 0.8, label + ": chest and sign behind wall must be culled");
            expect(blockTested >= samples * 0.8 && beaconTested >= samples * 0.8, label + ": chest and global beacon must reach the dispatcher");
            expect(visibleBlocksTested >= samples * 0.8 && nearTested >= samples * 0.8, label + ": visible and nearby objects must reach the dispatcher");
        } else {
            expect(hiddenChestCulled == 0 && hiddenSignCulled == 0, label + ": disabled block entity culling must preserve everything");
        }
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

    private void setXray(boolean enabled) throws ReflectiveOperationException {
        if (xray != null && (Boolean) xray.getClass().getMethod("isActive").invoke(xray) != enabled) {
            xray.getClass().getMethod("toggle").invoke(xray);
        }
    }

    private void restoreXray() {
        try { setXray(xrayOriginallyActive); }
        catch (Throwable t) { failures.add("could not restore FakeHax Xray: " + t); }
    }

    private void saveProfile(Minecraft client) {
        if (recording == null) return;
        try (Recording profile = recording) {
            Path file = client.gameDirectory.toPath().resolve("fellesoptimizations/smoke-" + runId + ".jfr");
            Files.createDirectories(file.getParent());
            profile.stop();
            profile.dump(file);
            report.append("JFR: ").append(file.toAbsolutePath()).append('\n');
        } catch (Exception e) { failures.add("could not save requested JFR recording: " + e); }
        finally { recording = null; }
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
        saveProfile(client);
        restoreXray();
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
        saveProfile(client);
        restoreXray();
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
