package dev.felle.optimizations.diag;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;

/** The development-only benchmark driver. Its classes are in no player JAR, so this suite runs in this project only. */
public final class AutoBenchTests {
    public static void main(String[] args) {
        var t = new TestSupport("AutoBench");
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
