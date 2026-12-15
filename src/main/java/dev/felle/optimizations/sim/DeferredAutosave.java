package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.function.BooleanSupplier;

/**
 * Chunks a periodic autosave put off, written over the following ticks. Server thread only.
 *
 * <p>Progress never depends on the server having spare time: an overloaded server still writes
 * {@link #FORCED_PER_TICK} chunks a tick, so the time a deferred chunk can stay unwritten is bounded by the queue
 * length. Only the periodic autosave may defer; explicit saves and shutdown keep vanilla's behaviour.
 */
public final class DeferredAutosave {
    public static final int FORCED_PER_TICK = 4;
    /** Vanilla's own cap for eager saving. */
    public static final int MAX_PER_TICK = 20;
    /** Queue at most 2048 fully saturated ticks of eligible work per level. Overflow is saved inline. */
    public static final int MAX_PENDING = 8192;
    private static final int EXAMINED_PER_TICK = 64;

    public interface Chunks {
        /** False once the chunk was saved or unloaded elsewhere. */
        boolean isDirty(long pos);

        /** False while the chunk cannot be saved yet. */
        boolean trySave(long pos);
    }

    private static final ThreadLocal<Integer> PERIODIC_DEPTH = ThreadLocal.withInitial(() -> 0);

    private final LongLinkedOpenHashSet pending = new LongLinkedOpenHashSet();

    public static void enterPeriodic() {
        PERIODIC_DEPTH.set(PERIODIC_DEPTH.get() + 1);
    }

    public static void exitPeriodic() {
        int depth = PERIODIC_DEPTH.get() - 1;
        if (depth <= 0) PERIODIC_DEPTH.remove();
        else PERIODIC_DEPTH.set(depth);
    }

    public static boolean periodicRunning() {
        return PERIODIC_DEPTH.get() > 0;
    }

    /** False means the caller must perform the original save now. Repeated countdowns retain FIFO order. */
    public boolean defer(long pos) {
        if (pending.size() >= MAX_PENDING) return pending.contains(pos);
        pending.add(pos);
        return true;
    }

    public void clear() {
        pending.clear();
    }

    public int size() {
        return pending.size();
    }

    public void drain(Chunks chunks, BooleanSupplier haveTime) {
        int saved = 0;
        int examine = Math.min(pending.size(), EXAMINED_PER_TICK);
        for (int i = 0; i < examine; i++) {
            if (saved >= MAX_PER_TICK || saved >= FORCED_PER_TICK && !haveTime.getAsBoolean()) return;
            long pos = pending.removeFirstLong();
            if (!chunks.isDirty(pos)) continue;
            if (chunks.trySave(pos)) saved++;
            else pending.add(pos); // retried after everything queued behind it
        }
    }
}
