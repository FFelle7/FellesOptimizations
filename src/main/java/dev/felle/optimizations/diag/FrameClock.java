package dev.felle.optimizations.diag;

import dev.felle.optimizations.core.Features;

/** Measures the time between rendered frames and hands it to the stutter detector and the benchmark. */
public final class FrameClock {
    private static long last;
    private static volatile long lastFrameNanos;
    private static long frames;

    private FrameClock() {}

    public static void onFrame() {
        if (!Features.DIAGNOSTICS.active()) return;
        try {
            long now = System.nanoTime();
            if (last != 0) {
                long delta = now - last;
                lastFrameNanos = delta;
                frames++;
                StutterMonitor.frame(now, delta);
                Bench.onFrame(delta);
                GameplayRecorder.onFrame(now, delta);
            }
            last = now;
        } catch (Throwable t) {
            Features.DIAGNOSTICS.fail("frame clock", t);
        }
    }

    public static long lastFrameNanos() { return lastFrameNanos; }

    public static long frames() { return frames; }
}
