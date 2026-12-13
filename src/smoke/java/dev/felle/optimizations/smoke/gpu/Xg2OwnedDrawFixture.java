package dev.felle.optimizations.smoke.gpu;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.InstancedItemPipeline;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * XG-2 owned two-buffer GPU instanced draw verification fixture (development-only, never shipped).
 *
 * <p>Activated by {@code -Dfellesopt.xg2=true}. Registers an owned {@link FeatureRendererType} via
 * {@link FeatureRendererRegistry}, submits real resolved vanilla sword and totem meshes via
 * {@code LevelRenderEvents.COLLECT_SUBMITS} into {@code SubmitRenderPhases.SOLID}, and compares:
 * <ul>
 *   <li>Reference vs Reference (off/off color &amp; depth stability control)</li>
 *   <li>Reference (expanded CPU vertices) vs Candidate (two-buffer persistent GPU mesh + stepped instance buffer)</li>
 *   <li>Resource reload generation invalidation, fenced retirement, and post-reload parity</li>
 * </ul>
 * Covers alternating non-identical poses, mirrored (negative-determinant) scale, nonuniform scale, varied light/overlay,
 * and intersecting solid world occluders.
 */
public final class Xg2OwnedDrawFixture implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptXG2");
    private static final boolean ENABLED = Boolean.getBoolean("fellesopt.xg2");
    private static final int WORLD_Y = 200;

    private enum Mode { OFF, REFERENCE, CANDIDATE }
    private enum Stage {
        WAIT_TITLE, WAIT_WORLD, BUILD_SCENE, SETTLE,
        PRE_RELOAD_SEQUENCE,
        RELOAD_START, RELOAD_WAIT,
        POST_RELOAD_SEQUENCE,
        DONE
    }

    public static final FeatureRendererType<OwnedItemSubmit> OWNED_TYPE =
        FeatureRendererType.create("fellesopt_xg2_owned_items");

    public record OwnedItemSubmit(
        List<BakedQuad> quads,
        PoseStack.Pose pose,
        int lightCoords,
        int overlayCoords,
        int argbColor
    ) implements SubmitNode {
        @Override
        public FeatureRendererType<? extends SubmitNode> featureType() {
            return OWNED_TYPE;
        }
    }

    private static volatile Mode mode = Mode.OFF;
    private static volatile long referenceExpandedVertices;
    private static volatile long candidateExpandedVertices;
    private static volatile long candidateGpuDraws;
    private static volatile long candidateInstancesDrawn;

    private static List<BakedQuad> swordQuads;
    private static List<BakedQuad> totemQuads;

    private Stage stage = Stage.WAIT_TITLE;
    private int wait;
    private int totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();

    // Same-tick 3-frame capture state machine driven inside LevelRenderEvents.END_MAIN
    // step: 0=idle, 1=set REF & wait 1 frame, 2=capture refA, 3=capture refB & switch CAND, 4=wait 1 frame, 5=capture cand
    private volatile int captureStep;
    private volatile boolean captureBatchDone;
    private CaptureResult seqRefA, seqRefB, seqCand;
    private CompletableFuture<Void> reloadFuture;

    private record CaptureResult(int width, int height, byte[] colorBytes, byte[] depthBytes, String depthFormat) {}

    @Override
    public void onInitializeClient() {
        if (!ENABLED) return;
        InstancedItemPipeline.ensureRegistered();
        GpuInstancedItemRenderer.instance().setGpuTimestampsEnabled(true);
        FeatureRendererRegistry.register(OWNED_TYPE, OwnedFeatureRenderer::new);

        LevelRenderEvents.COLLECT_SUBMITS.register(context -> {
            Mode currentMode = mode;
            if (currentMode == Mode.OFF) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) return;
            if (swordQuads == null || totemQuads == null) {
                resolveVanillaQuads(mc);
                if (swordQuads == null || totemQuads == null) return;
            }
            submitOwnedGrid(context.submitNodeCollector(), mc);
        });

        LevelRenderEvents.END_MAIN.register(context -> {
            int step = captureStep;
            if (step == 0) return;
            Minecraft mc = Minecraft.getInstance();
            switch (step) {
                case 1 -> {
                    // One full frame already rendered in REFERENCE mode -> capture refA
                    seqRefA = captureSyncEndMain(mc);
                    captureStep = 2;
                }
                case 2 -> {
                    // Second consecutive frame in REFERENCE mode -> capture refB, switch to CANDIDATE for next frame
                    seqRefB = captureSyncEndMain(mc);
                    candidateExpandedVertices = 0;
                    candidateGpuDraws = 0;
                    candidateInstancesDrawn = 0;
                    mode = Mode.CANDIDATE;
                    captureStep = 3;
                }
                case 3 -> {
                    // Next consecutive frame in CANDIDATE mode -> capture cand
                    seqCand = captureSyncEndMain(mc);
                    captureStep = 0;
                    captureBatchDone = true;
                }
                default -> captureStep = 0;
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (stage == Stage.DONE) return;
            try {
                tick(client);
            } catch (Throwable t) {
                LOG.error("XG-2 fixture error", t);
                failures.add("unhandled exception: " + t);
                finish(client);
            }
        });
    }

    private static void resolveVanillaQuads(Minecraft mc) {
        swordQuads = resolveItemQuads(mc, new ItemStack(Items.DIAMOND_SWORD));
        totemQuads = resolveItemQuads(mc, new ItemStack(Items.TOTEM_OF_UNDYING));
    }

    private static List<BakedQuad> resolveItemQuads(Minecraft mc, ItemStack stack) {
        ItemStackRenderState state = new ItemStackRenderState();
        mc.getItemModelResolver().updateForTopItem(state, stack, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, mc.level, null, 0);
        List<BakedQuad>[] found = new List[1];
        PoseStack ps = new PoseStack();
        SubmitNodeCollector capture = (SubmitNodeCollector) java.lang.reflect.Proxy.newProxyInstance(
            SubmitNodeCollector.class.getClassLoader(),
            new Class<?>[] { SubmitNodeCollector.class },
            (proxy, method, args) -> {
                if ("order".equals(method.getName())) return proxy;
                if ("submitItem".equals(method.getName()) && args != null) {
                    for (Object arg : args) {
                        if (arg instanceof ItemQuads quads && found[0] == null && !quads.solid().isEmpty()) {
                            found[0] = quads.solid();
                        }
                    }
                }
                return null;
            });
        state.submit(ps, capture, 0x00F000F0, OverlayTexture.NO_OVERLAY, 0);
        return found[0];
    }

    private static void submitOwnedGrid(SubmitNodeCollector collector, Minecraft mc) {
        var cam = mc.gameRenderer.mainCamera().position();
        // Fixed world anchor right in front of camera (0.5, WORLD_Y, 0.5) looking +X (yaw -90, pitch 0).
        double baseX = 5.5 - cam.x;
        double baseY = (WORLD_Y + 0.5) - cam.y;
        double baseZ = 0.5 - cam.z;

        // 16 instances with alternating meshes, rotations, translations, mirrored negative scale, nonuniform scale,
        // varied light levels, and hurt overlay. Several intersect the stone/diamond occluder pillars at x=5.5!
        for (int i = 0; i < 16; i++) {
            int row = i / 4;
            int col = i % 4;
            PoseStack ps = new PoseStack();
            ps.translate(baseX + (row - 1.5) * 0.9, baseY + (row - 1.5) * 0.55, baseZ + (col - 1.5) * 1.15);
            ps.mulPose(new Matrix4f()
                .rotateY((float) Math.toRadians(25f * i - 40f))
                .rotateX((float) Math.toRadians(15f * row - 20f))
                .rotateZ((float) Math.toRadians(10f * col)));

            if (i % 5 == 1) {
                // Mirrored (negative determinant) hand flip!
                ps.scale(-1.2f, 1.2f, 1.2f);
            } else if (i % 5 == 2) {
                // Nonuniform scale (untrusted normals -> shader normalization path!)
                ps.scale(1.4f, 0.85f, 1.15f);
            } else {
                ps.scale(1.25f, 1.25f, 1.25f);
            }

            List<BakedQuad> quads = (i % 2 == 0) ? swordQuads : totemQuads;
            int blockLight = ((i * 3) & 15) << 4;
            int skyLight = (15 - (row * 2)) << 20;
            int light = blockLight | skyLight;
            int overlay = (i % 7 == 0) ? OverlayTexture.pack(OverlayTexture.u(0.0f), OverlayTexture.v(true))
                : OverlayTexture.NO_OVERLAY;
            collector.submitCustom(SubmitRenderPhases.SOLID,
                new OwnedItemSubmit(quads, ps.last().copy(), light, overlay, 0xFFFFFFFF));
        }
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
            client.player.setXRot(0f);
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
                client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
                var settings = new LevelSettings("FellesOpt XG2 " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows().createFreshLevel("FellesOpt-XG2-" + runId, settings,
                    new WorldOptions(20261206L, false, false), WorldPresets::createTestWorldDimensions, client.gui.screen());
                stage = Stage.WAIT_WORLD;
            }
            case WAIT_WORLD -> {
                if (client.level == null || client.player == null || client.getSingleplayerServer() == null || client.gui.screen() != null) return;
                stage = Stage.BUILD_SCENE;
                wait = 40;
            }
            case BUILD_SCENE -> {
                // Dark stone backdrop behind the items + two intersecting occluder pillars at x=5 to test exact depth parity.
                command(client, "time set 6000");
                command(client, "weather clear");
                command(client, "gamerule doDaylightCycle false");
                command(client, "gamerule doWeatherCycle false");
                command(client, String.format(Locale.ROOT, "fill 9 %d -16 9 %d 16 minecraft:gray_concrete", WORLD_Y - 12, WORLD_Y + 14));
                command(client, String.format(Locale.ROOT, "fill 5 %d -1 5 %d -1 minecraft:diamond_block", WORLD_Y - 2, WORLD_Y + 3));
                command(client, String.format(Locale.ROOT, "fill 5 %d 1 5 %d 1 minecraft:gold_block", WORLD_Y - 2, WORLD_Y + 3));
                command(client, String.format(Locale.ROOT, "tp @p 0.5 %d 0.5 -90 0", WORLD_Y));
                command(client, "gamemode spectator");
                stage = Stage.SETTLE;
                wait = 60;
            }
            case SETTLE -> {
                command(client, "tick freeze");
                mode = Mode.REFERENCE;
                referenceExpandedVertices = 0;
                candidateExpandedVertices = 0;
                stage = Stage.PRE_RELOAD_SEQUENCE;
                wait = 60;
            }
            case PRE_RELOAD_SEQUENCE -> {
                if (captureStep == 0 && !captureBatchDone) {
                    mode = Mode.REFERENCE;
                    captureStep = 1;
                    return;
                }
                if (!captureBatchDone) return;
                captureBatchDone = false;

                long uploadsBeforeReload = GpuInstancedItemRenderer.instance().meshCache().uploads();
                int entriesBeforeReload = GpuInstancedItemRenderer.instance().meshCache().entryCount();
                report.append(String.format(Locale.ROOT,
                    "Pre-reload stats: ref_expanded_verts=%d cand_expanded_verts=%d cand_draws=%d cand_instances=%d mesh_uploads=%d cache_entries=%d%n",
                    referenceExpandedVertices, candidateExpandedVertices, candidateGpuDraws, candidateInstancesDrawn,
                    uploadsBeforeReload, entriesBeforeReload));
                if (referenceExpandedVertices <= 0) failures.add("reference mode did not emit vertices");
                if (candidateExpandedVertices != 0) failures.add("candidate mode emitted expanded vertices: " + candidateExpandedVertices);
                if (candidateGpuDraws <= 0 || candidateInstancesDrawn <= 0) failures.add("candidate mode did not execute GPU instanced draws");
                if (uploadsBeforeReload != 2) failures.add("expected exactly 2 static mesh uploads (sword + totem), saw " + uploadsBeforeReload);

                checkParity("pre-reload", seqRefA, seqRefB, seqCand);
                report.append(GpuInstancedItemRenderer.instance().summaryAndReset());

                // Run a few more candidate frames so GPU timestamps accumulate before reload.
                stage = Stage.RELOAD_START;
                wait = 10;
            }
            case RELOAD_START -> {
                swordQuads = null;
                totemQuads = null;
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
                mode = Mode.REFERENCE;
                stage = Stage.POST_RELOAD_SEQUENCE;
                wait = 50;
            }
            case POST_RELOAD_SEQUENCE -> {
                if (captureStep == 0 && !captureBatchDone) {
                    mode = Mode.REFERENCE;
                    captureStep = 1;
                    return;
                }
                if (!captureBatchDone) return;
                captureBatchDone = false;
                checkParity("post-reload", seqRefA, seqRefB, seqCand);
                long retiredLeft = GpuInstancedItemRenderer.instance().ring().retiredBytes();
                long totalUploads = GpuInstancedItemRenderer.instance().meshCache().uploads();
                report.append(String.format(Locale.ROOT,
                    "Post-reload stats: total_mesh_uploads=%d retired_bytes_remaining=%d%n",
                    totalUploads, retiredLeft));
                if (retiredLeft != 0) failures.add("old-generation buffers did not retire to zero: " + retiredLeft);
                if (totalUploads != 4) failures.add("expected 4 total static mesh uploads across 2 generations, saw " + totalUploads);
                report.append(GpuInstancedItemRenderer.instance().summaryAndReset());
                mode = Mode.OFF;
                finish(client);
            }
            case DONE -> {}
        }
    }

    private void checkParity(String label, CaptureResult rA, CaptureResult rB, CaptureResult c) {
        int w = rA.width, h = rA.height;
        // Center viewport covering the full item grid + intersecting pillars + backdrop (excluding any sky edge).
        int x0 = (int) (w * 0.15), x1 = (int) (w * 0.85);
        int y0 = (int) (h * 0.15), y1 = (int) (h * 0.85);

        int ctrlColorDiff = diffPixels(rA.colorBytes, rB.colorBytes, w, x0, x1, y0, y1, 4, 0);
        int candColorDiff = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 4, 0);
        int candColorDiffTol1 = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 4, 1);

        int distinctColors = countDistinctColors(c.colorBytes, w, x0, x1, y0, y1);
        int distinctDepths = c.depthBytes != null ? countDistinctDepths(c.depthBytes, w, x0, x1, y0, y1) : 0;

        DepthDiffStats ctrlDepth = (rA.depthBytes != null && rB.depthBytes != null)
            ? diffDepth(rA.depthBytes, rB.depthBytes, w, x0, x1, y0, y1) : new DepthDiffStats(-1, -1, 0, 0f);
        DepthDiffStats candDepth = (rB.depthBytes != null && c.depthBytes != null)
            ? diffDepth(rB.depthBytes, c.depthBytes, w, x0, x1, y0, y1) : new DepthDiffStats(-1, -1, 0, 0f);

        report.append(String.format(Locale.ROOT,
            "Parity [%s] (%dx%d region %d..%d x %d..%d, depth=%s, distinct_colors=%d, distinct_depths=%d): "
                + "ctrl_color_diff=%d cand_color_diff=%d cand_color_diff_gt1=%d "
                + "ctrl_depth_diff=%d cand_depth_diff=%d cand_depth_gt2ulp=%d cand_depth_max_ulp=%d cand_depth_max_abs=%.3e%n",
            label, w, h, x0, x1, y0, y1, rA.depthFormat, distinctColors, distinctDepths,
            ctrlColorDiff, candColorDiff, candColorDiffTol1,
            ctrlDepth.diffPixels, candDepth.diffPixels, candDepth.gt2UlpPixels, candDepth.maxUlp, candDepth.maxAbs));

        if (distinctColors < 20) failures.add(label + " scene has too few distinct colors (" + distinctColors + "); items may not be visible");
        if (distinctDepths < 10) failures.add(label + " depth buffer has too few distinct depths (" + distinctDepths + "); depth readback may be empty");
        if (ctrlColorDiff != 0) failures.add(label + " off/off color control unstable: " + ctrlColorDiff);
        if (candColorDiff != 0) failures.add(label + " color diff=" + candColorDiff + " (gt1=" + candColorDiffTol1 + ")");
        if (ctrlDepth.diffPixels > 0) failures.add(label + " off/off depth control unstable: " + ctrlDepth.diffPixels);
        if (candDepth.maxAbs > 1e-6f) failures.add(label + " depth maxAbs=" + candDepth.maxAbs + " (maxUlp=" + candDepth.maxUlp + ")");
    }

    private record DepthDiffStats(int diffPixels, int gt2UlpPixels, int maxUlp, float maxAbs) {}

    private static int countDistinctColors(byte[] a, int width, int x0, int x1, int y0, int y1) {
        var set = new java.util.HashSet<Integer>();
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

    private static int countDistinctDepths(byte[] a, int width, int x0, int x1, int y0, int y1) {
        var set = new java.util.HashSet<Integer>();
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

    private static int diffPixels(byte[] a, byte[] b, int width, int x0, int x1, int y0, int y1, int bpp, int maxChannelTol) {
        int diff = 0;
        for (int y = y0; y < y1; y++) {
            int row = y * width * bpp;
            for (int x = x0; x < x1; x++) {
                int idx = row + x * bpp;
                boolean mismatch = false;
                for (int c = 0; c < bpp; c++) {
                    int da = a[idx + c] & 0xFF;
                    int db = b[idx + c] & 0xFF;
                    if (Math.abs(da - db) > maxChannelTol) { mismatch = true; break; }
                }
                if (mismatch) diff++;
            }
        }
        return diff;
    }

    private static DepthDiffStats diffDepth(byte[] a, byte[] b, int width, int x0, int x1, int y0, int y1) {
        if (a.length != b.length) return new DepthDiffStats(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Float.POSITIVE_INFINITY);
        java.nio.ByteBuffer ba = java.nio.ByteBuffer.wrap(a).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int diff = 0, gt2 = 0, maxUlp = 0;
        float maxAbs = 0f;
        for (int y = y0; y < y1; y++) {
            int row = y * width * 4;
            for (int x = x0; x < x1; x++) {
                int idx = row + x * 4;
                int bitsA = ba.getInt(idx);
                int bitsB = bb.getInt(idx);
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

    private static CaptureResult captureSyncEndMain(Minecraft client) {
        RenderTarget target = client.gameRenderer.mainRenderTarget();
        GpuTexture colorTex = target.getColorTexture();
        GpuTexture depthTex = target.getDepthTexture();
        int w = target.width;
        int h = target.height;
        String depthFmt = depthTex != null ? depthTex.getFormat().name() : "unavailable";
        // Ensure all GPU commands for the world pass have completed before reading color & depth textures.
        org.lwjgl.opengl.GL11C.glFinish();
        byte[] colorBytes = readTexture2D(colorTex, w, h, org.lwjgl.opengl.GL11C.GL_RGBA, org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE);
        byte[] depthBytes = depthTex != null
            ? readTexture2D(depthTex, w, h, org.lwjgl.opengl.GL11C.GL_DEPTH_COMPONENT, org.lwjgl.opengl.GL11C.GL_FLOAT)
            : null;
        return new CaptureResult(w, h, colorBytes, depthBytes, depthFmt);
    }

    private static byte[] readTexture2D(GpuTexture tex, int w, int h, int glFormat, int glType) {
        try {
            int glId = ((com.mojang.renderpearl.backend.opengl.GlTexture) tex).glId();
            int prev = org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
            java.nio.ByteBuffer raw = org.lwjgl.system.MemoryUtil.memAlloc(w * h * 4);
            try {
                org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, glId);
                org.lwjgl.opengl.GL11C.glGetTexImage(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, 0, glFormat, glType, raw);
                byte[] copy = new byte[w * h * 4];
                raw.get(copy);
                return copy;
            } finally {
                org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, prev);
                org.lwjgl.system.MemoryUtil.memFree(raw);
            }
        } catch (Throwable t) {
            LOG.warn("OpenGL texture readback failed: {}", t.toString());
            return null;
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
        mode = Mode.OFF;
        String header = (failures.isEmpty() ? "PASS" : "FAIL " + failures) + " XG-2 Owned Two-Buffer GPU Draw (" + runId + ")\n";
        report.insert(0, header);
        try {
            Path out = client.gameDirectory.toPath().resolve("xg2-owned-draw-" + runId + ".txt");
            Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
            LOG.info("XG-2 report written to {}:\n{}", out.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write XG-2 report", e);
        }
        if (failures.isEmpty()) client.stop();
        else Runtime.getRuntime().halt(1);
    }

    /** Owned FeatureRenderer executing either conventional expanded reference OR two-buffer GPU instancing. */
    private static final class OwnedFeatureRenderer extends RenderTypeFeatureRenderer<OwnedItemSubmit> {
        private final QuadInstance quadInstance = new QuadInstance();
        private final List<GpuInstancedItemRenderer.PreparedBatch> groupBatches = new ArrayList<>();
        private boolean candidateActiveThisFrame;

        @Override
        public void beginPrepare(FeatureFrameContext ctx) {
            groupBatches.clear();
            candidateActiveThisFrame = (mode == Mode.CANDIDATE);
            if (candidateActiveThisFrame) {
                GpuInstancedItemRenderer.instance().beginFrame();
            }
        }

        @Override
        protected void buildGroup(FeatureFrameContext ctx, List<OwnedItemSubmit> submits) {
            if (candidateActiveThisFrame) {
                List<GpuInstancedItemRenderer.OwnedInstance> instances = new ArrayList<>(submits.size());
                for (OwnedItemSubmit s : submits) {
                    instances.add(new GpuInstancedItemRenderer.OwnedInstance(
                        s.quads(), s.pose(), s.lightCoords(), s.overlayCoords(), s.argbColor()));
                }
                GpuInstancedItemRenderer.PreparedBatch batch = GpuInstancedItemRenderer.instance().prepareOwnedBatch(instances);
                groupBatches.add(batch);
                if (batch != null) {
                    return; // Zero expanded vertices written!
                }
                // Fallback to reference if candidate could not prepare
            } else {
                groupBatches.add(null);
            }

            // Reference mode: exact vanilla putBakedQuad expansion into StagedVertexBuffer
            for (OwnedItemSubmit submit : submits) {
                quadInstance.setLightCoords(submit.lightCoords());
                quadInstance.setOverlayCoords(submit.overlayCoords());
                quadInstance.setColor(submit.argbColor());
                for (BakedQuad quad : submit.quads()) {
                    RenderType rt = quad.materialInfo().itemRenderType();
                    VertexConsumer vc = getVertexBuilder(rt);
                    vc.putBakedQuad(submit.pose(), quad, quadInstance);
                    if (candidateActiveThisFrame) candidateExpandedVertices += 4;
                    else referenceExpandedVertices += 4;
                }
            }
        }

        @Override
        public void finishPrepare(FeatureFrameContext ctx) {
            if (candidateActiveThisFrame) {
                GpuInstancedItemRenderer.instance().uploadFrame();
            }
        }

        @Override
        public void executeGroup(FeatureFrameContext ctx, OitStage oitStage, RenderPass pass,
                                 int groupIndex, List<OwnedItemSubmit> submits, boolean strictlyOrdered) {
            GpuInstancedItemRenderer.PreparedBatch batch =
                groupIndex < groupBatches.size() ? groupBatches.get(groupIndex) : null;
            if (batch != null) {
                if (GpuInstancedItemRenderer.instance().executeBatch(batch, oitStage, pass)) {
                    candidateGpuDraws += batch.drawCallCount();
                    candidateInstancesDrawn += batch.totalInstances();
                }
                return;
            }
            super.executeGroup(ctx, oitStage, pass, groupIndex, submits, strictlyOrdered);
        }

        @Override
        public void finishExecute(FeatureFrameContext ctx) {
            super.finishExecute(ctx);
            groupBatches.clear();
            if (candidateActiveThisFrame) {
                GpuInstancedItemRenderer.instance().finishFrame();
                candidateActiveThisFrame = false;
            }
        }
    }
}
