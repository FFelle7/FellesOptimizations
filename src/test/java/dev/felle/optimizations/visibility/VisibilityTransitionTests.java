package dev.felle.optimizations.visibility;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.visibility.VisibilityService.ConsumerKey;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.ChunkPos;

final class VisibilityTransitionTests {
    private static VisibilityService service() {
        return new VisibilityService(error -> { throw new AssertionError(error); });
    }

    private static boolean hidden(VisibilityService service, ConsumerKey key, int id, long at) {
        return service.hidden(key, id, 9.25, 64.25, 0.25, 9.75, 64.75, 0.75, at);
    }

    static void register(TestSupport tests) {
        tests.test("one shared publication covers every consumer combination", () -> {
            for (int mask = 0; mask <= 7; mask++) {
                for (int size : new int[]{0, 250, 2000}) {
                    var service = service();
                    service.setCamera(0.5, 64.5, 0.5);
                    service.submit(v -> v.setBlock(5, 64, 0, true));
                    for (ConsumerKey key : ConsumerKey.values()) {
                        if ((mask & (1 << key.ordinal())) == 0) continue;
                        for (int id = 0; id < size; id++) check(!hidden(service, key, id, 1000), "fresh visible");
                    }
                    service.runPass(1000);
                    check(service.lastPassTargets() == 0, "unfinished extraction unpublished");
                    service.endFrame(1000);
                    service.runPass(1050);
                    service.runPass(1100);
                    int total = size * Integer.bitCount(mask);
                    check(service.lastPassTargets() == total && service.boxesTested.get() == total * 2L, "published exactly once");
                    for (ConsumerKey key : ConsumerKey.values()) {
                        if (size == 0 || (mask & (1 << key.ordinal())) == 0) continue;
                        check(hidden(service, key, 0, 1250), "fresh hide");
                        check(!hidden(service, key, 0, 1251), "expired at lookup");
                    }
                    service.endFrame(2300);
                    service.runPass(2300);
                    check(service.targetCount() == 0 && service.lastPassTargets() == 0, "evicted all targets");
                }
            }
        });
        tests.test("unchanged solidity and edits for old levels or forgotten columns enqueue nothing", () -> {
            var service = service();
            var columns = new LongOpenHashSet();
            Object level = new Object();
            columns.add(ChunkPos.pack(0, 0));
            service.setCamera(0.5, 64.5, 0.5);
            hidden(service, ConsumerKey.ENTITY, 0, 1000);
            service.endFrame(1000);
            check(Visibility.submitBlockChange(service, level, level, columns, 5, 64, 0, false, true), "tracked");
            service.runPass(1000);
            service.runPass(1050);
            for (int i = 0; i < 8192; i++) {
                boolean solid = (i & 1) == 0;
                check(Visibility.submitBlockChange(service, level, level, columns, 5, 64, 0, solid, solid), "no overflow");
            }
            check(hidden(service, ConsumerKey.ENTITY, 0, 1051), "unchanged classification retains decision");
            Visibility.submitBlockChange(service, new Object(), level, columns, 5, 64, 0, true, false);
            Visibility.submitBlockChange(service, level, level, columns, -17, 64, -17, false, true);
            check(hidden(service, ConsumerKey.ENTITY, 0, 1052), "foreign edits must not change this level's decision");
            service.runPass(1100);
            check(service.volumeUpdates.get() == 1 && service.sectionCount() == 1, "no untracked volume writes");
            Visibility.submitBlockChange(service, level, level, columns, 5, 64, 0, true, false);
            check(!hidden(service, ConsumerKey.ENTITY, 0, 1101), "opening invalidates before worker runs");
            service.runPass(1150);
            check(service.sectionCount() == 0 && service.volumeUpdates.get() == 2, "opened");
        });
        tests.test("rapid world replacement and ID reuse cannot resurrect old hides", () -> {
            var service = service();
            for (int i = 0; i < 256; i++) {
                long t = 1000 + i * 120L;
                service.clear();
                service.setCamera(0.5, 64.5, 0.5);
                boolean wall = (i & 1) == 0;
                if (wall) service.submit(v -> v.setBlock(5, 64, 0, true));
                for (var key : ConsumerKey.values()) check(!hidden(service, key, 1, t), "stale after world swap");
                service.endFrame(t);
                service.runPass(t);
                for (var key : ConsumerKey.values()) check(!hidden(service, key, 1, t + 1), "one pass cannot hide");
                service.runPass(t + 50);
                for (var key : ConsumerKey.values()) check(hidden(service, key, 1, t + 51) == wall, "wrong generation");
                service.setCamera(4.5, 64.5, 0.5);
                for (var key : ConsumerKey.values()) check(!hidden(service, key, 1, t + 52), "stale camera");
            }
        });
        tests.test("in-flight snapshot reservations remain charged while worker is stalled", () -> stalled(true));
        tests.test("in-flight operation count remains bounded while worker is stalled", () -> stalled(false));
        tests.test("failed snapshot releases the detached batch without retrying", () -> {
            var service = service();
            AtomicInteger calls = new AtomicInteger();
            IllegalStateException failure = new IllegalStateException("fixture");
            check(service.submit(v -> { calls.incrementAndGet(); throw failure; }, 16 * 1024 * 1024), "reserve");
            try {
                service.runPass(1000);
                throw new AssertionError("missing worker failure");
            } catch (IllegalStateException observed) {
                check(observed == failure, "worker failure changed");
            }
            check(service.hasSnapshotCapacity(512, 32768), "failed batch still charged");
            service.clear();
            service.runPass(1050);
            check(calls.get() == 1, "failed mutation repeated");
        });
        tests.test("overflow clears stale volume and an eligible replacement can recover", () -> {
            var service = service();
            for (int i = 0; i < 4096; i++) check(service.submit(v -> v.setBlock(5, 64, 0, true)), "early overflow");
            check(!service.submit(v -> v.setBlock(5, 64, 0, true)), "missing overflow");
            service.runPass(1000);
            check(service.sectionCount() == 0, "overflow left a wall");
            check(service.submit(v -> v.setBlock(5, 64, 0, true)), "replacement");
            service.runPass(1050);
            check(service.volumeForTests().isSolid(5, 64, 0), "recovery");
            check(!service.hasSnapshotCapacity(-1, 0) && !service.hasSnapshotCapacity(1, -1), "negative capacity");
        });
        tests.test("signed section keys never collide with an invalid cache entry", () -> {
            var volume = new OcclusionVolume();
            int x = -(1 << 25);
            volume.setBlock(x, 0, 0, true);
            check(volume.isSolid(x, 0, 0), "signed key lost after mutation");
            volume.clear();
            check(!volume.isSolid(x, 0, 0), "invalidated cache still answers");
        });
    }

    private static void stalled(boolean bytes) throws Exception {
        var service = service();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var tail = new AtomicInteger();
        int limit = bytes ? 512 : 4096;
        int cost = bytes ? 32768 : 0;
        check(service.submit(v -> {
            entered.countDown();
            try { check(release.await(5, TimeUnit.SECONDS), "owner timeout"); }
            catch (InterruptedException error) { throw new AssertionError(error); }
            v.setBlock(5, 64, 0, true);
        }, cost), "first");
        for (int i = 1; i < limit; i++) check(service.submit(v -> tail.incrementAndGet(), cost), "filling");
        var pass = new FutureTask<Void>(() -> { service.runPass(1000); return null; });
        Thread thread = new Thread(pass, "visibility-stall-fixture");
        thread.start();
        try {
            check(entered.await(5, TimeUnit.SECONDS), "worker timeout");
            check(!service.hasSnapshotCapacity(1, cost), "detached batch escaped queue budget");
            check(!service.submit(v -> v.setBlock(5, 64, 0, false), cost), "over-reserved snapshot");
            service.clear();
            service.setCamera(0.5, 64.5, 0.5);
            hidden(service, ConsumerKey.ENTITY, 1, 1001);
            service.endFrame(1001);
        } finally {
            release.countDown();
            pass.get(5, TimeUnit.SECONDS);
        }
        check(service.hasSnapshotCapacity(limit, cost), "reservation leak after pass");
        check(tail.get() == 0 && service.boxesTested.get() == 0, "stale worker continued");
        service.runPass(1050);
        service.runPass(1100);
        check(!hidden(service, ConsumerKey.ENTITY, 1, 1101) && service.sectionCount() == 0, "old wall survived");
    }
}
