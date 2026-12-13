package dev.felle.optimizations.sim.worldgen;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Deadlock-free, spatial-locked parallel scheduler for world-generation stages that vanilla serializes on
 * {@code ConsecutiveExecutor("worldgen")} (WG-5: {@code FEATURES}, {@code STRUCTURE_REFERENCES}, {@code SPAWN}).
 *
 * <p>Uses atomic all-or-nothing region reservation per level: a task at {@code (cx, cz)} with write radius {@code r}
 * executes concurrently with active tasks iff {@code |cx - ax| > r + ar || |cz - az| > r + ar} for every active task,
 * and never overtakes an earlier waiting task it overlaps, so overlapping steps keep vanilla's submission order.
 * No worker thread ever blocks while holding a spatial reservation, eliminating deadlocks by construction.
 */
public final class ParallelWorldgenScheduler {
    private static final IdentityHashMap<Object, ParallelWorldgenScheduler> BY_OWNER = new IdentityHashMap<>();

    public static final LongAdder TASKS_DISPATCHED = new LongAdder();
    public static final LongAdder TASKS_DEFERRED_CONFLICT = new LongAdder();
    public static final LongAdder TASKS_DEFERRED_CAPACITY = new LongAdder();
    public static final AtomicInteger PEAK_CONCURRENT = new AtomicInteger();

    private static final class Entry<T> {
        final int cx, cz, radius;
        final Supplier<CompletableFuture<T>> work;
        final CompletableFuture<T> result = new CompletableFuture<>();
        /** Release the area when the work returns rather than when its future completes. */
        boolean releaseOnReturn;

        Entry(int cx, int cz, int radius, Supplier<CompletableFuture<T>> work) {
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
            this.work = work;
        }

        boolean conflictsWith(Entry<?> other) {
            int limit = this.radius + other.radius;
            return Math.abs(this.cx - other.cx) <= limit && Math.abs(this.cz - other.cz) <= limit;
        }
    }

    private final Executor workerPool;
    private final int maxWorkers;
    private final List<Entry<?>> active = new ArrayList<>();
    private final ArrayDeque<Entry<?>> waiting = new ArrayDeque<>();
    /** How many waiting tasks cover each chunk, so a newcomer sees an overlap without scanning the queue. */
    private final Long2IntOpenHashMap waitingCover = new Long2IntOpenHashMap();
    private static final int SCAN_LIMIT = 256;
    private boolean closed;

    public ParallelWorldgenScheduler(Executor workerPool, int maxWorkers) {
        this.workerPool = workerPool;
        this.maxWorkers = Math.max(1, maxWorkers);
    }

    public static int defaultWorkerCap(boolean dedicatedServer) {
        int override = Integer.getInteger("fellesopt.parallelWorldgenWorkers", 0);
        if (override > 0) return override;
        int cores = Runtime.getRuntime().availableProcessors();
        if (dedicatedServer) {
            return Math.max(2, cores - 2);
        }
        // Integrated singleplayer: leave half the cores for Render thread + Sodium meshing threads.
        return Math.max(2, cores / 2);
    }

    public static synchronized ParallelWorldgenScheduler forOwner(Object owner, Executor pool, boolean dedicatedServer) {
        return BY_OWNER.computeIfAbsent(owner, k -> new ParallelWorldgenScheduler(pool, defaultWorkerCap(dedicatedServer)));
    }

    public static synchronized void clearAll() {
        for (ParallelWorldgenScheduler s : BY_OWNER.values()) {
            s.close();
        }
        BY_OWNER.clear();
    }

    public int maxWorkers() { return maxWorkers; }

    public <T> CompletableFuture<T> submit(int cx, int cz, int lockRadius, Supplier<CompletableFuture<T>> work) {
        return submit(new Entry<>(cx, cz, Math.max(0, lockRadius), work));
    }

    /**
     * For a step that writes its chunks only while {@code work} runs and then waits on another thread: the area is
     * released as soon as the call returns; the returned future still completes with the step.
     */
    public <T> CompletableFuture<T> submitWhileRunning(int cx, int cz, int lockRadius, Supplier<CompletableFuture<T>> work) {
        Entry<T> entry = new Entry<>(cx, cz, Math.max(0, lockRadius), work);
        entry.releaseOnReturn = true;
        return submit(entry);
    }

    private <T> CompletableFuture<T> submit(Entry<T> entry) {
        boolean runNow = false;
        synchronized (this) {
            if (closed) {
                entry.result.cancel(false);
                return entry.result;
            }
            if (active.size() < maxWorkers && !conflictsAny(entry) && !overlapsWaiting(entry)) {
                active.add(entry);
                updatePeak(active.size());
                runNow = true;
            } else {
                if (active.size() >= maxWorkers) TASKS_DEFERRED_CAPACITY.increment();
                else TASKS_DEFERRED_CONFLICT.increment();
                waiting.addLast(entry);
                cover(entry, 1);
            }
        }
        if (runNow) {
            launch(entry);
        }
        return entry.result;
    }

    private void cover(Entry<?> entry, int delta) {
        for (int dx = -entry.radius; dx <= entry.radius; dx++) {
            for (int dz = -entry.radius; dz <= entry.radius; dz++) {
                long cell = cell(entry.cx + dx, entry.cz + dz);
                if (waitingCover.addTo(cell, delta) + delta == 0) waitingCover.remove(cell);
            }
        }
    }

    private static long cell(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private boolean overlapsWaiting(Entry<?> entry) {
        if (waitingCover.isEmpty()) return false;
        for (int dx = -entry.radius; dx <= entry.radius; dx++) {
            for (int dz = -entry.radius; dz <= entry.radius; dz++) {
                if (waitingCover.containsKey(cell(entry.cx + dx, entry.cz + dz))) return true;
            }
        }
        return false;
    }

    private boolean conflictsAny(Entry<?> candidate) {
        for (int i = 0; i < active.size(); i++) {
            if (candidate.conflictsWith(active.get(i))) return true;
        }
        return false;
    }

    private <T> void launch(Entry<T> entry) {
        TASKS_DISPATCHED.increment();
        try {
            workerPool.execute(() -> runEntry(entry));
        } catch (Throwable t) {
            finishEntry(entry);
            entry.result.completeExceptionally(t);
        }
    }

    private <T> void runEntry(Entry<T> entry) {
        CompletableFuture<T> inner;
        try {
            inner = entry.work.get();
        } catch (Throwable t) {
            finishEntry(entry);
            entry.result.completeExceptionally(t);
            return;
        }
        if (entry.releaseOnReturn) {
            finishEntry(entry);
            if (inner == null) entry.result.complete(null);
            else forwardCompletion(inner, entry.result);
            return;
        }
        if (inner == null) {
            finishEntry(entry);
            entry.result.complete(null);
            return;
        }
        if (inner.isDone()) {
            finishEntry(entry);
            forwardCompletion(inner, entry.result);
            return;
        }
        inner.whenComplete((val, err) -> {
            finishEntry(entry);
            if (err != null) entry.result.completeExceptionally(err);
            else entry.result.complete(val);
        });
    }

    private static <T> void forwardCompletion(CompletableFuture<T> src, CompletableFuture<T> dst) {
        src.whenComplete((val, err) -> {
            if (err != null) dst.completeExceptionally(err);
            else dst.complete(val);
        });
    }

    private void finishEntry(Entry<?> finished) {
        List<Entry<?>> toLaunch = null;
        synchronized (this) {
            active.remove(finished);
            if (!closed && !waiting.isEmpty()) {
                // In queue order; a task passed over blocks the later ones that overlap it.
                List<Entry<?>> passed = new ArrayList<>();
                Iterator<Entry<?>> it = waiting.iterator();
                int scanned = 0;
                while (it.hasNext() && active.size() < maxWorkers && scanned++ < SCAN_LIMIT) {
                    Entry<?> next = it.next();
                    if (conflictsAny(next) || conflictsWithAny(next, passed)) {
                        passed.add(next);
                        continue;
                    }
                    it.remove();
                    cover(next, -1);
                    active.add(next);
                    updatePeak(active.size());
                    if (toLaunch == null) toLaunch = new ArrayList<>(4);
                    toLaunch.add(next);
                }
            }
        }
        if (toLaunch != null) {
            for (int i = 0; i < toLaunch.size(); i++) {
                launch(toLaunch.get(i));
            }
        }
    }

    private static boolean conflictsWithAny(Entry<?> candidate, List<Entry<?>> others) {
        for (int i = 0; i < others.size(); i++) {
            if (candidate.conflictsWith(others.get(i))) return true;
        }
        return false;
    }

    private static void updatePeak(int current) {
        int prev;
        while (current > (prev = PEAK_CONCURRENT.get())) {
            if (PEAK_CONCURRENT.compareAndSet(prev, current)) break;
        }
    }

    public synchronized void close() {
        closed = true;
        waitingCover.clear();
        while (!waiting.isEmpty()) {
            waiting.pollFirst().result.cancel(false);
        }
    }

    public static String summary() {
        return String.format(Locale.ROOT,
            "ParallelWorldgen(WG-5): dispatched=%d deferred_conflict=%d deferred_capacity=%d peak_concurrent=%d",
            TASKS_DISPATCHED.sum(), TASKS_DEFERRED_CONFLICT.sum(), TASKS_DEFERRED_CAPACITY.sum(), PEAK_CONCURRENT.get());
    }
}
