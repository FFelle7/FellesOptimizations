package dev.felle.optimizations.diag;

import java.util.Arrays;

/** Frame-time summaries. Pure Java, used by the benchmark and the tests. */
public final class FrameStats {
    private FrameStats() {}

    /**
     * @param meanMs        mean frame time
     * @param meanFps       frames per second implied by the mean frame time
     * @param onePercentLowFps frames per second implied by the mean of the slowest 1% of frames (at least one frame)
     * @param p99Ms         99th percentile frame time
     * @param frames        number of frames measured
     */
    public record Summary(double meanMs, double meanFps, double onePercentLowFps, double p99Ms, int frames) {
        public static final Summary EMPTY = new Summary(0, 0, 0, 0, 0);
    }

    public static Summary summarize(long[] frameNanos, int count) {
        if (count <= 0) return Summary.EMPTY;
        long[] sorted = Arrays.copyOf(frameNanos, count);
        Arrays.sort(sorted);
        double sum = 0;
        for (long v : sorted) sum += v;
        double meanMs = sum / count / 1.0e6;
        int slowCount = Math.max(1, (int) Math.ceil(count * 0.01));
        double slowSum = 0;
        for (int i = count - slowCount; i < count; i++) slowSum += sorted[i];
        double slowMeanMs = slowSum / slowCount / 1.0e6;
        int p99Index = Math.min(count - 1, (int) Math.ceil(count * 0.99) - 1);
        double p99Ms = sorted[Math.max(0, p99Index)] / 1.0e6;
        return new Summary(meanMs, meanMs > 0 ? 1000.0 / meanMs : 0, slowMeanMs > 0 ? 1000.0 / slowMeanMs : 0, p99Ms, count);
    }
}
