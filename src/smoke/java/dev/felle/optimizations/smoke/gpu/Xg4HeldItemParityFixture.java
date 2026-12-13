package dev.felle.optimizations.smoke.gpu;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * XG-3 / XG-4 live built-in {@code ItemFeatureRenderer} GPU instancing parity fixture (development-only).
 *
 * <p>Activated by {@code -Dfellesopt.xg4=true -Dfellesopt.gpuInstancedItems=true}. Exercises real mannequins holding
 * unfoiled swords &amp; totems, mixed-group enchanted/tinted fallback items in the same solid group, dropped flat and
 * thick items across stack counts 1/2/16/17/32/49/64, solid occluders, and resource reload. Verifies same-tick
 * {@code END_MAIN} color and {@code D32_FLOAT} depth parity against the vanilla CPU path.
 */
public final class Xg4HeldItemParityFixture implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptXG4");
    private static final boolean ENABLED = Boolean.getBoolean("fellesopt.xg4") || Boolean.getBoolean("fellesopt.xg5");
    private static final boolean MODELS_ACTIVE = Boolean.getBoolean("fellesopt.gpuInstancedModels");
    private static final int WORLD_Y = 200;

    private enum Stage {
        WAIT_TITLE, WAIT_WORLD, BUILD_SCENE, SETTLE,
        PRE_RELOAD_CAPTURE, RELOAD_START, RELOAD_WAIT, POST_RELOAD_CAPTURE, DONE
    }

    private record CaptureResult(int width, int height, byte[] colorBytes, byte[] depthBytes, String depthFormat) {}
    private record DepthDiffStats(int diffPixels, int gt2UlpPixels, int maxUlp, float maxAbs) {}

    private Stage stage = Stage.WAIT_TITLE;
    private int wait;
    private int totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();

    private volatile int captureStep;
    private volatile boolean captureDone;
    private CaptureResult seqRefA, seqRefB, seqCand;
    private CompletableFuture<Void> reloadFuture;

    @Override
    public void onInitializeClient() {
        if (!ENABLED) return;
        GpuInstancedItemRenderer.instance().setGpuTimestampsEnabled(true);
        if (MODELS_ACTIVE) GpuInstancedModelRenderer.instance().setGpuTimestampsEnabled(true);

        LevelRenderEvents.END_MAIN.register(context -> {
            int step = captureStep;
            if (step == 0) return;
            Minecraft mc = Minecraft.getInstance();
            switch (step) {
                case 1 -> {
                    seqRefA = captureSyncEndMain(mc);
                    captureStep = 2;
                }
                case 2 -> {
                    seqRefB = captureSyncEndMain(mc);
                    GpuInstancedItemRenderer.instance().setRuntimeActive(true);
                    if (MODELS_ACTIVE) {
                        GpuInstancedModelRenderer.instance().setRuntimeActive(true);
                    }
                    captureStep = 3;
                }
                case 3, 4, 5, 6 -> captureStep = step + 1;
                case 7 -> {
                    // Reset counters right before the measured frame so report reflects warm-cache steady state
                    GpuInstancedItemRenderer.instance().summaryAndReset();
                    if (MODELS_ACTIVE) {
                        GpuInstancedModelRenderer.instance().summaryAndReset();
                    }
                    captureStep = 8;
                }
                case 8 -> {
                    seqCand = captureSyncEndMain(mc);
                    captureStep = 0;
                    captureDone = true;
                }
                default -> captureStep = 0;
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (stage == Stage.DONE) return;
            try {
                tick(client);
            } catch (Throwable t) {
                LOG.error("XG-4 fixture error", t);
                failures.add("unhandled exception: " + t);
                finish(client);
            }
        });
    }

    private void tick(Minecraft client) {
        if (++totalTicks > 20 * 180) {
            failures.add("timed out in stage " + stage);
            finish(client);
            return;
        }
        if (client.player != null && stage.ordinal() >= Stage.BUILD_SCENE.ordinal()) {
            client.player.getAbilities().flying = true;
            client.player.setDeltaMovement(0, 0, 0);
            client.player.setYRot(-90f);
            client.player.setXRot(12f);
        }
        if (wait > 0) { wait--; return; }

        switch (stage) {
            case WAIT_TITLE -> {
                var screen = client.gui.screen();
                boolean title = screen instanceof TitleScreen || (screen != null && screen.getClass().getSimpleName().contains("TitleScreen"));
                if (!title || client.gui.overlay() != null) return;
                client.options.pauseOnLostFocus = false;
                client.options.renderDistance().set(6);
                client.options.enableVsync().set(false);
                client.options.framerateLimit().set(260);
                client.options.bobView().set(false);
                client.options.cloudStatus().set(CloudStatus.OFF);
                if (MODELS_ACTIVE) {
                    client.options.improvedTransparency().set(false);
                }
                var settings = new LevelSettings("FellesOpt XG4 " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows().createFreshLevel("FellesOpt-XG4-" + runId, settings,
                    new WorldOptions(20261206L, false, false), WorldPresets::createTestWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                stage = Stage.BUILD_SCENE;
                wait = 40;
            }
            case BUILD_SCENE -> {
                command(client, "time set 6000");
                command(client, "weather clear");
                command(client, "gamerule doDaylightCycle false");
                command(client, "gamerule doWeatherCycle false");
                // Solid floor + backdrop wall covering full FOV
                command(client, String.format(Locale.ROOT, "fill 2 %d -14 18 %d 14 minecraft:gray_concrete", WORLD_Y - 1, WORLD_Y - 1));
                command(client, String.format(Locale.ROOT, "fill 18 %d -16 18 %d 16 minecraft:gray_concrete", WORLD_Y - 1, WORLD_Y + 14));
                // Two intersecting occluder pillars
                command(client, String.format(Locale.ROOT, "fill 7 %d -2 7 %d -2 minecraft:stone", WORLD_Y, WORLD_Y + 2));
                command(client, String.format(Locale.ROOT, "fill 7 %d 2 7 %d 2 minecraft:stone", WORLD_Y, WORLD_Y + 2));
                spawnMixedCrowdAndDrops(client);
                if (!Boolean.getBoolean("fellesopt.xg4.noChests")) buildChests(client);
                command(client, String.format(Locale.ROOT, "tp @p 0.5 %d 0.5 -90 12", WORLD_Y + 2));
                command(client, "gamemode spectator");
                stage = Stage.SETTLE;
                wait = 60;
            }
            case SETTLE -> {
                command(client, "tick freeze");
                GpuInstancedItemRenderer.instance().setRuntimeActive(false);
                if (MODELS_ACTIVE) GpuInstancedModelRenderer.instance().setRuntimeActive(false);
                stage = Stage.PRE_RELOAD_CAPTURE;
                wait = 60;
            }
            case PRE_RELOAD_CAPTURE -> {
                if (captureStep == 0 && !captureDone) {
                    GpuInstancedItemRenderer.instance().setRuntimeActive(false);
                    if (MODELS_ACTIVE) GpuInstancedModelRenderer.instance().setRuntimeActive(false);
                    captureStep = 1;
                    return;
                }
                if (!captureDone) return;
                captureDone = false;

                var renderer = GpuInstancedItemRenderer.instance();
                long admitted = renderer.submitsAdmitted();
                long quadsElim = renderer.quadsEliminated();
                long vertsElim = renderer.verticesEliminated();
                long bytesAvoided = renderer.expandedBytesAvoided();
                long instBytes = renderer.instanceBytesUploaded();
                long draws = renderer.instancedDrawCalls();
                report.append(String.format(Locale.ROOT,
                    "Pre-reload live ItemFeatureRenderer: admitted=%d quads_eliminated=%d verts_eliminated=%d expanded_bytes_avoided=%d inst_bytes_uploaded=%d draws=%d%n",
                    admitted, quadsElim, vertsElim, bytesAvoided, instBytes, draws));
                if (admitted < 50) failures.add("too few real item submits admitted: " + admitted);
                if (quadsElim <= 0 || vertsElim <= 0) failures.add("no quads/vertices eliminated");
                if (renderer.disabledByError()) failures.add("GPU renderer disabled by error");

                checkParity("pre-reload", seqRefA, seqRefB, seqCand);
                report.append(renderer.summaryAndReset());
                if (MODELS_ACTIVE) {
                    var mr = GpuInstancedModelRenderer.instance();
                    if (mr.submitsAdmitted() < 150 || mr.quadsEliminated() <= 0) {
                        failures.add("too few model submits admitted (expected armor + trims + player skins >= 150): " + mr.submitsAdmitted());
                    }
                    report.append(mr.summaryAndReset());
                }

                stage = Stage.RELOAD_START;
                wait = 15;
            }
            case RELOAD_START -> {
                reloadFuture = client.reloadResourcePacks();
                stage = Stage.RELOAD_WAIT;
            }
            case RELOAD_WAIT -> {
                if (reloadFuture == null || !reloadFuture.isDone()) return;
                if (reloadFuture.isCompletedExceptionally()) {
                    failures.add("resource reload failed");
                    finish(client);
                    return;
                }
                GpuInstancedItemRenderer.instance().setRuntimeActive(false);
                if (MODELS_ACTIVE) GpuInstancedModelRenderer.instance().setRuntimeActive(false);
                stage = Stage.POST_RELOAD_CAPTURE;
                wait = 50;
            }
            case POST_RELOAD_CAPTURE -> {
                if (captureStep == 0 && !captureDone) {
                    GpuInstancedItemRenderer.instance().setRuntimeActive(false);
                    if (MODELS_ACTIVE) GpuInstancedModelRenderer.instance().setRuntimeActive(false);
                    captureStep = 1;
                    return;
                }
                if (!captureDone) return;
                captureDone = false;

                var renderer = GpuInstancedItemRenderer.instance();
                checkParity("post-reload", seqRefA, seqRefB, seqCand);
                long retiredLeft = renderer.ring().retiredBytes();
                report.append("Post-reload retired bytes remaining: ").append(retiredLeft).append('\n');
                report.append(renderer.summaryAndReset());
                if (retiredLeft != 0) failures.add("old-generation buffers did not retire to zero: " + retiredLeft);
                if (MODELS_ACTIVE) {
                    var mr = GpuInstancedModelRenderer.instance();
                    long modelRetiredLeft = mr.ring().retiredBytes();
                    report.append("Post-reload model retired bytes remaining: ").append(modelRetiredLeft).append('\n');
                    report.append(mr.summaryAndReset());
                    if (modelRetiredLeft != 0) failures.add("old-generation model buffers did not retire to zero: " + modelRetiredLeft);
                }
                finish(client);
            }
            case DONE -> {}
        }
    }

    /** Block-entity models: single, trapped and ender chests, an open one and a double, left of the crowd. */
    private void buildChests(Minecraft client) {
        String[] placements = {
            "6 %d -6 minecraft:chest[facing=east]",
            "9 %d -6 minecraft:trapped_chest[facing=south]",
            "12 %d -6 minecraft:ender_chest[facing=west]",
            "15 %d -6 minecraft:chest[facing=north]",
            "10 %d -8 minecraft:chest[facing=south]",
            "13 %d -8 minecraft:chest[facing=north,type=left]",
            "14 %d -8 minecraft:chest[facing=north,type=right]"};
        for (String placement : placements) {
            command(client, "setblock " + String.format(Locale.ROOT, placement, WORLD_Y));
        }
        var server = client.getSingleplayerServer();
        // Open the chest at (10, -8) the way a player would; the lid settles long before the world is frozen.
        server.execute(() -> server.overworld().blockEvent(new BlockPos(10, WORLD_Y, -8), Blocks.CHEST, 1, 1));
    }

    private void spawnMixedCrowdAndDrops(Minecraft client) {
        var server = client.getSingleplayerServer();
        server.execute(() -> {
            var source = server.createCommandSourceStack().withSuppressedOutput();
            // 32 real mannequins: 28 ordinary (diamond_sword + totem_of_undying) + 4 mixed-group fallback (glint sword + dyed leather chest)
            for (int i = 0; i < 32; i++) {
                int row = i / 8;
                int col = i % 8;
                double x = 5.5 + row * 2.2;
                double z = (col - 3.5) * 1.4;
                int yaw = 70 + 15 * ((row + col) % 4);
                boolean glintFallback = (col == 7);
                boolean dyeFallback = (col == 0 && row == 0);
                String mainhand = glintFallback
                    ? "{id:'minecraft:diamond_sword',components:{'minecraft:enchantment_glint_override':1b}}"
                    : "{id:'minecraft:diamond_sword'}";
                String offhand = dyeFallback
                    ? "{id:'minecraft:leather_chestplate',components:{'minecraft:dyed_color':255000}}"
                    : "{id:'minecraft:totem_of_undying'}";
                String head = glintFallback
                    ? "{id:'minecraft:diamond_helmet',components:{'minecraft:enchantment_glint_override':1b}}"
                    : (col == 1
                        ? "{id:'minecraft:diamond_helmet',components:{'minecraft:trim':{pattern:'minecraft:sentry',material:'minecraft:gold'}}}"
                        : "{id:'minecraft:diamond_helmet'}");
                String chest = glintFallback
                    ? "{id:'minecraft:diamond_chestplate',components:{'minecraft:enchantment_glint_override':1b}}"
                    : (col == 1
                        ? "{id:'minecraft:diamond_chestplate',components:{'minecraft:trim':{pattern:'minecraft:sentry',material:'minecraft:gold'}}}"
                        : "{id:'minecraft:diamond_chestplate'}");
                String equip = "mainhand:" + mainhand + ",offhand:" + offhand
                    + ",head:" + head + ",chest:" + chest
                    + ",legs:{id:'minecraft:diamond_leggings'},feet:{id:'minecraft:diamond_boots'}";
                server.getCommands().performPrefixedCommand(source, String.format(Locale.ROOT,
                    "summon minecraft:mannequin %.2f %d %.2f {Rotation:[%df,0f],immovable:1b,hide_description:1b,equipment:{%s}}",
                    x, WORLD_Y, z, yaw, equip));
            }
            // Dropped flat & thick items across vanilla stack thresholds 1, 2, 16, 17, 32, 49, 64
            int[] counts = { 1, 2, 16, 17, 32, 49, 64 };
            String[] items = { "minecraft:diamond_sword", "minecraft:totem_of_undying", "minecraft:diamond_block", "minecraft:oak_log" };
            for (int i = 0; i < counts.length; i++) {
                double z = (i - 3.0) * 1.1;
                String item = items[i % items.length];
                int count = item.equals("minecraft:diamond_sword") || item.equals("minecraft:totem_of_undying") ? 1 : counts[i];
                server.getCommands().performPrefixedCommand(source, String.format(Locale.ROOT,
                    "summon minecraft:item 4.2 %d.4 %.2f {NoGravity:1b,PickupDelay:32767s,Age:0s,Item:{id:'%s',count:%d}}",
                    WORLD_Y, z, item, count));
            }
        });
    }

    private void checkParity(String label, CaptureResult rA, CaptureResult rB, CaptureResult c) {
        int w = rA.width, h = rA.height;
        // Columns 0..6 (left/center 70% of viewport): excludes only the far-right glint column (glint scrolls by wall clock)
        // while covering all 28 unfoiled mannequins, dyed-leather fallback, all 7 dropped item stacks and stone occluders.
        int x0 = (int) (w * 0.08), x1 = (int) (w * 0.62);
        int y0 = (int) (h * 0.12), y1 = (int) (h * 0.88);

        int ctrlColorDiff = diffPixels(rA.colorBytes, rB.colorBytes, w, x0, x1, y0, y1, 0);
        int candColorDiff = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 0);
        int candColorDiffGt1 = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 1);

        DepthDiffStats ctrlDepth = diffDepth(rA.depthBytes, rB.depthBytes, w, x0, x1, y0, y1);
        DepthDiffStats candDepth = diffDepth(rB.depthBytes, c.depthBytes, w, x0, x1, y0, y1);

        int distinctColors = countDistinct(c.colorBytes, w, x0, x1, y0, y1);
        int distinctDepths = countDistinct(c.depthBytes, w, x0, x1, y0, y1);

        report.append(String.format(Locale.ROOT,
            "Parity [%s] (%dx%d region %d..%d x %d..%d, depth=%s, distinct_colors=%d, distinct_depths=%d): "
                + "ctrl_color_diff=%d cand_color_diff=%d cand_color_diff_gt1=%d "
                + "ctrl_depth_diff=%d cand_depth_diff=%d cand_depth_max_ulp=%d cand_depth_max_abs=%.3e%n",
            label, w, h, x0, x1, y0, y1, rA.depthFormat, distinctColors, distinctDepths,
            ctrlColorDiff, candColorDiff, candColorDiffGt1,
            ctrlDepth.diffPixels, candDepth.diffPixels, candDepth.maxUlp, candDepth.maxAbs));

        if (ctrlColorDiff != 0) failures.add(label + " off/off color control unstable: " + ctrlColorDiff);
        if (candColorDiff != 0) {
            StringBuilder cs = new StringBuilder();
            ByteBuffer ba = ByteBuffer.wrap(rB.depthBytes).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer bb = ByteBuffer.wrap(c.depthBytes).order(ByteOrder.LITTLE_ENDIAN);
            int shown = 0;
            for (int y = y0; y < y1 && shown < 20; y++) {
                for (int x = x0; x < x1 && shown < 20; x++) {
                    int idx = (y * w + x) * 4;
                    int ra = rB.colorBytes[idx] & 0xFF, ga = rB.colorBytes[idx + 1] & 0xFF, bca = rB.colorBytes[idx + 2] & 0xFF;
                    int rb = c.colorBytes[idx] & 0xFF, gb = c.colorBytes[idx + 1] & 0xFF, bcb = c.colorBytes[idx + 2] & 0xFF;
                    if (ra != rb || ga != gb || bca != bcb) {
                        float fa = Float.intBitsToFloat(ba.getInt(idx));
                        float fb = Float.intBitsToFloat(bb.getInt(idx));
                        cs.append(String.format(Locale.ROOT, "(%d,%d refRGB=%d,%d,%d candRGB=%d,%d,%d refD=%.7f candD=%.7f) ",
                            x, y, ra, ga, bca, rb, gb, bcb, fa, fb));
                        shown++;
                    }
                }
            }
            report.append("  ColorDiffSamples: ").append(cs).append('\n');
            failures.add(label + " color diff=" + candColorDiff + " (gt1=" + candColorDiffGt1 + ")");
        }
        if (ctrlDepth.diffPixels != 0) failures.add(label + " off/off depth control unstable: " + ctrlDepth.diffPixels);
        if (candDepth.maxAbs > 1e-6f) {
            StringBuilder samples = new StringBuilder();
            ByteBuffer ba = ByteBuffer.wrap(rB.depthBytes).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer bb = ByteBuffer.wrap(c.depthBytes).order(ByteOrder.LITTLE_ENDIAN);
            int shown = 0;
            for (int y = y0; y < y1 && shown < 8; y++) {
                for (int x = x0; x < x1 && shown < 8; x++) {
                    int idx = (y * w + x) * 4;
                    float fa = Float.intBitsToFloat(ba.getInt(idx));
                    float fb = Float.intBitsToFloat(bb.getInt(idx));
                    if (Math.abs(fa - fb) > 1e-4f) {
                        int ra = rB.colorBytes[idx] & 0xFF, ga = rB.colorBytes[idx + 1] & 0xFF, bca = rB.colorBytes[idx + 2] & 0xFF;
                        int rb = c.colorBytes[idx] & 0xFF, gb = c.colorBytes[idx + 1] & 0xFF, bcb = c.colorBytes[idx + 2] & 0xFF;
                        samples.append(String.format(Locale.ROOT, "(%d,%d refD=%.6f candD=%.6f refRGB=%d,%d,%d candRGB=%d,%d,%d) ",
                            x, y, fa, fb, ra, ga, bca, rb, gb, bcb));
                        shown++;
                    }
                }
            }
            report.append("  DepthDiffSamples: ").append(samples).append('\n');
            failures.add(label + " depth maxAbs=" + candDepth.maxAbs + " (maxUlp=" + candDepth.maxUlp + ")");
        }
    }

    private static int diffPixels(byte[] a, byte[] b, int width, int x0, int x1, int y0, int y1, int tol) {
        int diff = 0;
        for (int y = y0; y < y1; y++) {
            int row = y * width * 4;
            for (int x = x0; x < x1; x++) {
                int idx = row + x * 4;
                if (Math.abs((a[idx] & 0xFF) - (b[idx] & 0xFF)) > tol
                    || Math.abs((a[idx + 1] & 0xFF) - (b[idx + 1] & 0xFF)) > tol
                    || Math.abs((a[idx + 2] & 0xFF) - (b[idx + 2] & 0xFF)) > tol
                    || Math.abs((a[idx + 3] & 0xFF) - (b[idx + 3] & 0xFF)) > tol) {
                    diff++;
                }
            }
        }
        return diff;
    }

    private static DepthDiffStats diffDepth(byte[] a, byte[] b, int width, int x0, int x1, int y0, int y1) {
        ByteBuffer ba = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int diff = 0, gt2 = 0, maxUlp = 0;
        float maxAbs = 0f;
        for (int y = y0; y < y1; y++) {
            int row = y * width * 4;
            for (int x = x0; x < x1; x++) {
                int idx = row + x * 4;
                int bitsA = ba.getInt(idx), bitsB = bb.getInt(idx);
                if (bitsA != bitsB) {
                    diff++;
                    int ulp = Math.abs(bitsA - bitsB);
                    if (ulp > maxUlp) maxUlp = ulp;
                    if (ulp > 2) gt2++;
                    float abs = Math.abs(Float.intBitsToFloat(bitsA) - Float.intBitsToFloat(bitsB));
                    if (abs > maxAbs) maxAbs = abs;
                }
            }
        }
        return new DepthDiffStats(diff, gt2, maxUlp, maxAbs);
    }

    private static int countDistinct(byte[] a, int width, int x0, int x1, int y0, int y1) {
        HashSet<Integer> set = new HashSet<>();
        for (int y = y0; y < y1; y += 2) {
            int row = y * width * 4;
            for (int x = x0; x < x1; x += 2) {
                int idx = row + x * 4;
                int v = ((a[idx] & 0xFF) << 24) | ((a[idx + 1] & 0xFF) << 16) | ((a[idx + 2] & 0xFF) << 8) | (a[idx + 3] & 0xFF);
                set.add(v);
                if (set.size() >= 1000) return set.size();
            }
        }
        return set.size();
    }

    private static CaptureResult captureSyncEndMain(Minecraft client) {
        RenderTarget target = client.gameRenderer.mainRenderTarget();
        GpuTexture colorTex = target.getColorTexture();
        GpuTexture depthTex = target.getDepthTexture();
        int w = target.width, h = target.height;
        GL11C.glFinish();
        byte[] color = readTexture2D(colorTex, w, h, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE);
        byte[] depth = depthTex != null ? readTexture2D(depthTex, w, h, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT) : null;
        return new CaptureResult(w, h, color, depth, depthTex != null ? depthTex.getFormat().name() : "unavailable");
    }

    private static byte[] readTexture2D(GpuTexture tex, int w, int h, int glFormat, int glType) {
        int glId = ((com.mojang.renderpearl.backend.opengl.GlTexture) tex).glId();
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        ByteBuffer raw = MemoryUtil.memAlloc(w * h * 4);
        try {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glId);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, glFormat, glType, raw);
            byte[] copy = new byte[w * h * 4];
            raw.get(copy);
            return copy;
        } finally {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
            MemoryUtil.memFree(raw);
        }
    }

    private static void command(Minecraft client, String cmd) {
        var server = client.getSingleplayerServer();
        var uuid = client.player.getUUID();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayer(uuid);
            if (player != null) server.getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        });
    }

    private void finish(Minecraft client) {
        stage = Stage.DONE;
        String header = (failures.isEmpty() ? "PASS" : "FAIL " + failures) + " XG-4 Built-in Held/Dropped Item GPU Parity (" + runId + ")\n";
        report.insert(0, header);
        try {
            Path out = client.gameDirectory.toPath().resolve("xg4-held-item-parity-" + runId + ".txt");
            Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
            LOG.info("XG-4 report written to {}:\n{}", out.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write XG-4 report", e);
        }
        if (failures.isEmpty()) client.stop();
        else Runtime.getRuntime().halt(1);
    }
}
