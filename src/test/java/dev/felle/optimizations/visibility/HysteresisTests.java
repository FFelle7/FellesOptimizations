package dev.felle.optimizations.visibility;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.util.concurrent.atomic.AtomicReference;

public final class HysteresisTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("Hysteresis");

        t.test("no result means visible", () -> {
            Hysteresis h = new Hysteresis();
            check(!h.hidden(1000), "fresh target is visible");
        });

        t.test("hidden only after two hidden results in a row", () -> {
            Hysteresis h = new Hysteresis();
            h.report(false, 1000);
            check(!h.hidden(1001), "one hidden result is not enough");
            h.report(false, 1010);
            check(h.hidden(1011), "two hidden results hide");
            h.report(false, 1020);
            check(h.hidden(1021), "stays hidden");
        });

        t.test("one visible result shows immediately and resets the streak", () -> {
            Hysteresis h = new Hysteresis();
            h.report(false, 1000);
            h.report(false, 1010);
            h.report(true, 1020);
            check(!h.hidden(1021), "visible right away");
            h.report(false, 1030);
            check(!h.hidden(1031), "streak restarted");
        });

        t.test("stale results count as visible", () -> {
            Hysteresis h = new Hysteresis();
            h.report(false, 1000);
            h.report(false, 1010);
            check(h.hidden(1010 + Hysteresis.STALE_MILLIS), "exactly at the limit still hidden");
            check(!h.hidden(1010 + Hysteresis.STALE_MILLIS + 1), "older than the limit is visible");
        });

        t.test("service: worker that never runs hides nothing", () -> {
            VisibilityService s = new VisibilityService(err -> { });
            s.volumeForTests().setBlock(5, 64, 0, true);
            s.setCamera(0.5, 64.5, 0.5);
            for (int frame = 0; frame < 10; frame++) {
                check(!s.hidden(1, 9.5, 64, 0, 10.5, 65, 1, 1000 + frame * 16L), "no pass yet, frame " + frame);
                s.endFrame(1000 + frame * 16L);
            }
        });

        t.test("service: hides after two passes, shows when the worker stalls", () -> {
            VisibilityService s = new VisibilityService(err -> { });
            s.submit(v -> { for (int y = 60; y < 70; y++) for (int z = -3; z <= 3; z++) v.setBlock(5, y, z, true); });
            s.setCamera(0.5, 64.5, 0.5);
            long now = 1000;
            check(!s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, now), "registered, visible");
            s.endFrame(now);
            s.runPass(now);
            check(!s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, now + 1), "one pass is not enough");
            s.endFrame(now + 1);
            s.runPass(now + 2);
            check(s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, now + 3), "two passes hide");
            check(!s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, now + 2 + Hysteresis.STALE_MILLIS + 1), "worker stalled: visible again");
        });

        t.test("service: moving the camera invalidates old results", () -> {
            VisibilityService s = new VisibilityService(err -> { });
            s.submit(v -> { for (int y = 60; y < 70; y++) for (int z = -3; z <= 3; z++) v.setBlock(5, y, z, true); });
            s.setCamera(0.5, 64.5, 0.5);
            s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, 1000);
            s.endFrame(1000);
            s.runPass(1000);
            s.runPass(1001);
            check(s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, 1002), "hidden from the original spot");
            s.setCamera(0.5, 64.5, 0.5 + VisibilityService.CAMERA_TOLERANCE + 0.5);
            check(!s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, 1003), "camera moved: visible until a new pass");
        });

        t.test("service: block change opens the line of sight", () -> {
            VisibilityService s = new VisibilityService(err -> { });
            s.submit(v -> v.setBlock(5, 64, 0, true));
            s.setCamera(0.5, 64.5, 0.5);
            s.hidden(1, 9.45, 64.45, 0.45, 9.55, 64.55, 0.55, 1000);
            s.endFrame(1000);
            s.runPass(1000);
            s.runPass(1001);
            check(s.hidden(1, 9.45, 64.45, 0.45, 9.55, 64.55, 0.55, 1002), "tiny box behind one block is hidden");
            s.submit(v -> v.setBlock(5, 64, 0, false));
            s.runPass(1003);
            check(!s.hidden(1, 9.45, 64.45, 0.45, 9.55, 64.55, 0.55, 1004), "block removed: visible on the next pass");
        });

        t.test("service: forgotten targets are dropped", () -> {
            VisibilityService s = new VisibilityService(err -> { });
            s.setCamera(0, 64, 0);
            s.hidden(1, 1, 64, 1, 2, 65, 2, 1000);
            s.hidden(2, 1, 64, 1, 2, 65, 2, 1000);
            s.endFrame(1000);
            check(s.targetCount() == 2, "two targets");
            s.hidden(1, 1, 64, 1, 2, 65, 2, 1000 + VisibilityService.EVICT_MILLIS);
            s.endFrame(1001 + VisibilityService.EVICT_MILLIS);
            check(s.targetCount() == 1, "unqueried target evicted");
        });

        t.test("service: worker thread runs and reports failures", () -> {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            VisibilityService s = new VisibilityService(failure::set);
            s.setCamera(0.5, 64.5, 0.5);
            s.submit(v -> { for (int y = 60; y < 70; y++) for (int z = -3; z <= 3; z++) v.setBlock(5, y, z, true); });
            s.start();
            long deadline = System.currentTimeMillis() + 3000;
            boolean hidden = false;
            while (System.currentTimeMillis() < deadline && !hidden) {
                long now = System.nanoTime() / 1_000_000L;
                hidden = s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, now);
                s.endFrame(now);
                Thread.sleep(5);
            }
            check(hidden, "worker hid the target");
            s.submit(v -> { throw new IllegalStateException("boom"); });
            long now = System.nanoTime() / 1_000_000L;
            s.endFrame(now);
            deadline = System.currentTimeMillis() + 3000;
            while (failure.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(5);
            check(failure.get() != null, "failure reported");
            check(!s.hidden(1, 9.2, 64, -0.3, 9.8, 65.8, 0.3, System.nanoTime() / 1_000_000L), "dead worker hides nothing");
            s.stop();
        });

        t.finish();
    }
}
