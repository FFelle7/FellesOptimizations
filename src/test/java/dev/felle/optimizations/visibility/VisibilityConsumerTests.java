package dev.felle.optimizations.visibility;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.visibility.VisibilityService.ConsumerKey;

public final class VisibilityConsumerTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("VisibilityConsumers");
        VisibilityTransitionTests.register(t);
        t.test("same-size target replacement waits for a complete new publication", () -> {
            VisibilityService s = new VisibilityService(error -> { throw new AssertionError(error); });
            s.setCamera(.5, 64.5, .5);
            s.submit(v -> v.setBlock(5, 64, 0, true));
            s.hidden(ConsumerKey.ENTITY, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, 1000);
            s.hidden(ConsumerKey.PARTICLE, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, 1000);
            s.endFrame(1000);
            s.runPass(1000);
            check(s.lastPassTargets() == 2, "original publication");
            long now = 1001 + VisibilityService.EVICT_MILLIS;
            s.hidden(ConsumerKey.ENTITY, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, now);
            s.hidden(ConsumerKey.BLOCK_ENTITY, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, now);
            s.runPass(now);
            s.runPass(now + 50);
            check(!s.hidden(ConsumerKey.BLOCK_ENTITY, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, now + 50),
                    "new member invisible to the worker before publication");
            s.endFrame(now + 50);
            s.runPass(now + 100);
            s.runPass(now + 150);
            check(s.lastPassTargets() == 2 && s.targetCount() == 2, "one evicted and one added");
            check(s.hidden(ConsumerKey.BLOCK_ENTITY, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, now + 150),
                    "replacement reached the worker");
            check(!s.hidden(ConsumerKey.PARTICLE, 0, 9.25, 64.25, .25, 9.75, 64.75, .75, now + 150),
                    "returning particle starts fresh");
        });
        t.test("reuse requires exact eye, box, fresh epoch and unchanged volume", () -> {
            VisibilityService s = new VisibilityService(error -> { throw new AssertionError(error); }, true);
            s.setCamera(.5, 64.5, .5);
            s.submit(v -> { for (int y=60; y<70; y++) for (int z=-3; z<=3; z++) v.setBlock(5,y,z,true); });
            s.hidden(ConsumerKey.ENTITY, 1, 9,64,0,10,65,1,1000);
            s.endFrame(1000);
            s.runPass(1000);
            s.runPass(1001);
            check(s.exactReuses.get()==1 && s.hidden(ConsumerKey.ENTITY,1,9,64,0,10,65,1,1002), "confirmed wall");
            s.setCamera(.5001, 64.5, .5);
            s.runPass(1002);
            s.hidden(ConsumerKey.ENTITY,1,9.25,64,0,10.25,65,1,1003);
            s.runPass(1003);
            s.runPass(1004+Hysteresis.STALE_MILLIS);
            s.submit(v -> { for (int y=60; y<70; y++) for (int z=-3; z<=3; z++) v.setBlock(5,y,z,false); });
            s.runPass(1005+Hysteresis.STALE_MILLIS);
            check(!s.hidden(ConsumerKey.ENTITY,1,9.25,64,0,10.25,65,1,1006+Hysteresis.STALE_MILLIS), "wall removed");
            check(s.rayTests.get()==5 && s.exactReuses.get()==1, "all changes recast");
        });
        t.test("same identity in different consumers cannot share occlusion", () -> {
            VisibilityService s = new VisibilityService(error -> { throw new AssertionError(error); });
            s.setCamera(0.5, 64.5, 0.5);
            s.submit(v -> { for (int y = 60; y < 70; y++) for (int z = -3; z <= 3; z++) v.setBlock(5, y, z, true); });
            s.hidden(ConsumerKey.ENTITY, -1, 9, 64, 0, 10, 65, 1, 1000);
            s.hidden(ConsumerKey.BLOCK_ENTITY, -1, 2, 64, 0, 3, 65, 1, 1000);
            s.hidden(ConsumerKey.PARTICLE, -1, 9, 64, 0, 10, 65, 1, 1000);
            s.endFrame(1000);
            s.runPass(1000);
            s.runPass(1001);
            check(s.targetCount() == 3, "three distinct targets");
            check(s.hidden(ConsumerKey.ENTITY, -1, 9, 64, 0, 10, 65, 1, 1002), "hidden entity");
            check(!s.hidden(ConsumerKey.BLOCK_ENTITY, -1, 2, 64, 0, 3, 65, 1, 1002), "visible block entity");
            check(s.hidden(ConsumerKey.PARTICLE, -1, 9, 64, 0, 10, 65, 1, 1002), "hidden particle block");
        });
        t.test("all 64 identity bits are retained", () -> {
            VisibilityService s = new VisibilityService(error -> { });
            long[] identities = {0, 1L << 60, 2L << 60, Long.MIN_VALUE, -1};
            for (long id : identities) s.hidden(ConsumerKey.BLOCK_ENTITY, id, 0, 0, 0, 1, 1, 1, 1000);
            s.endFrame(1000);
            check(s.targetCount() == identities.length, "no collisions at old namespace bits or signed coordinates");
        });
        t.test("eviction and world reset cover every consumer", () -> {
            VisibilityService s = new VisibilityService(error -> { });
            for (ConsumerKey consumer : ConsumerKey.values()) s.hidden(consumer, 0, 0, 0, 0, 1, 1, 1, 1000);
            s.endFrame(1000 + VisibilityService.EVICT_MILLIS + 1);
            check(s.targetCount() == 0, "all forgotten targets evicted");
            for (ConsumerKey consumer : ConsumerKey.values()) s.hidden(consumer, 0, 0, 0, 0, 1, 1, 1, 2001);
            s.endFrame(2001);
            s.clear();
            check(s.targetCount() == 0, "world change removes all consumers");
        });
        t.test("publishing fast frames cannot bypass the worker interval", () -> {
            VisibilityService s = new VisibilityService(error -> { throw new AssertionError(error); });
            s.setCamera(0, 64, 0);
            long start = System.nanoTime();
            s.start();
            try {
                long deadline = start + 300_000_000L;
                while (System.nanoTime() < deadline) {
                    s.endFrame(System.nanoTime() / 1_000_000L);
                    Thread.sleep(2);
                }
                long elapsed = System.nanoTime() - start;
                long bound = 2 + elapsed / (VisibilityService.PASS_INTERVAL_MILLIS * 1_000_000L);
                check(s.passes.get() > 0 && s.passes.get() <= bound,
                    "worker must stay bounded while fast frames publish; got " + s.passes.get() + " passes, bound " + bound);
            } finally { s.stop(); }
        });
        t.test("new bounds and queued wall edits invalidate existing hides immediately", () -> {
            VisibilityService s = new VisibilityService(error -> { throw new AssertionError(error); });
            s.setCamera(0.5, 64.5, 0.5);
            s.submit(v -> { for (int y = 60; y < 70; y++) for (int z = -3; z <= 3; z++) v.setBlock(5, y, z, true); });
            s.hidden(1, 9, 64, 0, 10, 65, 1, 1000);
            s.endFrame(1000);
            s.runPass(1000);
            s.runPass(1001);
            check(s.hidden(1, 9, 64, 0, 10, 65, 1, 1002), "original occlusion");
            check(!s.hidden(1, 2, 64, 0, 3, 65, 1, 1002), "moved bounds must show");
            check(!s.hidden(1, 9, 64, 0, 10, 65, 1, 1002), "moving back needs a fresh result");
            s.runPass(1003);
            s.runPass(1004);
            check(s.hidden(1, 9, 64, 0, 10, 65, 1, 1005), "occlusion recovered");
            s.submit(v -> v.setBlock(5, 64, 0, false));
            check(!s.hidden(1, 9, 64, 0, 10, 65, 1, 1005), "queued wall edit invalidates before worker runs");
        });
        t.finish();
    }
}
