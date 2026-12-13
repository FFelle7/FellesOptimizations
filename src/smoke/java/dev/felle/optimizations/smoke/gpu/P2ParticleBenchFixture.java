package dev.felle.optimizations.smoke.gpu;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.Difficulty;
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
 * P2 GPU-expanded billboard particle parity and density benchmark fixture (development-only).
 *
 * <p>Activated by {@code -Dfellesopt.p2=true -Dfellesopt.gpuInstancedParticles=true}. Spawns deterministic dense
 * visible opaque particle clouds (256, 2,048, and 8,192 particles) in front of an occluder and backdrop, verifies
 * same-tick {@code END_MAIN} color and {@code D32_FLOAT} depth parity (CPU expansion vs GPU billboard expansion), and
 * runs counterbalanced timing windows comparing CPU expansion against GPU expansion.
 */
public final class P2ParticleBenchFixture implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptP2");
    private static final boolean ENABLED = Boolean.getBoolean("fellesopt.p2");
    private static final int WORLD_Y = 200;
    private static final int[] COHORTS = { 256, 2048, 8192, 16384 };

    private enum Stage {
        WAIT_TITLE, WAIT_WORLD, BUILD_SCENE, SETTLE,
        PARITY_SPAWN, PARITY_CAPTURE,
        BENCH_SETUP, BENCH_WARMUP, BENCH_MEASURE,
        DONE
    }

    private record CaptureResult(int width, int height, byte[] colorBytes, byte[] depthBytes, String depthFormat) {}

    private Stage stage = Stage.WAIT_TITLE;
    private int wait;
    private int totalTicks;
    private final String runId = Long.toString(System.currentTimeMillis(), 36);
    private final StringBuilder report = new StringBuilder();
    private final List<String> failures = new ArrayList<>();

    private volatile int captureStep;
    private volatile boolean captureDone;
    private CaptureResult seqRefA, seqRefB, seqCand;

    // Frame timing for density benchmark
    private int cohortIndex;
    private int benchPass; // 0=OFF, 1=ON, 2=ON, 3=OFF (ABBA counterbalanced!)
    private boolean recordingFrames;
    private long lastFrameNanos;
    private final long[] frameTimes = new long[16384];
    private int frameCount;
    private long measureEndNanos;
    private final double[] offP50 = new double[2];
    private final double[] offP95 = new double[2];
    private final double[] onP50 = new double[2];
    private final double[] onP95 = new double[2];

    @Override
    public void onInitializeClient() {
        if (!ENABLED) return;
        GpuInstancedParticleRenderer.instance().setGpuTimestampsEnabled(true);

        LevelRenderEvents.END_MAIN.register(context -> {
            if (recordingFrames) {
                long now = System.nanoTime();
                if (lastFrameNanos != 0 && frameCount < frameTimes.length) {
                    frameTimes[frameCount++] = now - lastFrameNanos;
                }
                lastFrameNanos = now;
                if (now >= measureEndNanos) {
                    recordingFrames = false;
                }
            }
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
                    GpuInstancedParticleRenderer.instance().summaryAndReset();
                    GpuInstancedParticleRenderer.instance().setRuntimeActive(true);
                    captureStep = 3;
                }
                case 3 -> {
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
                LOG.error("P2 fixture error", t);
                failures.add("unhandled exception: " + t);
                finish(client);
            }
        });
    }

    private void tick(Minecraft client) {
        if (++totalTicks > 20 * 240) {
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
                client.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
                client.options.improvedTransparency().set(false);
                client.options.bobView().set(false);
                client.options.cloudStatus().set(CloudStatus.OFF);
                // Turn off particle culling so 100% of spawned particles are measured identically in both arms.
                Features.PARTICLE_CULLING.setRuntimeEnabled(false);
                var settings = new LevelSettings("FellesOpt P2 " + runId, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
                client.createWorldOpenFlows().createFreshLevel("FellesOpt-P2-" + runId, settings,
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
                command(client, String.format(Locale.ROOT, "fill 14 %d -16 14 %d 16 minecraft:gray_concrete", WORLD_Y - 12, WORLD_Y + 14));
                // Intersecting occluder pillar inside the particle cloud for depth-test parity
                command(client, String.format(Locale.ROOT, "fill 7 %d 0 7 %d 0 minecraft:diamond_block", WORLD_Y - 2, WORLD_Y + 3));
                command(client, String.format(Locale.ROOT, "tp @p 0.5 %d 0.5 -90 0", WORLD_Y));
                command(client, "gamemode spectator");
                stage = Stage.SETTLE;
                wait = 50;
            }
            case SETTLE -> {
                command(client, "tick freeze");
                stage = Stage.PARITY_SPAWN;
                wait = 25;
            }
            case PARITY_SPAWN -> {
                spawnDeterministicCloud(client, 2048);
                GpuInstancedParticleRenderer.instance().setRuntimeActive(false);
                stage = Stage.PARITY_CAPTURE;
                wait = 10;
            }
            case PARITY_CAPTURE -> {
                if (captureStep == 0 && !captureDone) {
                    GpuInstancedParticleRenderer.instance().setRuntimeActive(false);
                    captureStep = 1;
                    return;
                }
                if (!captureDone) return;
                captureDone = false;

                var gpu = GpuInstancedParticleRenderer.instance();
                report.append(String.format(Locale.ROOT,
                    "P2 Parity stats: particles_expanded_on_gpu=%d expanded_bytes_avoided=%d inst_bytes_uploaded=%d draws=%d%n",
                    gpu.particlesExpandedOnGpu(), gpu.expandedBytesAvoided(), gpu.instanceBytesUploaded(), gpu.drawCalls()));
                if (gpu.particlesExpandedOnGpu() < 1500) {
                    failures.add("too few particles expanded on GPU: " + gpu.particlesExpandedOnGpu());
                }
                checkParity("p2-2048-opaque", seqRefA, seqRefB, seqCand);
                report.append(gpu.summaryAndReset());

                cohortIndex = 0;
                benchPass = 0;
                stage = Stage.BENCH_SETUP;
                wait = 5;
            }
            case BENCH_SETUP -> {
                int target = COHORTS[cohortIndex];
                if (benchPass == 0) {
                    client.particleEngine.clearParticles();
                    spawnDeterministicCloud(client, target);
                }
                boolean enableGpu = (benchPass == 1 || benchPass == 2);
                GpuInstancedParticleRenderer.instance().setRuntimeActive(enableGpu);
                GpuInstancedParticleRenderer.instance().summaryAndReset();
                stage = Stage.BENCH_WARMUP;
                wait = 20;
            }
            case BENCH_WARMUP -> {
                frameCount = 0;
                lastFrameNanos = 0;
                measureEndNanos = System.nanoTime() + 4_000_000_000L; // 4 s per pass (ABBA = 8 s OFF + 8 s ON per cohort)
                recordingFrames = true;
                stage = Stage.BENCH_MEASURE;
            }
            case BENCH_MEASURE -> {
                if (recordingFrames) return;
                int n = frameCount;
                long[] sorted = Arrays.copyOf(frameTimes, n);
                Arrays.sort(sorted);
                double p50 = n > 0 ? sorted[n / 2] / 1e6 : 0.0;
                double p95 = n > 0 ? sorted[(int) Math.min(n - 1, Math.ceil(n * 0.95) - 1)] / 1e6 : 0.0;
                boolean gpuOn = (benchPass == 1 || benchPass == 2);
                if (!gpuOn) {
                    int idx = benchPass == 0 ? 0 : 1;
                    offP50[idx] = p50;
                    offP95[idx] = p95;
                } else {
                    int idx = benchPass - 1;
                    onP50[idx] = p50;
                    onP95[idx] = p95;
                }
                if (gpuOn && benchPass == 2) {
                    report.append("  ").append(GpuInstancedParticleRenderer.instance().summaryAndReset());
                }
                if (++benchPass == 4) {
                    double meanOffP50 = (offP50[0] + offP50[1]) * 0.5;
                    double meanOnP50 = (onP50[0] + onP50[1]) * 0.5;
                    double meanOffP95 = (offP95[0] + offP95[1]) * 0.5;
                    double meanOnP95 = (onP95[0] + onP95[1]) * 0.5;
                    double dP50 = (meanOnP50 / meanOffP50 - 1.0) * 100.0;
                    double dP95 = (meanOnP95 / meanOffP95 - 1.0) * 100.0;
                    report.append(String.format(Locale.ROOT,
                        "Cohort %d particles (ABBA 5s×4): OFF p50=%.3fms p95=%.3fms -> ON p50=%.3fms p95=%.3fms (p50 %+.2f%%, p95 %+.2f%%)%n",
                        COHORTS[cohortIndex], meanOffP50, meanOffP95, meanOnP50, meanOnP95, dP50, dP95));
                    benchPass = 0;
                    if (++cohortIndex >= COHORTS.length) {
                        finish(client);
                        return;
                    }
                }
                stage = Stage.BENCH_SETUP;
                wait = 5;
            }
            case DONE -> {}
        }
    }

    private static void spawnDeterministicCloud(Minecraft client, int count) {
        client.particleEngine.clearParticles();
        Random rng = new Random(20261206L + count);
        boolean testDirectBridge = Boolean.getBoolean("fellesopt.packedParticles");
        for (int i = 0; i < count; i++) {
            // Distributed inside camera frustum from x=4..12, y=WORLD_Y-3..+3, z=-4..+4 around the occluder at x=7,z=0
            double x = 4.0 + rng.nextDouble() * 8.0;
            double y = (WORLD_Y - 3.0) + rng.nextDouble() * 6.0;
            double z = (rng.nextDouble() - 0.5) * 8.0;
            if (testDirectBridge && client.level != null) {
                var type = switch (i & 3) {
                    case 0 -> ParticleTypes.MYCELIUM;
                    case 1 -> ParticleTypes.CRIT;
                    case 2 -> ParticleTypes.TOTEM_OF_UNDYING;
                    default -> ParticleTypes.POOF;
                };
                client.level.addParticle(type, true, true, x, y, z, 0.0, 0.0, 0.0);
                continue;
            }
            // Mix opaque (MYCELIUM, FLAME, CRIT) and classic translucent (CAMPFIRE_COSY_SMOKE) particles
            var type = switch (i & 3) {
                case 0 -> ParticleTypes.MYCELIUM;
                case 1 -> ParticleTypes.FLAME;
                case 2 -> ParticleTypes.CRIT;
                default -> ParticleTypes.CAMPFIRE_COSY_SMOKE;
            };
            var particle = client.particleEngine.createParticle(type, x, y, z, 0.0, 0.0, 0.0);
            if (particle != null) {
                particle.setLifetime(100_000);
            }
        }
        // Drain particlesToAdd into active particle groups even while the world is tick-frozen.
        client.particleEngine.tick();
    }

    private void checkParity(String label, CaptureResult rA, CaptureResult rB, CaptureResult c) {
        int w = rA.width, h = rA.height;
        int x0 = (int) (w * 0.10), x1 = (int) (w * 0.90);
        int y0 = (int) (h * 0.10), y1 = (int) (h * 0.90);

        int ctrlColorDiff = diffPixels(rA.colorBytes, rB.colorBytes, w, x0, x1, y0, y1, 0);
        int candColorDiff = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 0);
        int candColorDiffGt1 = diffPixels(rB.colorBytes, c.colorBytes, w, x0, x1, y0, y1, 1);

        int[] ctrlDepth = diffDepth(rA.depthBytes, rB.depthBytes, w, x0, x1, y0, y1);
        int[] candDepth = diffDepth(rB.depthBytes, c.depthBytes, w, x0, x1, y0, y1);
        float maxDepthAbs = Float.intBitsToFloat(candDepth[2]);

        int distinctColors = countDistinct(c.colorBytes, w, x0, x1, y0, y1);
        int distinctDepths = countDistinct(c.depthBytes, w, x0, x1, y0, y1);

        report.append(String.format(Locale.ROOT,
            "Parity [%s] (%dx%d, depth=%s, distinct_colors=%d, distinct_depths=%d): "
                + "ctrl_color_diff=%d cand_color_diff=%d cand_color_diff_gt1=%d "
                + "ctrl_depth_diff=%d cand_depth_diff=%d cand_depth_max_ulp=%d cand_depth_max_abs=%.3e%n",
            label, w, h, rA.depthFormat, distinctColors, distinctDepths,
            ctrlColorDiff, candColorDiff, candColorDiffGt1,
            ctrlDepth[0], candDepth[0], candDepth[1], maxDepthAbs));

        if (ctrlColorDiff != 0) failures.add(label + " off/off color control unstable: " + ctrlColorDiff);
        if (candColorDiff != 0) failures.add(label + " color diff=" + candColorDiff + " (gt1=" + candColorDiffGt1 + ")");
        if (ctrlDepth[0] != 0) failures.add(label + " off/off depth control unstable: " + ctrlDepth[0]);
        if (maxDepthAbs > 1e-6f) failures.add(label + " depth maxAbs=" + maxDepthAbs);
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

    private static int[] diffDepth(byte[] a, byte[] b, int width, int x0, int x1, int y0, int y1) {
        ByteBuffer ba = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int diff = 0, maxUlp = 0;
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
                    float abs = Math.abs(Float.intBitsToFloat(bitsA) - Float.intBitsToFloat(bitsB));
                    if (abs > maxAbs) maxAbs = abs;
                }
            }
        }
        return new int[] { diff, maxUlp, Float.floatToRawIntBits(maxAbs) };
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
        String header = (failures.isEmpty() ? "PASS" : "FAIL " + failures) + " P2 GPU-Expanded Particles (" + runId + ")\n";
        report.insert(0, header);
        try {
            Path out = client.gameDirectory.toPath().resolve("p2-gpu-particles-" + runId + ".txt");
            Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
            LOG.info("P2 report written to {}:\n{}", out.toAbsolutePath(), report);
        } catch (Exception e) {
            LOG.error("Could not write P2 report", e);
        }
        if (failures.isEmpty()) client.stop();
        else Runtime.getRuntime().halt(1);
    }
}
