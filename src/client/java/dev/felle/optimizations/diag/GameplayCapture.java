package dev.felle.optimizations.diag;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.Locale;

/** Minecraft-free, bounded collector shared by the client and integrated-server threads. */
public final class GameplayCapture {
    public static final int MAX_SAMPLES_PER_METRIC = 2_000_000;
    public enum Metric { FRAME, CLIENT_TICK, SERVER_TICK }
    private final long startNanos, durationNanos;
    private final LongArrayList[] samples = {new LongArrayList(), new LongArrayList(), new LongArrayList()};
    private final Bucket[] buckets;
    private static final int PAUSED = 1, MENU = 2, UNFOCUSED = 4;
    private final ByteArrayList frameFlags = new ByteArrayList();
    private final LongArrayList frameEnds = new LongArrayList();
    private long endNanos, pausedNanos, menuNanos, unfocusedNanos, peakHeap;
    private boolean closed, limitReached;

    public GameplayCapture(long startNanos, int seconds) {
        if (seconds < 1 || seconds > 600) throw new IllegalArgumentException("duration must be 1..600 seconds");
        this.startNanos = startNanos;
        durationNanos = seconds * 1_000_000_000L;
        buckets = new Bucket[seconds];
        Arrays.setAll(buckets, i -> new Bucket());
    }

    public boolean due(long now) { return now - startNanos >= durationNanos; }
    public synchronized boolean limitReached() { return limitReached; }
    public double elapsedSeconds(long now) { return Math.max(0, now - startNanos) / 1e9; }

    public synchronized void frame(long end, long duration, boolean paused, boolean menu, boolean unfocused) {
        if (!add(Metric.FRAME, end, duration)) return;
        int flags = (paused ? PAUSED : 0) | (menu ? MENU : 0) | (unfocused ? UNFOCUSED : 0);
        frameFlags.add((byte) flags);
        frameEnds.add(end - startNanos);
        if (paused) pausedNanos += duration;
        if (menu) menuNanos += duration;
        if (unfocused) unfocusedNanos += duration;
    }

    public synchronized void tick(Metric metric, long end, long duration) {
        if (metric == Metric.FRAME) throw new IllegalArgumentException("use frame()");
        add(metric, end, duration);
    }

    private boolean add(Metric metric, long end, long duration) {
        // Exclude intervals which began before the command, including a partially observed first tick/frame.
        if (closed || duration <= 0 || end - startNanos < duration) return false;
        LongArrayList values = samples[metric.ordinal()];
        if (values.size() >= MAX_SAMPLES_PER_METRIC) { limitReached = true; return false; }
        values.add(duration);
        Bucket b = bucket(end);
        int index = metric.ordinal();
        b.count[index]++;
        b.total[index] += duration;
        b.max[index] = Math.max(b.max[index], duration);
        return true;
    }

    public synchronized void context(long now, long usedHeap) {
        context(now, usedHeap, -1, -1, -1, -1, -1);
    }

    public synchronized void context(long now, long usedHeap, double allocMibPerSec, int entities, double camSpeedBps, float rainLevel, int chunkQueue) {
        if (closed || now - startNanos < 0) return;
        peakHeap = Math.max(peakHeap, usedHeap);
        Bucket b = bucket(now);
        b.heap = usedHeap;
        b.allocMibPerSec = allocMibPerSec;
        b.entities = entities;
        b.camSpeedBps = camSpeedBps;
        b.rainLevel = rainLevel;
        b.chunkQueue = chunkQueue;
    }

    public synchronized void chunk(long now, boolean loaded) {
        if (closed || now - startNanos < 0) return;
        Bucket b = bucket(now);
        if (loaded) b.loaded++; else b.unloaded++;
    }

    private Bucket bucket(long now) {
        // A final stalled frame may cross the deadline. Retain it in an extended last bucket rather than drop it.
        return buckets[(int) Math.min(buckets.length - 1, Math.max(0, (now - startNanos) / 1_000_000_000L))];
    }

    public synchronized void close(long now) {
        if (closed) return;
        endNanos = now;
        closed = true;
    }

    /** Call on the report worker after close(); expensive sorting happens outside the collector's lock. */
    public Result result() {
        long[][] values = new long[3][];
        BucketResult[] rows;
        double elapsed;
        long paused, menu, unfocused, heap;
        long[] foreground;
        synchronized (this) {
            if (!closed) throw new IllegalStateException("capture is still running");
            for (int i = 0; i < 3; i++) values[i] = samples[i].toLongArray();
            LongArrayList focused = new LongArrayList();
            for (int i = 0; i < frameFlags.size(); i++) {
                if (frameFlags.getByte(i) != 0) continue;
                if (i > 0 && frameFlags.getByte(i - 1) != 0) continue;
                focused.add(values[0][i]);
            }
            foreground = focused.toLongArray();
            elapsed = elapsedSeconds(endNanos);
            int count = Math.min(buckets.length, (int) Math.ceil(elapsed));
            rows = new BucketResult[count];
            for (int i = 0; i < count; i++) {
                Bucket b = buckets[i];
                double width = i == count - 1 ? elapsed - i : 1.0;
                rows[i] = new BucketResult(i, width, b.count.clone(), b.total.clone(), b.max.clone(), b.heap, b.loaded, b.unloaded,
                    b.allocMibPerSec, b.entities, b.camSpeedBps, b.rainLevel, b.chunkQueue);
            }
            paused = pausedNanos; menu = menuNanos; unfocused = unfocusedNanos; heap = peakHeap;
        }
        return new Result(elapsed, Timing.of(values[0]), Timing.of(values[1]), Timing.of(values[2]),
            paused / 1e9, menu / 1e9, unfocused / 1e9, heap, rows, Timing.of(foreground));
    }

    /** Chronological raw intervals. Called after close on the reporting thread. */
    public void writeFrames(Writer out) throws IOException {
        synchronized (this) {
            if (!closed) throw new IllegalStateException("capture is still running");
        }
        out.write("end_ns,duration_ns,paused,menu,unfocused\n");
        for (int i = 0; i < frameFlags.size(); i++) {
            byte flags = frameFlags.getByte(i);
            out.write(frameEnds.getLong(i) + "," + samples[0].getLong(i) + "," + (flags & PAUSED)
                + "," + ((flags & MENU) != 0 ? 1 : 0) + "," + ((flags & UNFOCUSED) != 0 ? 1 : 0) + "\n");
        }
    }

    private static final class Bucket {
        final long[] count = new long[3], total = new long[3], max = new long[3];
        long heap = -1, loaded, unloaded;
        double allocMibPerSec = -1, camSpeedBps = -1;
        int entities = -1, chunkQueue = -1;
        float rainLevel = -1;
    }

    public record BucketResult(int second, double duration, long[] count, long[] total, long[] max, long heap, long loaded, long unloaded,
                               double allocMibPerSec, int entities, double camSpeedBps, float rainLevel, int chunkQueue) {}

    public record Timing(int count, double meanMs, double medianMs, double p95Ms, double p99Ms, double maxMs,
                         double onePercentLowFps, double pointOnePercentLowFps, long over50Ms, long over100Ms) {
        public double fps() { return meanMs == 0 ? 0 : 1000.0 / meanMs; }
        static Timing of(long[] values) {
            if (values.length == 0) return new Timing(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            Arrays.sort(values);
            double total = 0;
            long slow50 = 0, slow100 = 0;
            for (long n : values) { total += n; if (n > 50_000_000L) slow50++; if (n > 100_000_000L) slow100++; }
            return new Timing(values.length, total / values.length / 1e6, percentile(values, .5), percentile(values, .95),
                percentile(values, .99), values[values.length - 1] / 1e6, low(values, .01), low(values, .001), slow50, slow100);
        }
        private static double percentile(long[] values, double fraction) {
            return values[Math.max(0, (int) Math.ceil(values.length * fraction) - 1)] / 1e6;
        }
        private static double low(long[] values, double fraction) {
            int count = Math.max(1, (int) Math.ceil(values.length * fraction));
            double total = 0;
            for (int i = values.length - count; i < values.length; i++) total += values[i];
            return total > 0 ? count * 1e9 / total : 0;
        }
    }

    public record Result(double seconds, Timing frames, Timing clientTicks, Timing serverTicks,
                         double pausedSeconds, double menuSeconds, double unfocusedSeconds, long peakHeap, BucketResult[] buckets, Timing foregroundFrames) {
        public double rate(Timing timing) { return seconds > 0 ? timing.count / seconds : 0; }
        public long loadedChunks() { return Arrays.stream(buckets).mapToLong(BucketResult::loaded).sum(); }
        public long unloadedChunks() { return Arrays.stream(buckets).mapToLong(BucketResult::unloaded).sum(); }

        public String csv(boolean integratedServer) {
            StringBuilder out = new StringBuilder("second,duration_s,frames,fps,frame_mean_ms,frame_max_ms,client_ticks,client_mean_ms,client_max_ms,server_ticks,server_mean_ms,server_max_ms,heap_mib,chunks_loaded,chunks_unloaded,alloc_mib_s,entities,cam_speed_bps,rain,chunk_queue\n");
            for (BucketResult b : buckets) {
                out.append(String.format(Locale.ROOT, "%d,%.6f,%d,%.3f,%.6f,%.6f,%d,%.6f,%.6f,", b.second, b.duration,
                    b.count[0], b.duration > 0 ? b.count[0] / b.duration : 0, mean(b, 0), b.max[0] / 1e6,
                    b.count[1], mean(b, 1), b.max[1] / 1e6));
                if (integratedServer) out.append(String.format(Locale.ROOT, "%d,%.6f,%.6f,", b.count[2], mean(b, 2), b.max[2] / 1e6));
                else out.append(",,,");
                if (b.heap >= 0) out.append(String.format(Locale.ROOT, "%.3f", b.heap / 1048576.0));
                out.append(',').append(b.loaded).append(',').append(b.unloaded).append(',');
                if (b.allocMibPerSec >= 0) out.append(String.format(Locale.ROOT, "%.2f", b.allocMibPerSec));
                out.append(',');
                if (b.entities >= 0) out.append(b.entities);
                out.append(',');
                if (b.camSpeedBps >= 0) out.append(String.format(Locale.ROOT, "%.2f", b.camSpeedBps));
                out.append(',');
                if (b.rainLevel >= 0) out.append(String.format(Locale.ROOT, "%.2f", b.rainLevel));
                out.append(',');
                if (b.chunkQueue >= 0) out.append(b.chunkQueue);
                out.append('\n');
            }
            return out.toString();
        }
        private static double mean(BucketResult b, int metric) { return b.count[metric] == 0 ? 0 : b.total[metric] / (double) b.count[metric] / 1e6; }
    }
}
