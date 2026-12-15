package dev.felle.optimizations.smoke;

import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.core.Tier;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.EffectSetting;
import dev.felle.optimizations.diag.PerformancePreset;
import dev.felle.optimizations.compat.SodiumOptionsPage;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.client.config.structure.OptionPage;
import net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import java.util.Map;
import dev.felle.optimizations.culling.EntityBudget;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.HologramFastPath;
import dev.felle.optimizations.culling.ParticleCulling;
import dev.felle.optimizations.culling.SignSides;
import dev.felle.optimizations.culling.SignTextCulling;
import dev.felle.optimizations.render.CubeCulling;
import dev.felle.optimizations.render.DroppedItemLod;
import dev.felle.optimizations.render.ItemFaces;
import dev.felle.optimizations.render.ParticleLightCache;
import dev.felle.optimizations.sim.ClientPushSkip;
import dev.felle.optimizations.sim.HiddenEntityTicks;
import dev.felle.optimizations.sim.Pregen;
import dev.felle.optimizations.sim.ServerGovernor;
import dev.felle.optimizations.sim.WorkerPriority;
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
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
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

    private enum Stage { WAIT_TITLE, WAIT_WORLD, SETTLE, BUILD, WAIT_ENTITIES, SAMPLE_ON, SWITCH_OFF, SAMPLE_OFF, SWITCH_ON, SAMPLE_ON_AGAIN, BLOCK_ONLY, BREAKING, RESTORE_BREAKING, WALL_OPEN, WALL_RESTORE, XRAY_ON, XRAY_OFF,
        PIXEL_BUILD, PIXEL_SETTLE, PIXEL_CAPTURE_OFF, PIXEL_WAIT_OFF, PIXEL_CAPTURE_CONTROL, PIXEL_WAIT_CONTROL, PIXEL_FEATURE_ON, PIXEL_FEATURE_CAPTURE, PIXEL_FEATURE_WAIT, PIXEL_CAPTURE_ON, PIXEL_WAIT_ON, PIXEL_DISTANT,
        EXTRA_BUILD, EXTRA_WAIT, EXTRA_SAFE, EXTRA_PUSH, EXTRA_PUSH_DONE, EXTRA_VISUAL, EXTRA_RESTORE, PREGEN,
        COMMANDS, BENCH, RECORD, RECORD_STOP, RECORD_STOP_RESULT, PRESET, SETTINGS_UI, OPTIMIZED_UI, PARTICLES_UI,
        SETTINGS_DONE, OPACITY_RELOAD, OPACITY_RELOADED, DONE }

    private java.util.concurrent.CompletableFuture<Void> opacityReload;

    private Stage stage = Stage.WAIT_TITLE;
    private int ticks, wait, totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();
    private Entity hidden, visible, named, glowing;
    /**
     * What a server draws instead of a chest: a display entity whose model sits 9 blocks in front of the wall while the
     * entity itself is behind it, and a marker armor stand wearing one.
     */
    private Entity displayChest, markerChest;
    private int displayCulled, markerCulled, displayTested, markerTested;
    private int samples, hiddenCulled, visibleCulled, namedTagOnly, namedCulled, glowCulled, frameCulledMax, visibleTested;
    private static final BlockPos HIDDEN_CHEST = new BlockPos(14, Y, 6);
    private static final BlockPos HIDDEN_SIGN = new BlockPos(14, Y, -6);
    private static final BlockPos VISIBLE_CHEST = new BlockPos(4, Y, 6);
    private static final BlockPos VISIBLE_SIGN = new BlockPos(4, Y, -4);
    private static final BlockPos BEACON = new BlockPos(14, Y, -8);
    private static final BlockPos NEAR_CHEST = new BlockPos(1, Y + 1, 1);
    private int hiddenChestCulled, hiddenSignCulled, visibleBlockCulled, beaconCulled, nearCulled, blockTested, beaconTested, visibleBlocksTested, nearTested;
    private static final BlockPos SIDE_SIGN = new BlockPos(5, Y, 0);
    private Entity hologram, droppedStack, pushPig;
    private long pushSkippedBefore, pushKeptBefore, lightHitsBefore, sidesBefore;
    private int particleCulledFrames, visibleParticleCulled, hiddenParticleCulled, signBackHidden, hologramFast;
    private int budgetCulledVisible, budgetCulledGlowing, ticksSkippedHidden, ticksSkippedVisible;
    private Object xray;
    private boolean xrayOriginallyActive;
    private int savedDetailDistance;
    private boolean savedDistantItems;
    private long simplifiedBefore;
    private Recording recording;
    private List<Boolean> recordFeatureStates;
    private Path movingReport;
    private Map<String, String> optimizationBefore;
    private net.minecraft.client.gui.screens.Screen settingsScreen;

    private static final Identifier OPACITY_FIXTURE = Identifier.withDefaultNamespace("textures/item/diamond.png");

    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("fellesoptimizations.smoke")) return;
        if (dev.felle.optimizations.diag.ServerChunkTrace.available()) {
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STARTED.register(
                dev.felle.optimizations.diag.ServerChunkTrace::start);
        }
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
        if (++totalTicks > 20 * 60 * 12) { fail(client, "timed out in stage " + stage); return; }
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
                if (Boolean.getBoolean("fellesoptimizations.smoke.settingsOnly")) {
                    var before = PerformancePreset.currentSettings();
                    PerformancePreset.apply(PerformancePreset.Profile.EMERGENCY);
                    expect(!EffectSetting.PARTICLES.get(), "Optimize also works at the main menu");
                    PerformancePreset.undo();
                    expect(before.equals(PerformancePreset.currentSettings()), "main-menu optimization is fully reversible");
                    report.append("main-menu Optimize and Undo: checked\n");
                    for (var tier : dev.felle.optimizations.core.GraphicsTier.values()) {
                        var original = PerformancePreset.currentSettings();
                        PerformancePreset.applyTier(tier);
                        var applied = PerformancePreset.currentSettings();
                        expect(applied.get("renderDistance").equals(tier.settings().get("renderDistance")),
                            tier + " sets the view distance (" + applied.get("renderDistance") + ")");
                        expect(applied.get("particles").equals(tier.settings().get("particles")), tier + " sets the particles");
                        expect(applied.get("cloudStatus").equals(tier.settings().get("cloudStatus")), tier + " sets the clouds");
                        PerformancePreset.undo();
                        expect(original.equals(PerformancePreset.currentSettings()), tier + " is fully reversible");
                        report.append("graphics tier " + tier + ": applied and undone\n");
                    }
                }
                if (!Boolean.getBoolean("fellesoptimizations.smoke.settingsOnly")) {
                    for (Feature feature : Features.ALL) {
                        if (feature.tier.defaultOn && feature.runtimeSwitchable && feature.gateOpen()) {
                            feature.setRuntimeEnabled(true);
                        }
                    }
                }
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
                dev.felle.optimizations.diag.ClientChunkTrace.start();
                client.createWorldOpenFlows().createFreshLevel("FellesOptimizations-Smoke-" + runId, settings,
                    new WorldOptions(20261115L, false, false), WorldPresets::createNormalWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                if (Boolean.getBoolean("fellesoptimizations.smoke.settingsOnly")) {
                    stage = Stage.PRESET;
                    wait = 20;
                    return;
                }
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
                command(client, String.format(Locale.ROOT, "summon block_display 14.5 %d 9.5 {block_state:{Name:\"minecraft:chest\",Properties:{facing:\"south\"}},"
                    + "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],scale:[1f,1f,1f],translation:[-9f,0f,0f]}}", Y));
                command(client, String.format(Locale.ROOT, "summon armor_stand 14.5 %d -4.5 {NoGravity:1b,Marker:1b,Invisible:1b,equipment:{head:{id:'minecraft:chest'}}}", Y));
                stage = Stage.WAIT_ENTITIES;
                wait = 80;
            }
            case WAIT_ENTITIES -> {
                hidden = find(client, EntityTypes.PIG, 14.5, 0.5);
                visible = find(client, EntityTypes.PIG, 4.5, 2.5);
                glowing = find(client, EntityTypes.PIG, 14.5, 3.5);
                named = find(client, EntityTypes.ARMOR_STAND, 14.5, -2.5);
                displayChest = find(client, EntityTypes.BLOCK_DISPLAY, 14.5, 9.5);
                markerChest = find(client, EntityTypes.ARMOR_STAND, 14.5, -4.5);
                if (hidden == null || visible == null || glowing == null || named == null || displayChest == null || markerChest == null) {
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
                expect(displayCulled == 0, label + ": a display entity draws its model far from its position (a server's custom chest) and must never be culled (" + displayCulled + ")");
                expect(markerCulled == 0, label + ": a marker armor stand wearing a chest has no box and must never be culled (" + markerCulled + ")");
                expect(displayTested >= samples * 0.8 && markerTested >= samples * 0.8, label + ": the display chest and the marker stand should reach the test ("
                    + displayTested + ", " + markerTested + " of " + samples + ")");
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
                } else stage = Stage.PIXEL_BUILD;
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
                stage = Stage.PIXEL_BUILD;
            }
            case PIXEL_BUILD -> {
                // Armoured mannequins (vanilla's player-model entity) facing the camera, in front of the wall.
                String armour = "head:{id:\"minecraft:diamond_helmet\"},chest:{id:\"minecraft:diamond_chestplate\"},legs:{id:\"minecraft:diamond_leggings\"},feet:{id:\"minecraft:diamond_boots\"},";
                // No enchantment glint: it animates on the real clock, so two frames would never match.
                String hands = "mainhand:{id:\"minecraft:diamond_sword\"},offhand:{id:\"minecraft:totem_of_undying\"}";
                command(client, String.format(Locale.ROOT, "summon minecraft:mannequin 5.5 %d 1.0 {Rotation:[90f,0f],immovable:1b,hide_description:1b,equipment:{%s%s}}", Y, armour, hands));
                command(client, String.format(Locale.ROOT, "summon minecraft:mannequin 6.5 %d 3.0 {Rotation:[110f,0f],immovable:1b,hide_description:1b,equipment:{%s}}", Y, hands));
                command(client, String.format(Locale.ROOT, "summon minecraft:mannequin 5.0 %d 4.5 {Rotation:[60f,0f],immovable:1b,hide_description:1b,equipment:{%s%s}}", Y, armour, hands));
                stage = Stage.PIXEL_SETTLE;
                wait = 60;
            }
            case PIXEL_SETTLE -> {
                long mannequins = client.level.getEntities((Entity) null, new AABB(3, Y - 1, -1, 8, Y + 3, 6),
                    e -> e.getType() == EntityTypes.MANNEQUIN).size();
                expect(mannequins == 3, "three mannequins should be in front of the camera: " + mannequins);
                command(client, "tick freeze");
                setPixelFeatures(false);
                stage = Stage.PIXEL_CAPTURE_OFF;
                wait = 20;
            }
            case PIXEL_CAPTURE_OFF -> {
                capture(client);
                stage = Stage.PIXEL_WAIT_OFF;
            }
            case PIXEL_WAIT_OFF -> {
                if (captured == null) return;
                pixelsOff = captured;
                screenshot(client, "fellesopt-smoke-" + runId + "-pixel-off.png");
                stage = Stage.PIXEL_CAPTURE_CONTROL;
                wait = 20;
            }
            case PIXEL_CAPTURE_CONTROL -> {
                capture(client);
                stage = Stage.PIXEL_WAIT_CONTROL;
            }
            case PIXEL_WAIT_CONTROL -> {
                if (captured == null) return;
                // Same settings twice: anything that differs here is animation, and the test below would mean nothing.
                int control = compareCentre(pixelsOff, captured, capturedW, capturedH);
                report.append(String.format(Locale.ROOT, "pixel control (features off twice): %d differing pixels%n", control));
                expect(control == 0, "the pixel test scene is not static (" + control + " pixels changed with nothing switched)");
                pixelIndex = 0;
                stage = Stage.PIXEL_FEATURE_ON;
            }
            case PIXEL_FEATURE_ON -> {
                // One feature at a time, so a difference can be pinned to the feature that caused it.
                for (int i = 0; i < PIXEL_FEATURES.size(); i++) {
                    Feature f = PIXEL_FEATURES.get(i);
                    if (!f.setRuntimeEnabled(i == pixelIndex)) throw new IllegalStateException(f.id + " could not be switched: " + f.status());
                }
                stage = Stage.PIXEL_FEATURE_CAPTURE;
                wait = 20;
            }
            case PIXEL_FEATURE_CAPTURE -> {
                capture(client);
                stage = Stage.PIXEL_FEATURE_WAIT;
            }
            case PIXEL_FEATURE_WAIT -> {
                if (captured == null) return;
                Feature f = PIXEL_FEATURES.get(pixelIndex);
                int diff = compareCentre(pixelsOff, captured, capturedW, capturedH);
                report.append(String.format(Locale.ROOT, "pixel identity, %s alone: %d differing pixels%n", f.id, diff));
                if (diff != 0) screenshot(client, "fellesopt-smoke-" + runId + "-pixel-" + f.id + ".png");
                if (f.tier == Tier.SAFE) expect(diff == 0, f.id + " is SAFE and must not change a single pixel: " + diff + " differ");
                if (++pixelIndex < PIXEL_FEATURES.size()) {
                    stage = Stage.PIXEL_FEATURE_ON;
                    return;
                }
                culledBefore = CubeCulling.cubesCulled;
                quadsBefore = ItemFaces.quadsCulled;
                skippedBefore = CubeCulling.cubesSkipped;
                setPixelFeatures(true);
                stage = Stage.PIXEL_CAPTURE_ON;
                wait = 20;
            }
            case PIXEL_CAPTURE_ON -> {
                capture(client);
                stage = Stage.PIXEL_WAIT_ON;
            }
            case PIXEL_WAIT_ON -> {
                if (captured == null) return;
                screenshot(client, "fellesopt-smoke-" + runId + "-pixel-on.png");
                int diff = compareCentre(pixelsOff, captured, capturedW, capturedH);
                long culled = CubeCulling.cubesCulled - culledBefore, quads = ItemFaces.quadsCulled - quadsBefore, skipped = CubeCulling.cubesSkipped - skippedBefore;
                report.append(String.format(Locale.ROOT, "pixel identity, all three on: %d differing pixels; while on: %d cubes culled, %d item quads culled, %d empty cubes skipped%n",
                    diff, culled, quads, skipped));
                boolean allSafe = PIXEL_FEATURES.stream().allMatch(f -> f.tier == Tier.SAFE);
                if (allSafe) expect(diff == 0, "the SAFE model and item face skipping must not change a single pixel: " + diff + " differ");
                expect(culled > 0, "model back-face culling should have culled cubes on the mannequins");
                expect(quads > 0, "item back-face culling should have culled sword and totem quads");
                // Back to the tier defaults: VISUAL features (model back faces) must end the run switched off.
                for (Feature f : PIXEL_FEATURES) {
                    if (!f.setRuntimeEnabled(f.tier.defaultOn)) failures.add(f.id + " could not be restored to its default: " + f.status());
                }
                savedDetailDistance = Setting.DISTANT_DETAIL_DISTANCE.get();
                savedDistantItems = Features.DISTANT_ITEM_DETAIL.runtimeEnabled();
                Setting.DISTANT_DETAIL_DISTANCE.set(4);
                expect(Features.DISTANT_ITEM_DETAIL.setRuntimeEnabled(true), "could not enable distant flat items");
                simplifiedBefore = ItemFaces.quadsSimplified;
                stage = Stage.PIXEL_DISTANT;
                wait = 20;
            }
            case PIXEL_DISTANT -> {
                long simplified = ItemFaces.quadsSimplified - simplifiedBefore;
                report.append("Distant held-item edges omitted in the mannequin scene: ").append(simplified).append('\n');
                expect(simplified > 0, "distant item detail should simplify the equipped sword or totem");
                Features.DISTANT_ITEM_DETAIL.setRuntimeEnabled(savedDistantItems);
                Setting.DISTANT_DETAIL_DISTANCE.set(savedDetailDistance);
                command(client, "tick unfreeze");
                command(client, "kill @e[type=minecraft:mannequin]");
                stage = Stage.EXTRA_BUILD;
                wait = 20;
            }
            case EXTRA_BUILD -> {
                // Sign facing west (towards the camera) with text on both sides, a hologram and a full stack in view.
                command(client, "setblock 5 " + (Y - 1) + " 0 minecraft:stone");
                command(client, "setblock 5 " + Y + " 0 minecraft:oak_sign[rotation=4]{front_text:{messages:[\"Front\",\"\",\"\",\"\"]},back_text:{messages:[\"Back\",\"\",\"\",\"\"]}}");
                command(client, String.format(Locale.ROOT, "summon armor_stand 3.5 %d 3.5 {Invisible:1b,NoGravity:1b,Marker:1b,CustomName:\"Holo\",CustomNameVisible:1b}", Y));
                command(client, String.format(Locale.ROOT, "summon item 3.5 %d 1.5 {Item:{id:\"minecraft:stone\",count:64},NoGravity:1b,PickupDelay:32767,Age:-32768}", Y));
                stage = Stage.EXTRA_WAIT;
                wait = 40;
            }
            case EXTRA_WAIT -> {
                hologram = find(client, EntityTypes.ARMOR_STAND, 3.5, 3.5);
                droppedStack = find(client, EntityTypes.ITEM, 3.5, 1.5);
                if (hologram == null || droppedStack == null) return;
                expect(client.level.getBlockEntity(SIDE_SIGN) != null, "missing two-sided sign");
                ParticleCulling.trackCells = true;
                SignTextCulling.track = true;
                HologramFastPath.track = true;
                HologramFastPath.clearTracking();
                pushSkippedBefore = ClientPushSkip.SKIPPED.get();
                lightHitsBefore = ParticleLightCache.hits;
                sidesBefore = SignTextCulling.SIDES_SKIPPED.get();
                resetSamples();
                stage = Stage.EXTRA_SAFE;
                wait = 10;
            }
            case EXTRA_SAFE -> {
                spawnParticles(client);
                sample();
                sampleExtra(client);
                if (samples < 80) return;
                report.append(String.format(Locale.ROOT,
                    "safe extras: %d samples, particle culled in %d, visible particle blocks culled %d, hidden particle blocks culled %d, sign back hidden %d, hologram fast %d%n",
                    samples, particleCulledFrames, visibleParticleCulled, hiddenParticleCulled, signBackHidden, hologramFast));
                report.append(String.format(Locale.ROOT, "  push scans skipped +%d, light lookups reused +%d, sign sides skipped +%d%n",
                    ClientPushSkip.SKIPPED.get() - pushSkippedBefore, ParticleLightCache.hits - lightHitsBefore, SignTextCulling.SIDES_SKIPPED.get() - sidesBefore));
                expect(hiddenCulled >= samples * 0.8 && visibleCulled == 0, "entity culling must keep working next to the new features");
                expect(particleCulledFrames >= samples * 0.5, "particles behind the wall should be culled: " + particleCulledFrames + "/" + samples);
                expect(hiddenParticleCulled >= samples * 0.5, "the hidden particle cluster should be culled: " + hiddenParticleCulled);
                expect(visibleParticleCulled == 0, "particles in plain sight must never be culled: " + visibleParticleCulled);
                expect(ClientPushSkip.SKIPPED.get() > pushSkippedBefore, "client push scans should be skipped for mobs away from the player");
                expect(ParticleLightCache.hits > lightHitsBefore, "particle light lookups should be reused within a tick");
                expect(signBackHidden >= samples * 0.8, "the back text of the sign facing the camera should be dropped: " + signBackHidden);
                expect(SignTextCulling.SIDES_SKIPPED.get() > sidesBefore, "sign sides skipped counter");
                expect(HologramFastPath.seen(hologram.getId()), "the invisible named armour stand should take the hologram fast path");
                expect(!HologramFastPath.seen(named.getId()), "a visible armour stand must not take the hologram fast path");
                expect(WorkerPriority.lastLoweredCount() > 0, "background workers should be lowered: " + WorkerPriority.lastLoweredCount());
                screenshot(client, "fellesopt-smoke-" + runId + "-extras.png");
                pushKeptBefore = ClientPushSkip.KEPT.get();
                command(client, String.format(Locale.ROOT, "summon pig 0.5 %d 0.5 {NoAI:1b,NoGravity:1b,Silent:1b,Invulnerable:1b}", Y));
                stage = Stage.EXTRA_PUSH;
                wait = 30;
            }
            case EXTRA_PUSH -> {
                pushPig = find(client, EntityTypes.PIG, 0.5, 0.5);
                expect(pushPig != null, "pig on the player was not found");
                expect(ClientPushSkip.KEPT.get() > pushKeptBefore, "a mob touching the player must keep vanilla's push scan");
                command(client, String.format(Locale.ROOT, "kill @e[type=pig,x=0.5,y=%d,z=0.5,distance=..1]", Y));
                command(client, "tp @p 0.5 " + Y + " 0.5 -90 0");
                stage = Stage.EXTRA_PUSH_DONE;
                wait = 30;
            }
            case EXTRA_PUSH_DONE -> {
                if (Math.abs(client.player.getX() - 0.5) > 0.1 || Math.abs(client.player.getZ() - 0.5) > 0.1) {
                    command(client, "tp @p 0.5 " + Y + " 0.5 -90 0");
                    wait = 20;
                    return;
                }
                // VISUAL and AGGRESSIVE features, switched on for this stage only with settings that trigger them here.
                for (Feature f : List.of(Features.SIGN_TEXT_DISTANCE, Features.DROPPED_ITEM_LOD, Features.ENTITY_BUDGET,
                    Features.HIDDEN_ENTITY_TICKS, Features.SERVER_GOVERNOR)) {
                    expect(f.setRuntimeEnabled(true), f.id + " could not be switched on at runtime: " + f.status());
                }
                Setting.SIGN_TEXT_DISTANCE.set(4);
                Setting.ITEM_LOD_DISTANCE.set(2);
                Setting.ENTITY_BUDGET.set(2);
                Setting.HIDDEN_TICK_DISTANCE.set(4);
                HiddenEntityTicks.track = true;
                HiddenEntityTicks.clearTracking();
                pushSkippedBefore = SignTextCulling.DISTANT_SKIPPED.get();
                pushKeptBefore = DroppedItemLod.REDUCED.get();
                resetSamples();
                stage = Stage.EXTRA_VISUAL;
                wait = 20;
            }
            case EXTRA_VISUAL -> {
                sample();
                if (EntityBudget.wasCulledLastFrame(visible.getId())) budgetCulledVisible++;
                if (EntityBudget.wasCulledLastFrame(glowing.getId()) || EntityBudget.wasCulledLastFrame(droppedStack.getId())) budgetCulledGlowing++;
                if (samples < 60) return;
                ticksSkippedHidden = HiddenEntityTicks.wasSkipped(hidden.getId()) ? 1 : 0;
                // The hologram stand is a drawn living entity in this stage (the budget of 2 keeps it), 4.5 blocks away.
                ticksSkippedVisible = HiddenEntityTicks.wasSkipped(hologram.getId()) ? 1 : 0;
                report.append(String.format(Locale.ROOT,
                    "visual extras: %d samples, budget hid visible pig %d, budget hid exempt/nearest %d, hidden pig tick skipped %d, drawn hologram tick skipped %d%n",
                    samples, budgetCulledVisible, budgetCulledGlowing, ticksSkippedHidden, ticksSkippedVisible));
                report.append(String.format(Locale.ROOT, "  distant signs +%d, item stacks reduced +%d (last count %d), governor distance %d, server simulation %d%n",
                    SignTextCulling.DISTANT_SKIPPED.get() - pushSkippedBefore, DroppedItemLod.REDUCED.get() - pushKeptBefore, DroppedItemLod.lastReducedCount,
                    ServerGovernor.currentDistance(), client.getSingleplayerServer().getPlayerList().getSimulationDistance()));
                expect(SignTextCulling.DISTANT_SKIPPED.get() > pushSkippedBefore, "distant sign text should be dropped with a 4-block limit");
                expect(DroppedItemLod.REDUCED.get() > pushKeptBefore && DroppedItemLod.lastReducedCount == 1, "the far stack should draw one model");
                expect(budgetCulledVisible >= samples * 0.8, "the budget of 2 should hide the third-nearest entity: " + budgetCulledVisible);
                expect(budgetCulledGlowing == 0, "the budget must keep glowing and the nearest entities");
                expect(ticksSkippedHidden == 1, "the hidden pig's client tick should be throttled");
                expect(ticksSkippedVisible == 0, "a drawn mob's client tick must never be throttled");
                expect(Math.abs(hidden.getX() - 14.5) < 0.01, "a throttled mob must keep its position");
                int simulation = client.getSingleplayerServer().getPlayerList().getSimulationDistance();
                expect(ServerGovernor.currentDistance() == simulation, "the governor should be steering without lowering a fast world");
                expect(simulation == Math.max(2, client.options.simulationDistance().get()), "a fast world keeps the player's simulation distance");
                screenshot(client, "fellesopt-smoke-" + runId + "-visual.png");
                stage = Stage.EXTRA_RESTORE;
            }
            case EXTRA_RESTORE -> {
                for (Feature f : List.of(Features.SIGN_TEXT_DISTANCE, Features.DROPPED_ITEM_LOD, Features.ENTITY_BUDGET,
                    Features.HIDDEN_ENTITY_TICKS, Features.SERVER_GOVERNOR)) {
                    expect(f.setRuntimeEnabled(false), f.id + " could not be switched off");
                }
                for (Setting s : Setting.ALL) s.set(s.defaultValue);
                Pregen.lastFinished = -1;
                client.player.connection.sendCommand("fellesopt pregen 2");
                // Already-loaded chunks can finish on the server thread before this line runs.
                stage = Stage.PREGEN;
            }
            case PREGEN -> {
                if (Pregen.running(client.getSingleplayerServer()) || Pregen.lastFinished < 0) return;
                report.append("pregen: ").append(Pregen.lastFinished).append(" chunks\n");
                expect(Pregen.lastFinished == 25, "radius 2 pre-generation should finish 25 chunks: " + Pregen.lastFinished);
                stage = Stage.COMMANDS;
            }
            case COMMANDS -> {
                // Through the real chat path: Fabric routes client commands before anything reaches the server.
                expect(ClientCommands.getActiveDispatcher() != null && ClientCommands.getActiveDispatcher().getRoot().getChild("fellesopt") != null,
                    "/fellesopt is not registered");
                client.player.connection.sendCommand("fellesopt stats");
                client.player.connection.sendCommand("fellesopt jvm");
                expect(Bench.start(line -> report.append("bench: ").append(line).append('\n'),
                    List.of(Features.ENTITY_CULLING, Features.BLOCK_ENTITY_CULLING, Features.PARTICLE_CULLING, Features.PARTICLE_LIGHT_CACHE)),
                    "benchmark did not start");
                expect(!GameplayRecorder.start(5, line -> report.append("expected recording guard: ").append(line).append('\n')),
                    "gameplay capture must not overlap an automatic on/off benchmark");
                stage = Stage.BENCH;
            }
            case BENCH -> {
                if (Bench.running()) {
                    spawnParticles(client);
                    return;
                }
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
                stage = Stage.PRESET;
            }
            case PRESET -> {
                boolean shadows = client.options.entityShadows().get();
                int blend = client.options.biomeBlendRadius().get();
                client.options.entityShadows().set(true);
                client.player.connection.sendCommand("fellesopt preset");
                client.player.connection.sendCommand("fellesopt preset apply emergency");
                expect(!client.options.entityShadows().get(), "preset apply should turn entity shadows off");
                client.player.connection.sendCommand("fellesopt preset undo");
                expect(client.options.entityShadows().get(), "preset undo should restore entity shadows");
                client.options.entityShadows().set(shadows);
                expect(client.options.biomeBlendRadius().get() == blend, "preset undo should restore biome blend");
                checkParticleSettings(client);
                checkParticleLightScopes(client);
                checkMapUpdates(client);
                beginOpacityFixture(client);
                dev.felle.optimizations.diag.ClientChunkTrace.stop();
                var chunkTrace = dev.felle.optimizations.diag.ClientChunkTrace.report();
                expect(!chunkTrace.getFirst().contains("stopped. 0 installed,"), "chunk trace observed real packet installs");
                report.append(chunkTrace.getFirst()).append('\n');
                String sections = chunkTrace.stream().filter(line -> line.startsWith("p95 section reads")).findFirst().orElse("");
                expect(!sections.isEmpty() && !sections.contains("unavailable"), "client chunk trace observed section reads");
                report.append(sections).append('\n');
                if (dev.felle.optimizations.diag.ServerChunkTrace.available()) {
                    var server = client.getSingleplayerServer();
                    server.execute(() -> {
                        dev.felle.optimizations.diag.ServerChunkTrace.stop(server);
                        String summary = dev.felle.optimizations.diag.ServerChunkTrace.report(server);
                        client.execute(() -> {
                            expect(summary.contains("Packet construction p95") && !summary.contains("construction p95 unavailable"),
                                "server trace sampled real packet construction");
                            report.append(summary).append('\n');
                        });
                    });
                }
                optimizationBefore = PerformancePreset.currentSettings();
                var page = settingsPage("Performance");
                settingsScreen = VideoSettingsScreen.createScreen(null, page);
                client.gui.setScreen(settingsScreen);
                stage = Stage.SETTINGS_UI;
                wait = 20;
            }
            case SETTINGS_UI -> {
                expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE)
                    != dev.felle.optimizations.render.TextureOpacity.UNKNOWN, "static opacity metadata prepared in the background");
                screenshot(client, "fellesopt-smoke-" + runId + "-settings.png");
                // Pending UI edits must be applied before the undo snapshot is captured.
                var pending = (net.caffeinemc.mods.sodium.client.config.structure.StatefulOption<Integer>) ConfigManager.CONFIG.getOption(
                    Identifier.fromNamespaceAndPath("fellesoptimizations", "tuning/sign_text_distance"));
                pending.modifyValue(48);
                var expected = new java.util.LinkedHashMap<>(optimizationBefore);
                expected.put("setting.sign_text_distance", "48");
                optimizationBefore = Map.copyOf(expected);
                boolean shadowsBefore = client.options.entityShadows().get();
                SodiumOptionsPage.runPreset(settingsScreen, false);
                expect(EffectSetting.PARTICLES.get(), "Lossless preserves particle eligibility");
                expect(client.options.entityShadows().get() == shadowsBefore, "Lossless preserves the shadow setting");
                expect(!ConfigManager.CONFIG.anyOptionChanged(), "UI bindings refreshed after Optimize");
                // A repeated click must retain the original undo snapshot.
                PerformancePreset.apply(PerformancePreset.Profile.EMERGENCY);
                report.append("optimization: ").append(PerformancePreset.profileDescription()).append('\n');
                stage = Stage.OPTIMIZED_UI;
                wait = 20;
            }
            case OPTIMIZED_UI -> {
                screenshot(client, "fellesopt-smoke-" + runId + "-optimized.png");
                SodiumOptionsPage.runPreset(settingsScreen, true);
                expect(PerformancePreset.currentSettings().equals(optimizationBefore), "Optimize/Undo restores every covered setting, even after repeated clicks");
                expect(!PerformancePreset.canUndo(), "successful undo consumes snapshot");
                client.gui.setScreen(VideoSettingsScreen.createScreen(null, settingsPage("Particles")));
                stage = Stage.PARTICLES_UI;
                wait = 20;
            }
            case PARTICLES_UI -> {
                screenshot(client, "fellesopt-smoke-" + runId + "-particle-settings.png");
                stage = Stage.SETTINGS_DONE;
                wait = 20;
            }
            case SETTINGS_DONE -> {
                client.gui.setScreen(null);
                if (!Boolean.getBoolean("fellesopt.smoke.opacityReload")) {
                    finish(client);
                    return;
                }
                var previous = dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE);
                if (previous == dev.felle.optimizations.render.TextureOpacity.UNKNOWN) return;
                opacityReload = client.reloadResourcePacks();
                expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE)
                    == dev.felle.optimizations.render.TextureOpacity.UNKNOWN, "reload start withdraws already published opacity");
                stage = Stage.OPACITY_RELOAD;
            }
            case OPACITY_RELOAD -> {
                if (!opacityReload.isDone() || client.gui.overlay() != null) return;
                opacityReload.join();
                expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE)
                    == dev.felle.optimizations.render.TextureOpacity.UNKNOWN, "reload does not reuse the previous opacity map");
                stage = Stage.OPACITY_RELOADED;
                wait = 20;
            }
            case OPACITY_RELOADED -> {
                expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE)
                    != dev.felle.optimizations.render.TextureOpacity.UNKNOWN, "successful reload repopulates opacity metadata");
                report.append("opacity metadata withdraws and repopulates on resource reload\n");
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

    private OptionPage settingsPage(String name) {
        return ConfigManager.CONFIG.getModOptions().stream().filter(mod -> mod.configId().equals("fellesoptimizations"))
            .flatMap(mod -> mod.pages().stream()).filter(page -> page instanceof OptionPage && page.name().getString().equals(name))
            .map(page -> (OptionPage) page).findFirst().orElseThrow();
    }

    private void beginOpacityFixture(Minecraft client) {
        var texture = dev.felle.optimizations.render.TextureOpacity.UNKNOWN;
        client.getTextureManager().getTexture(OPACITY_FIXTURE); // Set up the already-registered vanilla texture precondition.
        dev.felle.optimizations.render.TextureOpacity.clear();
        expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE) == texture, "first metadata lookup defers");
        dev.felle.optimizations.render.TextureOpacity.clear();
        expect(dev.felle.optimizations.render.TextureOpacity.mapFor(OPACITY_FIXTURE) == texture, "clear invalidates pending publication");
    }

    private void checkParticleLightScopes(Minecraft client) {
        Feature feature = Features.PARTICLE_LIGHT_CACHE;
        boolean initial = feature.runtimeEnabled();
        boolean dynamic = FabricLoader.getInstance().isModLoaded("fellesvisuals")
            || FabricLoader.getInstance().isModLoaded("lambdynlights");
        BlockPos at = client.player.blockPosition();
        var near = new LightProbeParticle(client.level, at);
        var unloaded = new LightProbeParticle(client.level, at.offset(30_000_000, 0, 0));
        int baseLight = near.light();
        int unloadedLight = unloaded.light();
        try {
            feature.setRuntimeEnabled(true);
            boolean entered = ParticleLightCache.begin(client.level);
            expect(entered != dynamic, "particle light scope obeys known dynamic-light ownership");
            if (!entered) {
                expect(near.light() == baseLight, "dynamic-light owner leaves the original lookup in use");
                report.append("particle light: dynamic-light owner fallback checked\n");
                return;
            }
            long hits = ParticleLightCache.hits;
            long misses = ParticleLightCache.misses;
            try {
                expect(near.light() == baseLight && near.light() == baseLight, "the base particle hook preserves light");
                expect(ParticleLightCache.hits == hits + 1 && ParticleLightCache.misses == misses + 1,
                    "same extraction reuses the loaded particle's lookup");
                // ClientLevel.hasChunk always returns true in 26.3, even outside the loaded chunks.
                expect(unloaded.light() == unloadedLight, "the far probe keeps vanilla light outside the loaded area");
            } finally {
                ParticleLightCache.end();
            }
            long firstScopeMisses = ParticleLightCache.misses;
            if (ParticleLightCache.begin(client.level)) {
                try {
                    expect(near.light() == baseLight && ParticleLightCache.misses == firstScopeMisses + 1,
                        "second extraction in the same tick discards previous base light");
                } finally {
                    ParticleLightCache.end();
                }
            } else {
                expect(false, "second particle light scope began");
            }
        } finally {
            feature.setRuntimeEnabled(initial);
        }
        report.append("particle light: independent scopes checked in the same tick\n");
    }

    private static final class LightProbeParticle extends Particle {
        LightProbeParticle(ClientLevel level, BlockPos pos) {
            super(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        }

        int light() { return getLightCoords(0.0F); }

        @Override public ParticleRenderType getGroup() { return ParticleRenderType.NO_RENDER; }
    }

    private void checkParticleSettings(Minecraft client) {
        boolean master = EffectSetting.PARTICLES.get();
        boolean debris = EffectSetting.BLOCK_PARTICLES.get();
        boolean pickup = EffectSetting.ITEM_PICKUP.get();
        boolean flame = Boot.particleEnabled("minecraft:flame");
        try {
            Boot.persistEffect(EffectSetting.PARTICLES, true);
            Boot.persistParticle("minecraft:flame", false);
            var p = client.player.position();
            expect(client.particleEngine.createParticle(ParticleTypes.FLAME, p.x, p.y + 1, p.z, 0, 0, 0) == null,
                "disabled flame must not be allocated");
            expect(client.particleEngine.createParticle(ParticleTypes.SMOKE, p.x, p.y + 1, p.z, 0, 0, 0) != null,
                "unrelated smoke must still spawn");
            Boot.persistEffect(EffectSetting.PARTICLES, false);
            expect(client.particleEngine.createParticle(ParticleTypes.SMOKE, p.x, p.y + 1, p.z, 0, 0, 0) == null,
                "master off stops all registered particles");
            var direct = new net.minecraft.client.particle.ItemPickupParticle(client.level,
                new net.minecraft.client.renderer.entity.state.EntityRenderState(), client.player, p);
            expect(dev.felle.optimizations.render.ParticleSettings.blockDirect(direct), "master off also stops direct pickup particles");
            Boot.persistEffect(EffectSetting.PARTICLES, true);
            Boot.persistEffect(EffectSetting.ITEM_PICKUP, false);
            expect(dev.felle.optimizations.render.ParticleSettings.blockDirect(direct), "pickup switch blocks direct pickups independently");
            Boot.persistEffect(EffectSetting.ITEM_PICKUP, true);
            expect(!dev.felle.optimizations.render.ParticleSettings.blockDirect(direct), "pickup switch can re-enable direct pickups");
            Boot.persistEffect(EffectSetting.BLOCK_PARTICLES, false);
            var block = new net.minecraft.client.particle.TerrainParticle(client.level, p.x, p.y, p.z, 0, 0, 0,
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            expect(dev.felle.optimizations.render.ParticleSettings.blockDirect(block), "block debris switch blocks direct terrain particles");
            Boot.persistEffect(EffectSetting.BLOCK_PARTICLES, true);
            expect(!dev.felle.optimizations.render.ParticleSettings.blockDirect(block), "block debris can be re-enabled independently");
            expect(!Boot.particleEnabled("minecraft:flame"), "master toggle retains individual selections");
            Boot.persistParticle("minecraft:flame", true);
            expect(client.particleEngine.createParticle(ParticleTypes.FLAME, p.x, p.y + 1, p.z, 0, 0, 0) != null,
                "re-enabling particle type restores spawning");
            report.append("particle controls: selective blocking, master off, direct particles and re-enable checked\n");
        } finally {
            Boot.persistEffect(EffectSetting.PARTICLES, master);
            Boot.persistEffect(EffectSetting.BLOCK_PARTICLES, debris);
            Boot.persistEffect(EffectSetting.ITEM_PICKUP, pickup);
            Boot.persistParticle("minecraft:flame", flame);
            client.particleEngine.clearParticles();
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

    private volatile int[] captured;
    private volatile int capturedW, capturedH;
    private int[] pixelsOff;
    private long culledBefore, quadsBefore, skippedBefore;

    private static final List<Feature> PIXEL_FEATURES = List.of(Features.ITEM_BACKFACE_CULLING, Features.EMPTY_CUBE_SKIP, Features.MODEL_BACKFACE_CULLING);
    private int pixelIndex;

    private static void setPixelFeatures(boolean on) {
        for (Feature f : PIXEL_FEATURES) {
            if (!f.setRuntimeEnabled(on)) throw new IllegalStateException(f.id + " could not be switched " + (on ? "on" : "off") + ": " + f.status());
        }
    }

    /** Reads the main render target back into an int array (async; {@link #captured} is set when done). */
    private void capture(Minecraft client) {
        captured = null;
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try {
                int w = image.getWidth(), h = image.getHeight();
                int[] pixels = new int[w * h];
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) pixels[y * w + x] = image.getPixel(x, y);
                capturedW = w;
                capturedH = h;
                captured = pixels;
            } finally {
                image.close();
            }
        });
    }

    /** Differing pixels in the world area right of centre (away from chat, toasts, hotbar and FakeHax's text). */
    private static int compareCentre(int[] a, int[] b, int w, int h) {
        if (a.length != b.length) return Integer.MAX_VALUE;
        int diff = 0;
        for (int y = (int) (h * 0.2); y < (int) (h * 0.78); y++) {
            for (int x = (int) (w * 0.45); x < (int) (w * 0.92); x++) {
                if (a[y * w + x] != b[y * w + x]) diff++;
            }
        }
        return diff;
    }

    private void spawnParticles(Minecraft client) {
        if (totalTicks % 10 != 0) return;
        // A visible cluster in front of the wall and a hidden one behind it; smoke uses vanilla's base light lookup.
        command(client, String.format(Locale.ROOT, "particle minecraft:end_rod 4.5 %.1f -1.5 0.3 0.3 0.3 0 40 force", Y + 1.5));
        command(client, String.format(Locale.ROOT, "particle minecraft:end_rod 11.5 %.1f 8.5 0.3 0.3 0.3 0 40 force", Y + 1.5));
        command(client, String.format(Locale.ROOT, "particle minecraft:smoke 4.5 %.1f -1.5 0.3 0.3 0.3 0 20 force", Y + 1.5));
    }

    private void sampleExtra(Minecraft client) {
        if (ParticleCulling.lastFrameCulled() > 0) particleCulledFrames++;
        boolean visibleCell = false, hiddenCell = false;
        for (int x = 3; x <= 6; x++) for (int y = Y; y <= Y + 3; y++) for (int z = -3; z <= 0; z++) {
            if (ParticleCulling.wasCellCulledLastFrame(x, y, z)) visibleCell = true;
        }
        for (int x = 10; x <= 13; x++) for (int y = Y; y <= Y + 3; y++) for (int z = 7; z <= 10; z++) {
            if (ParticleCulling.wasCellCulledLastFrame(x, y, z)) hiddenCell = true;
        }
        if (visibleCell) visibleParticleCulled++;
        if (hiddenCell) hiddenParticleCulled++;
        if (SignTextCulling.lastDecision(SIDE_SIGN) == SignSides.BACK) signBackHidden++;
        if (HologramFastPath.seen(hologram.getId())) hologramFast++;
    }

    private void resetSamples() {
        samples = hiddenCulled = visibleCulled = namedTagOnly = namedCulled = glowCulled = frameCulledMax = visibleTested = 0;
        displayCulled = markerCulled = displayTested = markerTested = 0;
        particleCulledFrames = visibleParticleCulled = hiddenParticleCulled = signBackHidden = hologramFast = 0;
        budgetCulledVisible = budgetCulledGlowing = 0;
        hiddenChestCulled = hiddenSignCulled = visibleBlockCulled = beaconCulled = nearCulled = blockTested = beaconTested = 0;
        visibleBlocksTested = nearTested = 0;
    }

    private void sample() {
        samples++;
        if (EntityCulling.wasCulledLastFrame(hidden.getId())) hiddenCulled++;
        if (EntityCulling.wasCulledLastFrame(visible.getId())) visibleCulled++;
        if (EntityCulling.wasCulledLastFrame(glowing.getId())) glowCulled++;
        if (EntityCulling.wasCulledLastFrame(named.getId())) namedCulled++;
        if (EntityCulling.wasCulledLastFrame(displayChest.getId())) displayCulled++;
        if (EntityCulling.wasCulledLastFrame(markerChest.getId())) markerCulled++;
        if (EntityCulling.wasTestedLastFrame(displayChest.getId())) displayTested++;
        if (EntityCulling.wasTestedLastFrame(markerChest.getId())) markerTested++;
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

    private void checkMapUpdates(Minecraft client) {
        Feature feature = Features.MAP_COLOR_UPDATES;
        boolean wasEnabled = feature.runtimeEnabled();
        expect(feature.setRuntimeEnabled(true) && feature.active(), "map color feature can run");
        var manager = client.getMapTextureManager();
        var id = new net.minecraft.world.level.saveddata.maps.MapId(2_000_000_000);
        var data = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createForClient((byte) 0, false, client.level.dimension());
        var location = manager.prepareMapTexture(id, data);
        try {
            long conversions = dev.felle.optimizations.render.MapColorMirror.conversions();
            long uploads = dev.felle.optimizations.render.MapColorMirror.uploads();
            manager.update(id, data);
            manager.prepareMapTexture(id, data);
            expect(dev.felle.optimizations.render.MapColorMirror.conversions() == conversions
                && dev.felle.optimizations.render.MapColorMirror.uploads() == uploads, "unchanged map must skip conversions and upload");
            data.setColor(127, 127, (byte) 6);
            manager.update(id, data);
            manager.prepareMapTexture(id, data);
            expect(dev.felle.optimizations.render.MapColorMirror.conversions() == conversions + 1
                && dev.felle.optimizations.render.MapColorMirror.uploads() == uploads + 1, "one changed map pixel incurs one conversion");
            var texture = (net.minecraft.client.renderer.texture.DynamicTexture) client.getTextureManager().getTexture(location);
            int expected = net.minecraft.world.level.material.MapColor.getColorFromPackedId(6);
            expect(texture.getPixels().getPixel(127, 127) == expected, "map body matches the vanilla color conversion");
            report.append("map updates: unchanged image and one edge pixel checked\n");
        } finally {
            feature.setRuntimeEnabled(wasEnabled);
        }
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
        for (Feature f : Features.ALL) {
            if (f.tier == Tier.SAFE) {
                expect(f.runtimeEnabled() == Boot.configured(f), f.id + " setting was not restored: " + f.status());
            } else expect(f.failure() == null && !f.runtimeEnabled(), f.id + " should be off again and unfailed at the end: " + f.status());
        }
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
