package dev.felle.optimizations.diag;

import static dev.felle.optimizations.TestSupport.check;
import static dev.felle.optimizations.TestSupport.near;

import dev.felle.optimizations.TestSupport;
import java.util.List;

public final class DiagTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("Diagnostics");

        t.test("frame stats: mean and 1% low", () -> {
            long[] frames = new long[200];
            for (int i = 0; i < 198; i++) frames[i] = 10_000_000L; // 10 ms
            frames[198] = 50_000_000L;
            frames[199] = 30_000_000L;
            FrameStats.Summary s = FrameStats.summarize(frames, frames.length);
            near(s.meanMs(), (198 * 10 + 50 + 30) / 200.0, 1e-9, "mean");
            // slowest 1% of 200 frames = 2 frames: (50 + 30) / 2 = 40 ms -> 25 fps
            near(s.onePercentLowFps(), 25.0, 1e-9, "1% low");
            // nearest-rank p99 of 200 frames is the 198th slowest-ascending frame: only the 2 slow ones lie above it
            near(s.p99Ms(), 10.0, 1e-9, "p99");
            check(s.frames() == 200, "frame count");
        });

        t.test("frame stats: tiny and empty samples", () -> {
            check(FrameStats.summarize(new long[0], 0).frames() == 0, "empty");
            FrameStats.Summary one = FrameStats.summarize(new long[] {20_000_000L}, 1);
            near(one.meanFps(), 50.0, 1e-9, "one frame mean");
            near(one.onePercentLowFps(), 50.0, 1e-9, "one frame 1% low");
        });

        t.test("stutter: GC pause inside a spike is blamed on GC", () -> {
            StutterDetector d = new StutterDetector();
            long now = 1_000_000_000L;
            for (int i = 0; i < 60; i++) { now += 16_000_000L; d.frame(now, 16_000_000L); }
            long spikeStart = now;
            d.gcPause(spikeStart + 5_000_000L, spikeStart + 85_000_000L);
            now += 100_000_000L;
            d.frame(now, 100_000_000L);
            for (int i = 0; i < 30; i++) { now += 16_000_000L; d.frame(now, 16_000_000L); }
            check(d.spikes() == 1, "one spike, got " + d.spikes());
            check(d.gcSpikes() == 1, "blamed on GC");
            check("gc".equals(d.recent().get(0).cause()), "cause recorded");
        });

        t.test("stutter: spike without GC is other; normal jitter is not a spike", () -> {
            StutterDetector d = new StutterDetector();
            long now = 0;
            for (int i = 0; i < 60; i++) { now += 16_000_000L + (i % 3) * 2_000_000L; d.frame(now, 16_000_000L + (i % 3) * 2_000_000L); }
            check(d.spikes() == 0, "jitter is fine");
            now += 120_000_000L;
            d.frame(now, 120_000_000L);
            for (int i = 0; i < 30; i++) { now += 16_000_000L; d.frame(now, 16_000_000L); }
            check(d.spikes() == 1 && d.otherSpikes() == 1, "one other spike");
        });

        t.test("stutter: GC pause names", () -> {
            check(StutterMonitor.isPause("G1 Young Generation"), "G1 young");
            check(!StutterMonitor.isPause("G1 Concurrent GC"), "G1 concurrent");
            check(StutterMonitor.isPause("ZGC Minor Pauses"), "ZGC pauses");
            check(!StutterMonitor.isPause("ZGC Major Cycles"), "ZGC cycles");
        });

        t.test("JVM advisor: small heap and serial GC get advice, good setup gets none", () -> {
            long gb = 1024L * 1024 * 1024;
            List<String> bad = JvmAdvisor.advise(new JvmAdvisor.Env(gb, List.of("Copy", "MarkSweepCompact"), List.of("-Xmx1G"), 25, 8, false));
            check(bad.stream().anyMatch(s -> s.contains("Max heap")), "heap advice");
            check(bad.stream().anyMatch(s -> s.contains("G1")), "gc advice");
            List<String> good = JvmAdvisor.advise(new JvmAdvisor.Env(4 * gb, List.of("G1 Young Generation", "G1 Old Generation"),
                List.of("-Xms4G", "-Xmx4G"), 25, 16, false));
            check(good.isEmpty(), "no advice for a good setup: " + good);
            List<String> lunar = JvmAdvisor.advise(new JvmAdvisor.Env(gb, List.of("G1 Young Generation"), List.of(), 25, 16, true));
            check(lunar.stream().anyMatch(s -> s.contains("Lunar")), "Lunar users are pointed at Lunar's memory setting");
        });

        t.finish();
    }
}
