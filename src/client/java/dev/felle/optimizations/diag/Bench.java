package dev.felle.optimizations.diag;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.LunarEnv;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.concurrent.Executors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * {@code /fellesopt bench}: switches each runtime-switchable feature off and on in turn while the camera stays
 * still, and writes mean and 1% low frame times for both states to {@code fellesoptimizations/bench-*.txt}.
 */
public final class Bench {
    public static final int ROUNDS = 3;
    public static final int WARMUP_FRAMES = 30;
    public static final long SEGMENT_NANOS = 4_000_000_000L;
    public static final double MAX_CAMERA_DRIFT = 0.5;

    private static Run run;
    private static volatile boolean reporting;
    private static final java.util.concurrent.Executor REPORTS = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "FellesOptimizations-BenchReports");
        thread.setDaemon(true);
        return thread;
    });

    private Bench() {}

    public static boolean running() { return run != null || reporting; }

    /** True when {@code f} can be switched off and on by a benchmark right now. */
    public static boolean benchable(Feature f) {
        return f.runtimeSwitchable && f.gateOpen() && f.allMixinsApplied() && f.failure() == null;
    }

    /** Benchmarks every switchable feature that is currently on. */
    public static boolean start(Consumer<String> out) {
        List<Feature> features = new ArrayList<>();
        for (Feature f : Features.ALL) if (benchable(f) && f.runtimeEnabled()) features.add(f);
        return start(out, features);
    }

    /** Starts a run for {@code features}; messages go to {@code out}. Returns false (after explaining why) when it cannot start. */
    public static boolean start(Consumer<String> out, List<Feature> requested) {
        Minecraft mc = Minecraft.getInstance();
        if (running()) { out.accept("A benchmark is already running."); return false; }
        if (GameplayRecorder.busy()) { out.accept("Finish or cancel the gameplay recording first."); return false; }
        if (mc.level == null) { out.accept("Join a world first."); return false; }
        if (!Features.DIAGNOSTICS.active()) { out.accept("Frame timing is not available (" + Features.DIAGNOSTICS.status() + ")."); return false; }
        List<Feature> features = new ArrayList<>();
        for (Feature f : requested) if (benchable(f)) features.add(f);
        if (features.isEmpty()) { out.accept("No requested feature can be switched at runtime right now."); return false; }
        run = new Run(features, mc, out);
        double seconds = features.size() * ROUNDS * 2 * (SEGMENT_NANOS / 1e9 + 0.5);
        out.accept(String.format(Locale.ROOT, "Benchmark started for %d feature(s), about %.0f s. Keep the camera still; moving it cancels the run.",
            features.size(), seconds));
        run.beginSegment();
        return true;
    }

    public static void cancel(String reason) {
        Run r = run;
        if (r == null) return;
        run = null;
        r.restore();
        r.out.accept("Benchmark cancelled: " + reason);
    }

    static void onFrame(long frameNanos) {
        Run r = run;
        if (r == null) return;
        try {
            r.frame(frameNanos);
        } catch (Throwable t) {
            run = null;
            r.restore();
            r.out.accept("Benchmark failed: " + t);
            FellesOptimizationsClient.LOG.warn("Benchmark failed", t);
        }
    }

    private static final class Run {
        final List<Feature> features;
        final boolean[] original;
        final Vec3 camera;
        final ClientLevel world;
        final float yaw, pitch;
        final boolean focused;
        final Path reportDirectory;
        final Consumer<String> out;
        final LongArrayList[][] samples; // [feature][0 = off, 1 = on]
        final List<String> segments = new ArrayList<>();
        int featureIndex, round, phase;
        int warmup;
        long elapsed, maxFrame, slowNanos;
        int segmentFrames, slowFrames;

        Run(List<Feature> features, Minecraft mc, Consumer<String> out) {
            this.features = features;
            var view = mc.gameRenderer.mainCamera();
            camera = view.position();
            yaw = view.yRot();
            pitch = view.xRot();
            world = mc.level;
            focused = mc.getWindow().isFocused();
            reportDirectory = mc.gameDirectory.toPath().resolve("fellesoptimizations");
            this.out = out;
            this.original = new boolean[features.size()];
            this.samples = new LongArrayList[features.size()][2];
            for (int i = 0; i < features.size(); i++) {
                original[i] = features.get(i).runtimeEnabled();
                samples[i][0] = new LongArrayList();
                samples[i][1] = new LongArrayList();
            }
        }

        int treatment() { return phase ^ ((round + featureIndex) & 1); }

        void beginSegment() {
            features.get(featureIndex).setRuntimeEnabled(treatment() == 1);
            warmup = WARMUP_FRAMES;
            elapsed = maxFrame = slowNanos = 0;
            segmentFrames = slowFrames = 0;
            FellesOptimizationsClient.LOG.info("Benchmark segment: {} {} round {}", features.get(featureIndex).id, treatment() == 0 ? "off" : "on", round + 1);
        }

        void frame(long frameNanos) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != world) { cancel("the world changed"); return; }
            var view = mc.gameRenderer.mainCamera();
            if (view.position().distanceTo(camera) > MAX_CAMERA_DRIFT
                || Math.abs(net.minecraft.util.Mth.wrapDegrees(view.yRot() - yaw)) > 0.1f
                || Math.abs(view.xRot() - pitch) > 0.1f) { cancel("the camera moved"); return; }
            if (!Boolean.getBoolean("fellesoptimizations.smoke") && mc.getWindow().isFocused() != focused) {
                cancel("window focus changed");
                return;
            }
            if (warmup > 0) { warmup--; return; }
            samples[featureIndex][treatment()].add(frameNanos);
            elapsed += frameNanos;
            segmentFrames++;
            maxFrame = Math.max(maxFrame, frameNanos);
            if (frameNanos > 50_000_000L) { slowFrames++; slowNanos += frameNanos; }
            if (frameNanos > 100_000_000L) {
                FellesOptimizationsClient.LOG.info("Benchmark slow frame: {} {} round {}, {} ms", features.get(featureIndex).id,
                    treatment() == 0 ? "off" : "on", round + 1, frameNanos / 1_000_000.0);
            }
            if (elapsed < SEGMENT_NANOS) return;
            segments.add(String.format(Locale.ROOT, "%s %s round %d: %d frames, %.2f ms total, max %.2f ms, %d frames over 50 ms (%.2f ms total)",
                features.get(featureIndex).id, treatment() == 0 ? "off" : "on", round + 1, segmentFrames, elapsed / 1e6, maxFrame / 1e6, slowFrames, slowNanos / 1e6));
            // Alternate the starting treatment for each pair.
            if (phase == 0) {
                phase = 1;
            } else {
                phase = 0;
                if (++round >= ROUNDS) {
                    round = 0;
                    features.get(featureIndex).setRuntimeEnabled(original[featureIndex]);
                    if (++featureIndex >= features.size()) { finish(); return; }
                }
            }
            beginSegment();
        }

        void restore() {
            for (int i = 0; i < features.size(); i++) features.get(i).setRuntimeEnabled(original[i]);
        }

        void finish() {
            reporting = true;
            run = null;
            restore();
            REPORTS.execute(() -> {
                try {
                    writeReport();
                } finally {
                    reporting = false;
                }
            });
        }

        void writeReport() {
            StringBuilder report = new StringBuilder();
            report.append("FellesOptimizations benchmark ").append(LocalDateTime.now()).append('\n');
            report.append("Lunar: ").append(LunarEnv.onLunar() ? "yes" : "no")
                .append(", Sodium: ").append(FabricLoader.getInstance().isModLoaded("sodium") ? "yes" : "no")
                .append(String.format(Locale.ROOT, ", camera %.1f %.1f %.1f", camera.x, camera.y, camera.z))
                .append(", ").append(ROUNDS).append(" rounds of ").append(SEGMENT_NANOS / 1_000_000_000L).append(" s per state\n\n");
            List<String> chat = new ArrayList<>();
            for (int i = 0; i < features.size(); i++) {
                FrameStats.Summary off = FrameStats.summarize(samples[i][0].toLongArray(), samples[i][0].size());
                FrameStats.Summary on = FrameStats.summarize(samples[i][1].toLongArray(), samples[i][1].size());
                double change = off.meanFps() > 0 ? (on.meanFps() / off.meanFps() - 1) * 100 : 0;
                double lowChange = off.onePercentLowFps() > 0 ? (on.onePercentLowFps() / off.onePercentLowFps() - 1) * 100 : 0;
                String line = String.format(Locale.ROOT,
                    "%s%n  off: mean %.2f ms (%.1f fps), 1%% low %.1f fps, p99 %.2f ms, %d frames%n  on:  mean %.2f ms (%.1f fps), 1%% low %.1f fps, p99 %.2f ms, %d frames%n  change: %+.1f%% mean fps, %+.1f%% 1%% low%n",
                    features.get(i).id, off.meanMs(), off.meanFps(), off.onePercentLowFps(), off.p99Ms(), off.frames(),
                    on.meanMs(), on.meanFps(), on.onePercentLowFps(), on.p99Ms(), on.frames(), change, lowChange);
                report.append(line).append('\n');
                chat.add(String.format(Locale.ROOT, "%s: %.1f -> %.1f fps (%+.1f%%), 1%% low %.1f -> %.1f", features.get(i).id,
                    off.meanFps(), on.meanFps(), change, off.onePercentLowFps(), on.onePercentLowFps()));
            }
            report.append("Segments (all frames retained, including stalls):\n");
            for (String segment : segments) report.append(segment).append('\n');
            Path dir = reportDirectory;
            Path file = dir.resolve("bench-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
            try {
                Files.createDirectories(dir);
                Files.writeString(file, report.toString(), StandardCharsets.UTF_8);
                for (String c : chat) out.accept(c);
                out.accept("Report written to " + file.toAbsolutePath());
            } catch (IOException e) {
                out.accept("Benchmark finished but the report could not be written: " + e);
            }
            FellesOptimizationsClient.LOG.info("Benchmark finished:\n{}", report);
        }
    }
}
