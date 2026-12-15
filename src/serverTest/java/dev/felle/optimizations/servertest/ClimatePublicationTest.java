package dev.felle.optimizations.servertest;

import com.mojang.datafixers.util.Pair;
import dev.felle.optimizations.sim.worldgen.FastClimateParameterList;
import dev.felle.optimizations.sim.worldgen.FastClimateTree;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.minecraft.world.level.biome.Climate;

/** Readers may race only on a fresh immutable fixture. No worker reads the live level. */
final class ClimatePublicationTest {
    static void run() throws Exception {
        var entries = List.of(
            Pair.of(Climate.parameters(-1f, 0f, 0f, 0f, 0f, 0f, 0f), "cold"),
            Pair.of(Climate.parameters(1f, 0f, 0f, 0f, 0f, 0f, 0f), "hot"));
        var tie = Climate.target(0f, 0f, 0f, 0f, 0f, 0f);
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int round = 0; round < 32; round++) {
                var list = new Climate.ParameterList<>(entries);
                if (!((Object) list instanceof FastClimateParameterList<?> owner)) {
                    throw new AssertionError("Missing climate tree Mixin");
                }
                var ready = new CountDownLatch(4);
                var go = new CountDownLatch(1);
                var futures = new ArrayList<Future<FastClimateTree<?>>>();
                for (int i = 0; i < 4; i++) {
                    int direction = (i & 1) == 0 ? 1 : -1;
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        if (!go.await(5, TimeUnit.SECONDS)) throw new AssertionError("Start gate");
                        FastClimateTree<?> tree = owner.fellesopt$getFastTree();
                        if (tree == null) throw new AssertionError("Published climate tree unavailable");
                        String expected = direction == 1 ? "hot" : "cold";
                        if (!expected.equals(tree.search(Climate.target(direction, 0f, 0f, 0f, 0f, 0f)))
                                || !expected.equals(tree.search(tie))) {
                            throw new AssertionError("Lost worker-local tie history");
                        }
                        return tree;
                    }));
                }
                boolean started = ready.await(5, TimeUnit.SECONDS);
                go.countDown();
                if (!started) throw new AssertionError("Readers not ready");
                var first = futures.getFirst().get(5, TimeUnit.SECONDS);
                for (var future : futures) {
                    if (future.get(5, TimeUnit.SECONDS) != first) throw new AssertionError("Split publication");
                }
                if (owner.fellesopt$getFastTree() != first) throw new AssertionError("Unstable publication");
            }
        }
        System.out.println("PASS climate publication lists=32 readers=128 ties=128");
    }
}
