package dev.felle.optimizations.smoke;

import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.hud.LocatorBarOptimizer;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import dev.felle.optimizations.render.gpu.GpuLane;
import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;
import java.util.ArrayList;
import java.util.List;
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
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.Mannequin;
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

    private enum Stage { WAIT_TITLE, WAIT_WORLD, ARENA, WARMUP, RECORD_FIGHT, FREEZE, PHASE_START, PHASE_RECORD, PHASE_WAIT,
        LOCATOR_OFF, LOCATOR_WAIT_OFF, LOCATOR_CONTROL, LOCATOR_WAIT_CONTROL, LOCATOR_ON, LOCATOR_WAIT_ON, FIGHT_ALL, FIGHT_ALL_WAIT,
        FIXED_EMPTY, FIXED_SPAWN, FIXED_RECORD, FIXED_WAIT, SHADOW_PARITY, DONE }

    private record Phase(String label, Runnable configure) {}

    private static final List<Phase> FROZEN_PHASES = List.of(
        new Phase("FROZEN, model/item face skipping, empty cubes and locator merge OFF",
            () -> set(false, Features.MODEL_BACKFACE_CULLING, Features.EMPTY_CUBE_SKIP, Features.ITEM_BACKFACE_CULLING, Features.LOCATOR_BAR_MERGE)),
        new Phase("FROZEN, SAFE defaults ON (item back faces, empty cubes, locator merge)",
            () -> set(true, Features.EMPTY_CUBE_SKIP, Features.ITEM_BACKFACE_CULLING, Features.LOCATOR_BAR_MERGE)),
        new Phase("FROZEN, SAFE + model_backface_culling (VISUAL)",
            () -> set(true, Features.MODEL_BACKFACE_CULLING)),
        new Phase("FROZEN, SAFE + model_backface_culling + distant_item_detail, distant_animation_half_rate, name_tag_distance, locator_bar_limit",
            () -> set(true, Features.DISTANT_ITEM_DETAIL, Features.DISTANT_ANIMATION, Features.NAME_TAG_DISTANCE, Features.LOCATOR_BAR_LIMIT)));

    private int phase;
    private final List<String> failures = new ArrayList<>();
    private volatile int[] captured;
    private volatile int capturedW, capturedH;
    private int[] locatorOff;
    private int locatorControl;
    private long mergedBefore;

    private static void set(boolean on, Feature... features) {
        for (Feature f : features) {
            if (!f.setRuntimeEnabled(on)) throw new IllegalStateException(f.id + " could not be switched " + (on ? "on" : "off") + ": " + f.status());
        }
    }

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

    private static int compareRegion(int[] a, int[] b, int w, int h, double x0, double x1, double y0, double y1) {
        if (a.length != b.length) return Integer.MAX_VALUE;
        int diff = 0;
        for (int y = (int) (h * y0); y < (int) (h * y1); y++) {
            for (int x = (int) (w * x0); x < (int) (w * x1); x++) if (a[y * w + x] != b[y * w + x]) diff++;
        }
        return diff;
    }

    private Stage stage = Stage.WAIT_TITLE;
    private int wait, totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private Recording recording;
    private long entitySum, entitySamples, culledSum, playersInView;
    private int bots = Integer.getInteger("fellesoptimizations.profile.bots", 250);
    private static final boolean FIXED_CROWD = Boolean.getBoolean("fellesoptimizations.profile.fixedCrowd");
    private static final boolean FIXED_TRIM_OUTLINE = FIXED_CROWD && Boolean.getBoolean("fellesoptimizations.profile.modelAudit")
        && "trim-outline".equals(System.getenv("FELLES_AUDIT_VARIANT"));
    /** Compares the sun-shadowed crowd with shadow-pass instancing off and on (needs FellesVisuals Better Shadows). */
    private static final boolean SHADOW_PARITY = FIXED_CROWD && Boolean.getBoolean("fellesoptimizations.profile.shadowParity");
    /** The switch the comparison flips: "true" is the reference side, "false" the side under test. */
    private static final String PARITY_PROPERTY = System.getProperty("fellesoptimizations.profile.parityProperty",
        "fellesopt.disableShadowInstancing");
    private static final int COLUMNS = 16;
    private int parityStep;
    private int[] shadowOffA, shadowOffB;
    private long shadowSubmitsBefore;
    private static final int FIXED_COUNT = Math.clamp(Integer.getInteger("fellesoptimizations.profile.bots", 192), 0, 250);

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
        if (++totalTicks > 20 * 60 * 9) throw new IllegalStateException("timed out in " + stage);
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
                playerCommand(client, "time set " + (SHADOW_PARITY ? 2500 : 6000));
                playerCommand(client, "weather clear");
                stage = Stage.ARENA;
                wait = 60;
            }
            case ARENA -> {
                if (FIXED_CROWD) {
                    playerCommand(client, "gamemode spectator");
                    stage = Stage.FIXED_EMPTY;
                    wait = 300;
                    return;
                }
                playerCommand(client, "botffa diamond t3 " + bots + " 48 true");
                playerCommand(client, "gamemode spectator");
                stage = Stage.WARMUP;
                wait = 20 * 25;
            }
            case FIXED_EMPTY -> {
                if (!GameplayRecorder.start(10, LOG::info)) throw new IllegalStateException("empty recording did not start");
                stage = Stage.FIXED_SPAWN;
            }
            case FIXED_SPAWN -> {
                if (GameplayRecorder.busy()) return;
                append("Empty scene", client);
                report.append("Crowd equipment: ").append(FIXED_TRIM_OUTLINE ? "trimmed glint chests and glowing" : "ordinary diamond").append('\n');
                // FellesVisuals reflects entities off an iron floor.
                if (SHADOW_PARITY && PARITY_LANE == GpuLane.REFLECTION) {
                    playerCommand(client, "fill -40 " + (ground - 1) + " -20 10 " + (ground - 1) + " 20 minecraft:iron_block");
                }
                spawnFixedCrowd(client);
                playerCommand(client, "tick freeze");
                stage = SHADOW_PARITY ? Stage.SHADOW_PARITY : Stage.FIXED_RECORD;
                wait = 400;
            }
            case SHADOW_PARITY -> shadowParity(client);
            case FIXED_RECORD -> {
                int count = 0;
                for (var entity : client.level.entitiesForRendering()) {
                    if (!(entity instanceof Mannequin mannequin)) continue;
                    count++;
                    if (FIXED_TRIM_OUTLINE) {
                        var chest = mannequin.getItemBySlot(EquipmentSlot.CHEST);
                        if (!chest.has(DataComponents.TRIM) || !chest.hasFoil() || !mannequin.isCurrentlyGlowing()) {
                            throw new IllegalStateException("Trim, foil or glow did not reach the audit fixture");
                        }
                    }
                }
                if (count != FIXED_COUNT) throw new IllegalStateException("expected " + FIXED_COUNT + " mannequins, saw " + count);
                if (phase == 0) Screenshot.grab(client.gameDirectory, "fixed-crowd-" + runId + ".png", client.gameRenderer.mainRenderTarget(), 1, m -> {});
                HumanoidRenderAudit.reportAndReset();
                if (Boolean.getBoolean("fellesopt.gpuInstancedItems")) GpuInstancedItemRenderer.instance().summaryAndReset();
                if (!GameplayRecorder.start(15, LOG::info)) throw new IllegalStateException("crowd recording did not start");
                stage = Stage.FIXED_WAIT;
            }
            case FIXED_WAIT -> {
                sampleEntities(client);
                if (GameplayRecorder.busy()) return;
                append("Fixed crowd " + (phase + 1), client);
                report.append(HumanoidRenderAudit.reportAndReset());
                if (Boolean.getBoolean("fellesopt.gpuInstancedItems")) report.append(GpuInstancedItemRenderer.instance().summaryAndReset());
                report.append(String.format(Locale.ROOT, "Mean entities tested %.1f, culled %.1f%n",
                    (double) entitySum / entitySamples, (double) culledSum / entitySamples));
                entitySamples = entitySum = culledSum = 0;
                if (++phase == 3) finish(client, 0);
                else stage = Stage.FIXED_RECORD;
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
                HumanoidRenderAudit.reportAndReset();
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
                report.append(HumanoidRenderAudit.reportAndReset());
                report.append(String.format(Locale.ROOT, "  entities reaching the occlusion test per frame: %.1f; culled per frame: %.1f; players in level: %d%n",
                    entitySum / (double) Math.max(1, entitySamples), culledSum / (double) Math.max(1, entitySamples), playersInView));
                report.append("JFR: ").append(jfr.toAbsolutePath()).append('\n');
                entitySum = entitySamples = culledSum = 0;
                playerCommand(client, "tick freeze");
                stage = Stage.FREEZE;
                wait = 100;
            }
            case FREEZE -> {
                // Same frozen scene three times: new face/merge features off, the SAFE defaults, then plus the opt-in levels.
                phase = 0;
                stage = Stage.PHASE_START;
            }
            case PHASE_START -> {
                FROZEN_PHASES.get(phase).configure().run();
                stage = Stage.PHASE_RECORD;
                wait = 40;
            }
            case PHASE_RECORD -> {
                HumanoidRenderAudit.reportAndReset();
                if (!GameplayRecorder.start(15, line -> LOG.info("record: {}", line))) throw new IllegalStateException("phase recording did not start");
                stage = Stage.PHASE_WAIT;
            }
            case PHASE_WAIT -> {
                sampleEntities(client);
                if (GameplayRecorder.busy()) return;
                append(FROZEN_PHASES.get(phase).label(), client);
                report.append(HumanoidRenderAudit.reportAndReset());
                if (++phase < FROZEN_PHASES.size()) {
                    stage = Stage.PHASE_START;
                    return;
                }
                set(false, Features.DISTANT_ITEM_DETAIL, Features.DISTANT_ANIMATION, Features.NAME_TAG_DISTANCE, Features.LOCATOR_BAR_LIMIT);
                set(false, Features.LOCATOR_BAR_MERGE);
                stage = Stage.LOCATOR_OFF;
                wait = 20;
            }
            case LOCATOR_OFF -> {
                capture(client);
                stage = Stage.LOCATOR_WAIT_OFF;
            }
            case LOCATOR_WAIT_OFF -> {
                if (captured == null) return;
                locatorOff = captured;
                stage = Stage.LOCATOR_CONTROL;
                wait = 20;
            }
            case LOCATOR_CONTROL -> {
                // Same settings again: if the bar area still changes, the scene is not steady enough to judge the merge.
                capture(client);
                stage = Stage.LOCATOR_WAIT_CONTROL;
            }
            case LOCATOR_WAIT_CONTROL -> {
                if (captured == null) return;
                locatorControl = compareRegion(locatorOff, captured, capturedW, capturedH, 0.28, 0.72, 0.84, 0.95);
                locatorOff = captured;
                mergedBefore = LocatorBarOptimizer.iconsMerged;
                set(true, Features.LOCATOR_BAR_MERGE);
                stage = Stage.LOCATOR_ON;
                wait = 20;
            }
            case LOCATOR_ON -> {
                capture(client);
                stage = Stage.LOCATOR_WAIT_ON;
            }
            case LOCATOR_WAIT_ON -> {
                if (captured == null) return;
                int diff = compareRegion(locatorOff, captured, capturedW, capturedH, 0.28, 0.72, 0.84, 0.95);
                int whole = compareRegion(locatorOff, captured, capturedW, capturedH, 0.0, 1.0, 0.0, 1.0);
                report.append(String.format(Locale.ROOT, "locator bar merge: %d differing pixels in the bar area (%d in the whole frame; control with merge off twice: %d), %d icons merged per frame now, %d merged in total during the check%n",
                    diff, whole, locatorControl, LocatorBarOptimizer.lastFrameMerged(), LocatorBarOptimizer.iconsMerged - mergedBefore));
                if (locatorControl != 0) report.append("locator bar merge pixel check inconclusive: the bar area changed with no setting changed\n");
                else if (diff != 0) failures.add("locator bar merge changed " + diff + " pixels in the bar area");
                Screenshot.grab(client.gameDirectory, "players-" + runId + "-frozen.png", client.gameRenderer.mainRenderTarget(), 1, m -> { });
                playerCommand(client, "tick unfreeze");
                set(true, Features.DISTANT_ITEM_DETAIL, Features.DISTANT_ANIMATION, Features.NAME_TAG_DISTANCE, Features.HIDDEN_ENTITY_TICKS);
                stage = Stage.FIGHT_ALL;
                wait = 100;
            }
            case FIGHT_ALL -> {
                recording = new Recording(Configuration.getConfiguration("profile"));
                recording.setName("players all " + runId);
                recording.start();
                HumanoidRenderAudit.reportAndReset();
                if (!GameplayRecorder.start(30, line -> LOG.info("record: {}", line))) throw new IllegalStateException("final recording did not start");
                stage = Stage.FIGHT_ALL_WAIT;
            }
            case FIGHT_ALL_WAIT -> {
                sampleEntities(client);
                if (GameplayRecorder.busy()) return;
                Path jfr = client.gameDirectory.toPath().resolve("fellesoptimizations/players-all-" + runId + ".jfr");
                recording.stop();
                recording.dump(jfr);
                recording.close();
                recording = null;
                append("FIGHT, everything on (SAFE defaults + distant_item_detail, distant_animation_half_rate, name_tag_distance, hidden_entity_ticks)", client);
                report.append(HumanoidRenderAudit.reportAndReset());
                report.append("JFR: ").append(jfr.toAbsolutePath()).append('\n');
                set(false, Features.DISTANT_ITEM_DETAIL, Features.DISTANT_ANIMATION, Features.NAME_TAG_DISTANCE, Features.HIDDEN_ENTITY_TICKS);
                playerCommand(client, "botffa stop");
                report.insert(0, (failures.isEmpty() ? "PASS" : "FAIL " + failures) + " FellesOptimizations players profile " + runId + "\n");
                finish(client, failures.isEmpty() ? 0 : 1);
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

    /** Fixed positions, equipment and camera for build-to-build comparisons independent of combat AI. */
    private void spawnFixedCrowd(Minecraft client) {
        var server = client.getSingleplayerServer();
        int y = ground;
        server.execute(() -> {
            var source = server.createCommandSourceStack().withSuppressedOutput();
            String trim = FIXED_TRIM_OUTLINE
                ? ",components:{'minecraft:trim':{material:'minecraft:gold',pattern:'minecraft:spire'},'minecraft:enchantment_glint_override':1b}"
                : "";
            String glow = FIXED_TRIM_OUTLINE ? "Glowing:1b," : "";
            String equipment = "mainhand:{id:'minecraft:diamond_sword'},offhand:{id:'minecraft:totem_of_undying'},"
                + "head:{id:'minecraft:diamond_helmet'},chest:{id:'minecraft:diamond_chestplate'" + trim + "},"
                + "legs:{id:'minecraft:diamond_leggings'},feet:{id:'minecraft:diamond_boots'}";
            for (int i = 0; i < FIXED_COUNT; i++) {
                int row = i / COLUMNS, col = i % COLUMNS;
                double x = -8.0 + 2.2 * row, z = (col - 7.5) * 1.6;
                int yaw = 75 + 10 * ((row + col) % 4);
                server.getCommands().performPrefixedCommand(source, String.format(Locale.ROOT,
                    "summon minecraft:mannequin %.2f %d %.2f {Rotation:[%df,0f],immovable:1b,hide_description:1b,%sequipment:{%s}}",
                    x, y, z, yaw, glow, equipment));
            }
        });
    }

    /** Which sibling lane the switch under test controls. */
    private static final GpuLane PARITY_LANE = PARITY_PROPERTY.contains("Reflection") ? GpuLane.REFLECTION : GpuLane.SUN_SHADOW;

    private static String reusedShadowStates() {
        try {
            return String.valueOf(Class.forName("dev.felle.visuals.lighting.EntitySunShadows")
                .getMethod("lastReusedStates").invoke(null));
        } catch (ReflectiveOperationException e) {
            return "unavailable (" + e.getClass().getSimpleName() + ")";
        }
    }

    private static long shadowSubmits() {
        return GpuInstancedItemRenderer.forLane(PARITY_LANE).submitsAdmitted()
            + GpuInstancedModelRenderer.forLane(PARITY_LANE).submitsAdmitted();
    }

    private void shadowParity(Minecraft client) {
        switch (parityStep++) {
            case 0 -> {
                if (!client.gui.hud.isHidden()) client.gui.hud.toggle();
                client.options.glintSpeed().set(0.0); // glint scrolls on wall-clock time even while ticks are frozen
                System.setProperty(PARITY_PROPERTY, "true");
                wait = 60;
            }
            case 1 -> {
                shadowSubmitsBefore = shadowSubmits();
                capture(client);
                Screenshot.grab(client.gameDirectory, "shadow-parity-" + runId + "-off.png", client.gameRenderer.mainRenderTarget(), 1, m -> {});
                wait = 20;
            }
            case 2 -> {
                shadowOffA = captured;
                capture(client);
                wait = 20;
            }
            case 3 -> {
                shadowOffB = captured;
                report.append("shadow lane submits while off: ").append(shadowSubmits() - shadowSubmitsBefore).append('\n');
                report.append("reference side: reused player states ").append(reusedShadowStates()).append('\n');
                System.setProperty(PARITY_PROPERTY, "false");
                wait = 60;
            }
            case 4 -> {
                shadowSubmitsBefore = shadowSubmits();
                capture(client);
                Screenshot.grab(client.gameDirectory, "shadow-parity-" + runId + "-on.png", client.gameRenderer.mainRenderTarget(), 1, m -> {});
                wait = 20;
            }
            default -> {
                int[] on = captured;
                long used = shadowSubmits() - shadowSubmitsBefore;
                // The top fifth holds FakeHax's colour-cycling title text, which is not part of the world.
                int control = compareRegion(shadowOffA, shadowOffB, capturedW, capturedH, 0, 1, 0.2, 1);
                int difference = compareRegion(shadowOffB, on, capturedW, capturedH, 0, 1, 0.2, 1);
                report.append("shadow lane submits while on: ").append(used).append('\n');
                report.append("test side: reused player states ").append(reusedShadowStates())
                    .append(" (switch ").append(PARITY_PROPERTY).append(")\n");
                report.append(String.format(Locale.ROOT, "%dx%d world region: off-vs-off differing pixels %d, off-vs-on differing pixels %d%n",
                    capturedW, capturedH, control, difference));
                report.append("lane under test: ").append(PARITY_LANE).append('\n');
                report.append(GpuInstancedModelRenderer.forLane(PARITY_LANE).summaryAndReset());
                report.append(GpuInstancedItemRenderer.forLane(PARITY_LANE).summaryAndReset());
                if (used == 0) throw new IllegalStateException(PARITY_LANE + " lane never ran");
                finish(client, 0);
            }
        }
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
            Path file = client.gameDirectory.toPath().resolve(FIXED_CROWD ? "fixed-crowd-" + runId + ".txt" : "fellesoptimizations-players.txt");
            Files.writeString(file, report.toString(), StandardCharsets.UTF_8);
            LOG.info("Players profile written to {}:\n{}", file.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write players profile", e);
        }
        if (code == 0) client.stop();
        else Runtime.getRuntime().halt(code);
    }
}
