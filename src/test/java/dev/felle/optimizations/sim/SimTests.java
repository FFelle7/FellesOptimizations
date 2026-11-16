package dev.felle.optimizations.sim;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CountDownLatch;

/** Pure logic behind the governor, pre-generation, tick throttling and worker priorities. */
public final class SimTests {
    public static void main(String[] args) throws Exception {
        TestSupport t = new TestSupport("Sim");

        t.test("governor lowers one step after five slow seconds, then waits", () -> {
            GovernorPolicy p = new GovernorPolicy();
            check(p.decide(10, 10, 5, 60, 0) == 10, "not yet");
            check(p.decide(10, 10, 5, 60, 4_000) == 10, "still not");
            check(p.decide(10, 10, 5, 60, 5_000) == 9, "lowered after 5 s");
            check(p.decide(9, 10, 5, 60, 11_000) == 9, "cooldown and a fresh slow window");
            check(p.decide(9, 10, 5, 60, 20_000) == 8, "lowered again after cooldown and 5 slow seconds");
        });

        t.test("governor never goes below the minimum and raises back to the player's setting", () -> {
            GovernorPolicy p = new GovernorPolicy();
            int d = 6;
            long now = 0;
            for (int i = 0; i < 100; i++, now += 1_000) d = p.decide(d, 10, 5, 80, now);
            check(d == 5, "stops at the minimum: " + d);
            for (int i = 0; i < 400; i++, now += 1_000) d = p.decide(d, 10, 5, 10, now);
            check(d == 10, "back to the player's setting: " + d);
            check(p.decide(10, 10, 5, 10, now + 60_000) == 10, "never above the setting");
            check(p.decide(12, 10, 5, 10, now + 61_000) == 10, "a lowered player setting wins at once");
        });

        t.test("governor holds in the middle band", () -> {
            GovernorPolicy p = new GovernorPolicy();
            int d = 8;
            for (long now = 0; now < 120_000; now += 1_000) d = p.decide(d, 10, 5, 38, now);
            check(d == 8, "no change between 30 and 45 ms: " + d);
        });

        t.test("spiral covers every chunk exactly once, centre first", () -> {
            for (int r = 0; r <= 6; r++) {
                SpiralIterator s = new SpiralIterator(r);
                LongOpenHashSet seen = new LongOpenHashSet();
                long first = s.next();
                check(first == SpiralIterator.pack(0, 0), "centre first");
                seen.add(first);
                int lastRing = 0;
                while (s.hasNext()) {
                    long p = s.next();
                    int x = SpiralIterator.unpackX(p), z = SpiralIterator.unpackZ(p);
                    int ring = Math.max(Math.abs(x), Math.abs(z));
                    check(ring <= r, "inside the radius");
                    check(ring >= lastRing, "rings never go back inwards");
                    lastRing = ring;
                    check(seen.add(p), "duplicate " + x + "," + z);
                }
                check(seen.size() == SpiralIterator.total(r), "count for radius " + r);
            }
        });

        t.test("hidden tick cadence: exactly one tick per interval, spread over entities", () -> {
            for (int interval = 2; interval <= 8; interval++) {
                for (int id = -5; id < 40; id++) {
                    int runs = 0;
                    for (int tick = 100; tick < 100 + interval; tick++) if (HiddenEntityTicks.shouldRun(tick, id, interval)) runs++;
                    check(runs == 1, "interval " + interval + " id " + id + " ran " + runs + " times");
                }
            }
            int sameTick = 0;
            for (int id = 0; id < 400; id++) if (HiddenEntityTicks.shouldRun(7, id, 4)) sameTick++;
            check(sameTick == 100, "a quarter of the mobs tick on any one tick: " + sameTick);
        });

        t.test("worker priority lowers only Worker-Main threads at normal priority, and restores them", () -> {
            CountDownLatch done = new CountDownLatch(1);
            Thread worker = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Worker-Main-99");
            Thread other = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Render thread test");
            Thread custom = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Worker-Main-98");
            custom.setPriority(Thread.MAX_PRIORITY);
            worker.start(); other.start(); custom.start();
            try {
                check(WorkerPriority.apply(true) >= 1, "at least one lowered");
                check(worker.getPriority() == Thread.NORM_PRIORITY - 1, "worker lowered");
                check(other.getPriority() == Thread.NORM_PRIORITY, "other threads untouched");
                check(custom.getPriority() == Thread.MAX_PRIORITY, "a priority someone else chose is left alone");
                WorkerPriority.apply(false);
                check(worker.getPriority() == Thread.NORM_PRIORITY, "restored");
            } finally {
                done.countDown();
            }
        });

        t.finish();
    }
}
