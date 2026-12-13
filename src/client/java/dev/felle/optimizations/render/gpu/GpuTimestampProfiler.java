package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import java.util.OptionalLong;

/**
 * Non-blocking asynchronous GPU timestamp query ring using RenderPearl's {@link GpuQueryPool}.
 *
 * <p>Never waits for the current frame. Reads results from completed prior slots only, counting dropped/unavailable
 * queries so GPU timing never perturbs CPU frame pacing.
 */
public final class GpuTimestampProfiler implements AutoCloseable {
    private static final int PAIRS = 8;

    private GpuQueryPool pool;
    private boolean unsupported;
    private final boolean[] pending = new boolean[PAIRS];
    private final long[] writtenFrame = new long[PAIRS];
    private int writeCursor;
    private int activeSlot = -1;

    private long readySamples;
    private long droppedSamples;
    private long totalNanos;
    private long minNanos = Long.MAX_VALUE;
    private long maxNanos;

    public void pollReady() {
        if (pool == null) return;
        for (int i = 0; i < PAIRS; i++) {
            if (!pending[i]) continue;
            OptionalLong start = pool.getValue(i * 2);
            OptionalLong end = pool.getValue(i * 2 + 1);
            if (start.isPresent() && end.isPresent()) {
                long delta = end.getAsLong() - start.getAsLong();
                if (delta >= 0L && delta < 5_000_000_000L) {
                    readySamples++;
                    totalNanos += delta;
                    if (delta < minNanos) minNanos = delta;
                    if (delta > maxNanos) maxNanos = delta;
                } else {
                    droppedSamples++;
                }
                pending[i] = false;
            }
        }
    }

    public boolean beginSpan(RenderPass pass, long frame) {
        if (unsupported) return false;
        if (pool == null) {
            try {
                pool = RenderSystem.getDevice().createTimestampQueryPool(PAIRS * 2);
            } catch (Throwable t) {
                unsupported = true;
                return false;
            }
        }
        pollReady();
        int slot = writeCursor;
        if (pending[slot]) {
            droppedSamples++;
            activeSlot = -1;
            return false;
        }
        pass.writeTimestamp(pool, slot * 2);
        activeSlot = slot;
        writtenFrame[slot] = frame;
        return true;
    }

    public void endSpan(RenderPass pass) {
        if (activeSlot < 0 || pool == null) return;
        int slot = activeSlot;
        activeSlot = -1;
        pass.writeTimestamp(pool, slot * 2 + 1);
        pending[slot] = true;
        writeCursor = (slot + 1) % PAIRS;
    }

    public long readySamples() { return readySamples; }
    public long droppedSamples() { return droppedSamples; }
    public double meanMicros() { return readySamples == 0 ? 0.0 : (totalNanos / (double) readySamples) / 1_000.0; }
    public double minMicros() { return readySamples == 0 ? 0.0 : minNanos / 1_000.0; }
    public double maxMicros() { return readySamples == 0 ? 0.0 : maxNanos / 1_000.0; }

    public void resetCounters() {
        readySamples = droppedSamples = totalNanos = maxNanos = 0L;
        minNanos = Long.MAX_VALUE;
    }

    @Override
    public void close() {
        if (pool != null) {
            pool.close();
            pool = null;
        }
        activeSlot = -1;
        for (int i = 0; i < PAIRS; i++) pending[i] = false;
    }
}
