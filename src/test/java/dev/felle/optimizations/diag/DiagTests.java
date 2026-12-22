package dev.felle.optimizations.diag;

import static dev.felle.optimizations.TestSupport.check;
import static dev.felle.optimizations.TestSupport.near;

import dev.felle.optimizations.TestSupport;
import java.util.List;
import java.util.Map;

public final class DiagTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("Diagnostics");

        t.test("an old snapshot with quarantined face culling can still be undone", () -> {
            var undo = new com.google.gson.JsonObject();
            undo.addProperty("feature.model_backface_culling", "true");
            undo.addProperty("feature.entity_culling", "true");
            check(PerformancePreset.restorable(undo, "feature.model_backface_culling").equals("false"),
                    "Undo asks for a value the configuration always reports as off");
            check(PerformancePreset.restorable(undo, "feature.entity_culling").equals("true"), "Other switches changed");
        });
        t.test("saving a storage request changes the next launch without relabeling the running renderer", () -> {
            Map<String,Object> startup = Map.of("requested", false, "selected", false, "rendererLive", false,
                    "allocator", "unobserved", "reason", "not requested");
            var next = OptimizationHealth.storageSnapshot(startup, true, null);
            check(next.get("savedPreference").equals(true) && next.get("requestOnRestart").equals(true)
                    && next.get("launcherOverride").equals("none") && next.get("restartPending").equals(true),
                    "Missing pending opt-in");
            check(next.get("requested").equals(false) && next.get("allocator").equals("unobserved")
                    && !startup.containsKey("savedPreference"), "Startup evidence changed");
            String text = OptimizationHealth.storageSummary(next);
            check(text.contains("Minecraft chooses storage") && text.contains("Restart to request"), text);
            var reverted = OptimizationHealth.storageSnapshot(startup, false, null);
            check(reverted.get("restartPending").equals(false)
                    && !OptimizationHealth.storageSummary(reverted).contains("Restart"), "Undo left a pending change");
        });
        t.test("live storage status follows the renderer permit through opt-out and context teardown", () -> {
            Map<String,Object> device = new java.util.HashMap<>(Map.of("requested", true, "selected", true,
                    "rendererLive", true, "allocator", "persistent", "failures", 0));
            var next = OptimizationHealth.storageSnapshot(device, false, null);
            String text = OptimizationHealth.storageSummary(next);
            check(next.get("requestOnRestart").equals(false) && next.get("restartPending").equals(true)
                    && text.contains("running with persistent storage") && text.contains("Restart to turn it off"), text);
            device.put("rendererLive", false);
            String closed = OptimizationHealth.storageSummary(OptimizationHealth.storageSnapshot(device, true, null));
            check(closed.contains("inactive") && !closed.contains("running"), closed);
            String cleared = OptimizationHealth.storageSummary(OptimizationHealth.storageSnapshot(device, false, null));
            check(cleared.contains("Restart to clear the request"), cleared);
        });
        t.test("launcher overrides win in either direction and malformed values are redacted", () -> {
            var on = OptimizationHealth.storageSnapshot(Map.of("requested", true, "rendererLive", true),
                    false, "TRUE");
            check(on.get("launcherOverride").equals("on") && on.get("requestOnRestart").equals(true)
                    && on.get("restartPending").equals(false)
                    && OptimizationHealth.storageSummary(on).contains("launcher overrides it and requests"),
                    "Forced request hidden");
            for (String value : new String[]{"False", "", "unexpected-private-value"}) {
                var off = OptimizationHealth.storageSnapshot(Map.of("requested", false), true, value);
                boolean valid = "false".equalsIgnoreCase(value);
                String text = OptimizationHealth.storageSummary(off);
                check(off.get("launcherOverride").equals(valid ? "off" : "invalid")
                        && off.get("requestOnRestart").equals(false) && off.get("restartPending").equals(false)
                        && text.contains("keeps the experiment off") && !text.contains("Restart to request")
                        && !off.toString().contains("unexpected-private-value"), text);
            }
        });
        t.test("a blocked experiment reports its cause without claiming the stock allocator is disabled", () -> {
            for (String reason : List.of("storage session unclean", "safe mode", "no stock exclusion")) {
                var status = OptimizationHealth.storageSnapshot(Map.of("requested", true, "selected", false,
                        "rendererLive", false, "allocator", "persistent", "reason", reason), true, null);
                String text = OptimizationHealth.storageSummary(status);
                check(text.contains("Minecraft chooses storage") && text.contains(reason)
                        && !text.contains("running") && !text.contains("Restart"), text);
            }
        });

        t.test("chunk telemetry isolates senders, dimensions, and recording epochs", () -> {
            ChunkVisibilityLatency.reset();
            var a = new ChunkVisibilityLatency.Sender();
            var b = new ChunkVisibilityLatency.Sender();
            Object overworld = new Object(), end = new Object();
            a.pending(overworld, 1);
            b.pending(overworld, 1);
            b.drop(1);
            b.dispatch(overworld, 1, true, false);
            a.dispatch(overworld, 1, false, false);
            a.pending(overworld, 2);
            a.dispatch(end, 2, true, false);
            String report = ChunkVisibilityLatency.summary();
            check(report.contains("queue->dispatch_all(n=1 ") && report.contains("queue->dispatch_fwd(n=0)"), report);
            a.pending(overworld, 3);
            ChunkVisibilityLatency.reset();
            a.dispatch(overworld, 3, true, true);
            ChunkVisibilityLatency.onClientReceived(3);
            ChunkVisibilityLatency.onClientChunkInstalled(3, 70);
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> true);
            report = ChunkVisibilityLatency.summary();
            check(report.contains("eligible=1") && report.contains("queue->eligible_all(n=0)"), report);
        });

        t.test("replacement, backlog pressure and unload never produce false eligibility", () -> {
            ChunkVisibilityLatency.reset();
            for (int i = 0; i < 513; i++) {
                ChunkVisibilityLatency.onClientReceived(i);
                ChunkVisibilityLatency.onClientChunkInstalled(i, 70);
            }
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> false, (x,z) -> x == 1);
            ChunkVisibilityLatency.onClientReceived(1);
            ChunkVisibilityLatency.onClientChunkInstalled(1, 80);
            ChunkVisibilityLatency.onClientChunkUnloaded(2);
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> y == 80 || x == 2);
            String report = ChunkVisibilityLatency.summary();
            check(report.contains("eligible=1") && report.contains("awaitingEligibility=510")
                && report.contains("unresolvedRemoved=3") && report.contains("nbr8->eligible(n=0)"), report);
            ChunkVisibilityLatency.reset();
        });

        t.test("forward stages use the same completed installations and exclude missing observations", () -> {
            ChunkVisibilityLatency.reset();
            var sender = new ChunkVisibilityLatency.Sender();
            var dimension = new Object();
            for (int x = 1; x <= 4; x++) {
                sender.pending(dimension, x);
                sender.dispatch(dimension, x, x != 2, true);
                ChunkVisibilityLatency.onClientReceived(x);
                ChunkVisibilityLatency.onClientChunkInstalled(x, 64);
            }
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> {
                check(!Thread.holdsLock(ChunkVisibilityLatency.class), "Renderer blocked sender");
                return x < 4;
            }, (x,z) -> {
                check(!Thread.holdsLock(ChunkVisibilityLatency.class), "Neighbor query blocked sender");
                return x != 3;
            });
            String report = ChunkVisibilityLatency.summary();
            check(report.contains("eligible=3") && report.contains("queue->eligible_fwd(n=2 "), report);
            for (String stage : List.of("queue->install", "install->nbr8", "nbr8->eligible", "queue->eligible")) {
                check(report.contains("matched_fwd_" + stage + "(n=1 total=1 "), report);
            }
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> true);
            check(ChunkVisibilityLatency.summary().contains("matched_fwd_queue->eligible(n=2 "), "Lost earlier neighbors");
            ChunkVisibilityLatency.reset();
            check(ChunkVisibilityLatency.summary().contains("matched_fwd_queue->eligible(n=0)"), "Stale window");
        });

        t.test("stale and incomplete probe batches cannot publish into another installation", () -> {
            ChunkVisibilityLatency.reset();
            ChunkVisibilityLatency.onClientReceived(-1L);
            ChunkVisibilityLatency.onClientChunkInstalled(-1L, 70);
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> {
                ChunkVisibilityLatency.reset();
                ChunkVisibilityLatency.onClientReceived(-1L);
                ChunkVisibilityLatency.onClientChunkInstalled(-1L, 90);
                return true;
            }, (x,z) -> true);
            check(ChunkVisibilityLatency.summary().contains("awaitingEligibility=1"), "Old batch resolved new column");
            var failure = new IllegalStateException("simulated failure");
            try {
                ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> { throw failure; }, (x,z) -> true);
                check(false, "Probe failure was swallowed");
            } catch (IllegalStateException expected) {
                check(expected == failure, "Wrong failure");
            }
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> x == -1 && z == -1 && y == 90);
            String report = ChunkVisibilityLatency.summary();
            check(report.contains("eligible=1") && report.contains("install->nbr8(n=0)"), report);
            ChunkVisibilityLatency.onClientReceived(2);
            ChunkVisibilityLatency.onClientChunkInstalled(2, 70);
            ChunkVisibilityLatency.onClientChunkInstalled(2, 80);
            ChunkVisibilityLatency.pollFirstVisible((x,y,z) -> true);
            report = ChunkVisibilityLatency.summary();
            check(report.contains("eligible=1") && report.contains("unresolvedRemoved=1"), report);
            ChunkVisibilityLatency.reset();
        });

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

        t.test("hardware presets respect CPU, RAM, heap, shared graphics and software rendering", () -> {
            long gb = OptimizationPolicy.GIB;
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(4, 8 * gb, 32 * gb, false, false)).renderDistance() == 6, "small CPU");
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(24, 2 * gb, 32 * gb, false, false)).renderDistance() == 6, "small heap");
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(24, 8 * gb, 8 * gb, false, false)).renderDistance() == 6, "small RAM");
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(24, 8 * gb, 32 * gb, true, false)).renderDistance() == 8, "shared GPU");
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(24, 8 * gb, 32 * gb, false, true)).renderDistance() == 6, "software GPU");
            check(OptimizationPolicy.choose(new OptimizationPolicy.Hardware(24, 8 * gb, 32 * gb, false, false)).renderDistance() == 12, "dedicated GPU and enough resources");
        });

        t.test("OpenGL adapter-name fallback distinguishes common dedicated, shared and software GPUs", () -> {
            check(OptimizationPolicy.dedicatedGpuName("NVIDIA GeForce RTX 5070/PCIe/SSE2"), "NVIDIA discrete");
            check(OptimizationPolicy.dedicatedGpuName("AMD Radeon RX 7800 XT"), "AMD discrete");
            check(OptimizationPolicy.dedicatedGpuName("Intel Arc B580 Graphics"), "Intel discrete");
            check(!OptimizationPolicy.dedicatedGpuName("Intel Arc 140V Graphics"), "Intel integrated");
            check(!OptimizationPolicy.dedicatedGpuName("AMD Radeon Graphics"), "AMD integrated");
            check(!OptimizationPolicy.dedicatedGpuName("unknown"), "unknown remains conservative");
            check(OptimizationPolicy.softwareGpuName("llvmpipe (LLVM 20.1.8, 256 bits)"), "software renderer");
        });

        t.test("every tuning setting has a bounded hardware preset, including one-thread fallback", () -> {
            long gb = OptimizationPolicy.GIB;
            for (var h : List.of(new OptimizationPolicy.Hardware(0, gb, 0, true, false),
                new OptimizationPolicy.Hardware(8, 4 * gb, 16 * gb, false, false),
                new OptimizationPolicy.Hardware(128, 16 * gb, 128 * gb, false, false))) {
                var p = OptimizationPolicy.choose(h);
                for (var s : dev.felle.optimizations.core.Setting.ALL) {
                    int value = p.value(s);
                    check(value == s.clamp(value), s.key + " in bounds");
                }
                check(p.pregenParallel() >= 1 && p.pregenParallel() <= 8, "bounded worker pressure");
            }
        });

        t.test("chunk trace rejects callbacks from old worlds and overwritten slots", () -> {
            ClientChunkTrace.start();
            var old = ClientChunkTrace.installed(0, 0, System.nanoTime());
            ClientChunkTrace.reset();
            ClientChunkTrace.applied(old, System.nanoTime());
            check(ClientChunkTrace.report().getFirst().contains("0 installed, 0 light callbacks"), "old world ignored");
            var first = ClientChunkTrace.installed(0, 0, System.nanoTime());
            for (int i = 0; i < 4096; i++) ClientChunkTrace.installed(i, 0, System.nanoTime());
            ClientChunkTrace.applied(first, System.nanoTime());
            check(ClientChunkTrace.report().getFirst().contains("4096 installed, 0 light callbacks, 1 overwritten"),
                "overwritten sample ignored and counted");
            ClientChunkTrace.stop();
        });
        t.test("chunk decoder attribution follows the scoped install", () -> {
            ClientChunkTrace.start();
            var install = ClientChunkTrace.beginInstall();
            try {
                check(ClientChunkTrace.currentInstall() == install, "outer scope");
                var nested = ClientChunkTrace.beginInstall();
                nested.sectionRead(15_000_000);
                ClientChunkTrace.endInstall(nested);
                check(ClientChunkTrace.currentInstall() == install, "outer scope restored");
                install.sectionRead(1_000_000);
                install.sectionRead(2_000_000);
                ClientChunkTrace.installed(0, 0, install);
                check(ClientChunkTrace.report().stream().anyMatch(line ->
                    line.contains("3.000 ms (2 reads across 1 chunks)")), "section sum excludes nested scope");
            } finally {
                ClientChunkTrace.endInstall(install);
                ClientChunkTrace.stop();
            }
            check(ClientChunkTrace.currentInstall() == null, "scope cleared");
        });
        t.test("auto-bench disarms instead of acting on any world but the one it asked for", () -> {
            String bench = "127.0.0.1:25599", world = "FellesAutoBench-x-1";
            check(AutoBenchRunner.localTarget(null) && AutoBenchRunner.localTarget("127.0.0.1:25599"), "local only");
            for (String invalid : java.util.List.of("localhost", "127.0.0.1:0", "127.0.0.1:65536", "127.0.0.1.example:1", "example.org:25565"))
                check(!AutoBenchRunner.localTarget(invalid), "reject " + invalid);
            check(AutoBenchRunner.disarmReason(bench, null, null, null, false, false, 100) == null, "still connecting");
            check(AutoBenchRunner.disarmReason(bench, bench, null, null, true, false, 0) == null, "in the benchmark server");
            check(AutoBenchRunner.disarmReason(bench, "localhost:25565", null, null, true, false, 0) != null, "someone joined another server");
            check(AutoBenchRunner.disarmReason(bench, null, null, "My World", true, false, 0) != null, "a singleplayer world instead");
            check(AutoBenchRunner.disarmReason(bench, null, null, null, false, true, 40) != null, "the connection failed");
            check(AutoBenchRunner.disarmReason(bench, null, null, null, false, false, 20 * 90 + 1) != null, "no world after 90 s");
            check(AutoBenchRunner.disarmReason(null, null, world, world, true, false, 0) == null, "singleplayer benchmark in its own world");
            check(AutoBenchRunner.disarmReason(null, null, world, "My World", true, false, 0) != null, "never in the player's own world");
            check(AutoBenchRunner.disarmReason(null, bench, world, null, true, false, 0) != null, "singleplayer benchmark must not drive a server");
        });
        t.finish();
    }
}
