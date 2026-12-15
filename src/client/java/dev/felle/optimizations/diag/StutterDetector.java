package dev.felle.optimizations.diag;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Finds frame spikes and tags each one with its likely cause. Pure Java: the caller feeds frame times and
 * stop-the-world GC pauses, all on the {@link System#nanoTime()} clock.
 *
 * <p>A spike is a frame longer than both {@link #MIN_SPIKE_MS} and {@link #SPIKE_FACTOR} times the recent median.
 * It is tagged {@code gc} when GC pauses overlapping the frame add up to at least a quarter of the frame's excess
 * over the median; otherwise {@code other}. Spikes wait {@link #SETTLE_NANOS} before being tagged, because GC
 * notifications arrive slightly after the pause ends.
 */
public final class StutterDetector {
    public static final double MIN_SPIKE_MS = 40.0;
    public static final double SPIKE_FACTOR = 2.5;
    public static final long SETTLE_NANOS = 250_000_000L;
    private static final int WINDOW = 120;
    private static final int KEEP_RECENT = 10;

    public record Spike(long startNanos, long endNanos, double frameMs, double medianMs, String cause, double gcMs) {}

    private record Pause(long startNanos, long endNanos) {}

    private final long[] window = new long[WINDOW];
    private int windowFill, windowPos;
    private double medianMs = 16.7;
    private int framesSinceMedian;

    private final Deque<Spike> pending = new ArrayDeque<>();
    private final Deque<Pause> pauses = new ArrayDeque<>();
    private final Deque<Spike> recent = new ArrayDeque<>();
    private long spikes, gcSpikes, otherSpikes;

    /** A stop-the-world GC pause. Any thread may call; the caller synchronizes. */
    public synchronized void gcPause(long startNanos, long endNanos) {
        pauses.addLast(new Pause(startNanos, endNanos));
        while (pauses.size() > 256) pauses.removeFirst();
    }

    /** One frame ended at {@code endNanos} after taking {@code frameNanos}. */
    public synchronized void frame(long endNanos, long frameNanos) {
        double ms = frameNanos / 1.0e6;
        if (windowFill >= 30 && ms > MIN_SPIKE_MS && ms > medianMs * SPIKE_FACTOR) {
            pending.addLast(new Spike(endNanos - frameNanos, endNanos, ms, medianMs, null, 0));
        } else {
            window[windowPos] = frameNanos;
            windowPos = (windowPos + 1) % WINDOW;
            if (windowFill < WINDOW) windowFill++;
            if (++framesSinceMedian >= 30 || windowFill <= 30) {
                framesSinceMedian = 0;
                long[] copy = Arrays.copyOf(window, windowFill);
                Arrays.sort(copy);
                medianMs = copy[copy.length / 2] / 1.0e6;
            }
        }
        settle(endNanos);
    }

    private void settle(long nowNanos) {
        while (!pending.isEmpty() && nowNanos - pending.peekFirst().endNanos() >= SETTLE_NANOS) {
            Spike s = pending.removeFirst();
            double gcMs = 0;
            for (Pause p : pauses) {
                long overlap = Math.min(p.endNanos(), s.endNanos()) - Math.max(p.startNanos(), s.startNanos());
                if (overlap > 0) gcMs += overlap / 1.0e6;
            }
            double excess = Math.max(1.0, s.frameMs() - s.medianMs());
            String cause = gcMs >= excess * 0.25 ? "gc" : "other";
            Spike tagged = new Spike(s.startNanos(), s.endNanos(), s.frameMs(), s.medianMs(), cause, gcMs);
            spikes++;
            if ("gc".equals(cause)) gcSpikes++; else otherSpikes++;
            recent.addLast(tagged);
            while (recent.size() > KEEP_RECENT) recent.removeFirst();
        }
        while (!pauses.isEmpty() && nowNanos - pauses.peekFirst().endNanos() > 10L * SETTLE_NANOS) pauses.removeFirst();
    }

    public synchronized long spikes() { return spikes; }

    public synchronized long gcSpikes() { return gcSpikes; }

    public synchronized long otherSpikes() { return otherSpikes; }

    public synchronized double medianMs() { return medianMs; }

    public synchronized List<Spike> recent() { return new ArrayList<>(recent); }
}
