package dev.felle.optimizations.smoke;

import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.core.Tier;
import dev.felle.optimizations.culling.EntityBudget;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.HologramFastPath;
import dev.felle.optimizations.culling.ParticleCulling;
import dev.felle.optimizations.culling.SignSides;
import dev.felle.optimizations.culling.SignTextCulling;
import dev.felle.optimizations.render.DroppedItemLod;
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
        EXTRA_BUILD, EXTRA_WAIT, EXTRA_SAFE, EXTRA_PUSH, EXTRA_PUSH_DONE, EXTRA_VISUAL, EXTRA_RESTORE, PREGEN,
        COMMANDS, BENCH, RECORD, RECORD_STOP, RECORD_STOP_RESULT, PRESET, DONE }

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
    private static final BlockPos SIDE_SIGN = new BlockPos(5, Y, 0);
    private Entity hologram, droppedStack, pushPig;
    private long pushSkippedBefore, pushKeptBefore, lightHitsBefore, sidesBefore;
    private int particleCulledFrames, visibleParticleCulled, hiddenParticleCulled, signBackHidden, hologramFast;
    private int budgetCulledVisible, budgetCulledGlowing, ticksSkippedHidden, ticksSkippedVisible;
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
                } else stage = Stage.EXTRA_BUILD;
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
                stage = Stage.EXTRA_BUILD;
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
                ticksSkippedVisible = HiddenEntityTicks.wasSkipped(visible.getId()) ? 1 : 0;
                report.append(String.format(Locale.ROOT,
                    "visual extras: %d samples, budget hid visible pig %d, budget hid exempt/nearest %d, hidden pig tick skipped %d, visible pig tick skipped %d%n",
                    samples, budgetCulledVisible, budgetCulledGlowing, ticksSkippedHidden, ticksSkippedVisible));
                report.append(String.format(Locale.ROOT, "  distant signs +%d, item stacks reduced +%d (last count %d), governor distance %d, server simulation %d%n",
                    SignTextCulling.DISTANT_SKIPPED.get() - pushSkippedBefore, DroppedItemLod.REDUCED.get() - pushKeptBefore, DroppedItemLod.lastReducedCount,
                    ServerGovernor.currentDistance(), client.getSingleplayerServer().getPlayerList().getSimulationDistance()));
                expect(SignTextCulling.DISTANT_SKIPPED.get() > pushSkippedBefore, "distant sign text should be dropped with a 4-block limit");
                expect(DroppedItemLod.REDUCED.get() > pushKeptBefore && DroppedItemLod.lastReducedCount == 1, "the far stack should draw one model");
                expect(budgetCulledVisible >= samples * 0.8, "the budget of 2 should hide the third-nearest entity: " + budgetCulledVisible);
                expect(budgetCulledGlowing == 0, "the budget must keep glowing and the nearest entities");
                expect(ticksSkippedHidden == 1, "the hidden pig's client tick should be throttled");
                expect(ticksSkippedVisible == 0, "a visible mob's client tick must never be throttled");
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
                client.player.connection.sendCommand("fellesopt pregen 2");
                expect(Pregen.running(), "pregen command did not start");
                stage = Stage.PREGEN;
            }
            case PREGEN -> {
                if (Pregen.running()) return;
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
                client.player.connection.sendCommand("fellesopt preset apply");
                expect(!client.options.entityShadows().get(), "preset apply should turn entity shadows off");
                client.player.connection.sendCommand("fellesopt preset undo");
                expect(client.options.entityShadows().get(), "preset undo should restore entity shadows");
                client.options.entityShadows().set(shadows);
                expect(client.options.biomeBlendRadius().get() == blend, "preset undo should restore biome blend");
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
        for (Feature f : Features.ALL) {
            if (f.tier == Tier.SAFE) expect(f.active(), f.id + " is not active at the end: " + f.status());
            else expect(f.failure() == null && !f.runtimeEnabled(), f.id + " should be off again and unfailed at the end: " + f.status());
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
