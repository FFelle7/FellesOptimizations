package dev.felle.optimizations.visibility;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;

/**
 * Answers "is this box hidden behind solid blocks?" for every culling consumer.
 *
 * <p>The render thread registers targets and reads decisions; one worker thread owns the {@link OcclusionVolume},
 * applies queued block and chunk updates, and casts rays from the camera to each target's box. Decisions go through
 * {@link Hysteresis}, and a result taken from a camera position more than {@link #CAMERA_TOLERANCE} blocks away from
 * the current one counts as visible. Nothing here references Minecraft classes.
 */
public final class VisibilityService {
    /** Separate maps retain all 64 identity bits, including negative and distant BlockPos coordinates. */
    public enum ConsumerKey { ENTITY, BLOCK_ENTITY, PARTICLE }
    /** Targets nobody asked about for this long are dropped. */
    public static final long EVICT_MILLIS = 1000;
    /** A result counts only if the camera has moved less than this many blocks since it was taken. */
    public static final double CAMERA_TOLERANCE = 1.0;
    /** Limit shared ray casting to 20 Hz, independently of the client's frame rate. */
    public static final long PASS_INTERVAL_MILLIS = 50;

    private final OcclusionVolume volume = new OcclusionVolume();
    private static final int MAX_PENDING = 4096, MAX_PENDING_BYTES = 16 * 1024 * 1024;
    private ArrayDeque<Consumer<OcclusionVolume>> volumeOps = new ArrayDeque<>();
    private int queuedCount, queuedBytes;
    // The worker still owns a detached batch until all of its captured snapshots have been released.
    private int processingCount, processingBytes;
    private volatile long resetEpoch;
    private boolean clearPending;

    // Render thread only.
    private final EnumMap<ConsumerKey, Long2ObjectOpenHashMap<Target>> consumers = new EnumMap<>(ConsumerKey.class);
    private boolean targetsChanged;
    private long nextEvictionMillis;
    private final AtomicLong queuedRevision = new AtomicLong();
    private final Object volumeQueueLock = new Object();

    private volatile Target[] published = new Target[0];
    private volatile CameraSample camera;

    private final Consumer<Throwable> onFailure;
    private volatile Thread worker;
    private volatile boolean running;
    private volatile boolean workerStarted;

    // Statistics (read by /fellesopt stats).
    public final AtomicLong passes = new AtomicLong();
    public final AtomicLong exactReuses = new AtomicLong();
    public final AtomicLong rayTests = new AtomicLong();
    private final boolean reuse;
    public final AtomicLong boxesTested = new AtomicLong();
    public final AtomicLong volumeUpdates = new AtomicLong();
    private volatile long lastPassMicros;
    private volatile int lastPassTargets;
    private volatile int sectionCount;

    public VisibilityService(Consumer<Throwable> onFailure) {
        this(onFailure, Boolean.getBoolean("fellesopt.reuseRays"));
    }

    VisibilityService(Consumer<Throwable> onFailure, boolean reuse) {
        this.reuse = reuse;
        this.onFailure = onFailure;
        for (ConsumerKey consumer : ConsumerKey.values()) consumers.put(consumer, new Long2ObjectOpenHashMap<>());
    }

    // ---- render thread -----------------------------------------------------------------------------------

    public void setCamera(double x, double y, double z) {
        CameraSample old = camera;
        if (old == null || old.x != x || old.y != y || old.z != z) camera = new CameraSample(x, y, z);
    }

    /**
     * Registers or refreshes a target and returns whether it should be hidden now. A new target is always visible
     * until the worker has looked at it twice.
     */
    public boolean hidden(long key, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long nowMillis) {
        return hidden(ConsumerKey.ENTITY, key, minX, minY, minZ, maxX, maxY, maxZ, nowMillis);
    }

    public boolean hidden(ConsumerKey consumer, long key, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long nowMillis) {
        Long2ObjectOpenHashMap<Target> targets = consumers.get(consumer);
        Target t = targets.get(key);
        if (t == null) {
            t = new Target(key);
            targets.put(key, t);
            targetsChanged = true;
        }
        Bounds bounds = t.bounds;
        if (bounds == null || !bounds.matches(minX, minY, minZ, maxX, maxY, maxZ)) {
            t.bounds = new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        }
        t.lastQueried = nowMillis;
        if (!running && workerStarted) return false;
        Result result = t.result;
        CameraSample current = camera;
        return result != null && result.streak >= Hysteresis.HIDE_AFTER && result.bounds == t.bounds
            && result.revision == queuedRevision.get() && current != null && result.camera.near(current)
            && nowMillis >= result.at && nowMillis - result.at <= Hysteresis.STALE_MILLIS;
    }

    /** Ends a frame: drops forgotten targets and publishes the target list for the next bounded worker pass. */
    public void endFrame(long nowMillis) {
        if (nowMillis >= nextEvictionMillis) {
            nextEvictionMillis = nowMillis + 250;
            for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) {
                ObjectIterator<Target> it = targets.values().iterator();
                while (it.hasNext()) {
                    if (nowMillis - it.next().lastQueried > EVICT_MILLIS) {
                        it.remove();
                        targetsChanged = true;
                    }
                }
            }
        }
        if (targetsChanged) {
            // Only the render thread changes membership. Fill one fresh array in the same
            // consumer and map iteration order, leaving any in-flight worker snapshot intact.
            Target[] next = new Target[targetCount()];
            int index = 0;
            for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) {
                if (targets.isEmpty()) continue;
                for (Target target : targets.values()) next[index++] = target;
            }
            published = next;
            targetsChanged = false;
        }
    }

    /** Returns false when pending work was discarded and the caller must resnapshot loaded columns. */
    public boolean submit(Consumer<OcclusionVolume> op) { return submit(op, 0); }

    public boolean submit(Consumer<OcclusionVolume> op, int estimatedBytes) {
        return enqueue(op, 1, estimatedBytes);
    }

    /** Publish one column in FIFO order. Limits are still charged per section, including uniform sections. */
    boolean submitColumn(int sectionCount, long estimatedBytes, ObjIntConsumer<OcclusionVolume> applySection) {
        return enqueue(new ColumnUpdate(sectionCount, applySection), sectionCount, estimatedBytes);
    }

    private boolean enqueue(Consumer<OcclusionVolume> op, int count, long estimatedBytes) {
        synchronized (volumeQueueLock) {
            if (count <= 0 || count > MAX_PENDING - queuedCount - processingCount || estimatedBytes < 0
                    || estimatedBytes > MAX_PENDING_BYTES - queuedBytes - processingBytes) {
                resetVolumeQueue();
                return false;
            }
            queuedRevision.addAndGet(count);
            queuedCount += count;
            queuedBytes += (int) estimatedBytes;
            volumeOps.add(op);
            return true;
        }
    }

    private final class ColumnUpdate implements Consumer<OcclusionVolume> {
        private final long epoch = resetEpoch;
        private final int count;
        private final ObjIntConsumer<OcclusionVolume> applySection;

        ColumnUpdate(int count, ObjIntConsumer<OcclusionVolume> applySection) {
            this.count = count;
            this.applySection = applySection;
        }

        @Override public void accept(OcclusionVolume target) {
            int done = 0;
            try {
                while (done < count && epoch == resetEpoch) {
                    applySection.accept(target, done);
                    done++;
                }
            } finally {
                volumeUpdates.addAndGet(done);
            }
        }
    }

    public boolean hasSnapshotCapacity(int sectionCount, int bytesPerSection) {
        synchronized (volumeQueueLock) {
            return sectionCount >= 0 && bytesPerSection >= 0
                && sectionCount <= MAX_PENDING - queuedCount - processingCount
                && (long) sectionCount * bytesPerSection <= MAX_PENDING_BYTES - queuedBytes - processingBytes;
        }
    }

    private void resetVolumeQueue() {
        queuedRevision.incrementAndGet();
        resetEpoch++;
        volumeOps.clear();
        queuedCount = queuedBytes = 0;
        clearPending = true;
    }

    /** Forgets every block and target, for example after a dimension change. Render thread. */
    public void clear() {
        synchronized (volumeQueueLock) { resetVolumeQueue(); }
        for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) {
            targets.clear();
            targets.trim();
        }
        published = new Target[0];
        targetsChanged = false;
        camera = null;
        nextEvictionMillis = 0;
    }

    public int targetCount() {
        int count = 0;
        for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) count += targets.size();
        return count;
    }

    public long lastPassMicros() { return lastPassMicros; }

    public int lastPassTargets() { return lastPassTargets; }

    public int sectionCount() { return sectionCount; }

    public boolean running() { return running; }

    // ---- worker ------------------------------------------------------------------------------------------

    public synchronized void start() {
        if (worker != null) return;
        queuedRevision.incrementAndGet();
        workerStarted = true;
        running = true;
        Thread t = new Thread(this::workerLoop, "FellesOptimizations-Visibility");
        t.setDaemon(true);
        t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        worker = t;
        t.start();
    }

    public synchronized void stop() {
        running = false;
        Thread t = worker;
        if (t != null) LockSupport.unpark(t);
    }

    private void workerLoop() {
        long nextPass = System.nanoTime();
        try {
            workUntilStopped(nextPass);
        } finally {
            synchronized (this) { worker = null; }
        }
    }

    private void workUntilStopped(long nextPass) {
        while (running) {
            long delay = nextPass - System.nanoTime();
            if (delay > 0) {
                LockSupport.parkNanos(this, delay);
                continue;
            }
            try {
                runPass(System.nanoTime() / 1_000_000L);
            } catch (Throwable t) {
                running = false;
                onFailure.accept(t);
                return;
            }
            nextPass = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PASS_INTERVAL_MILLIS);
        }
    }

    /** One worker pass: apply volume updates, then cast rays for every published target. Public for tests. */
    public void runPass(long nowMillis) {
        long start = System.nanoTime();
        long revision, epoch;
        boolean clear;
        ArrayDeque<Consumer<OcclusionVolume>> batch = null;
        synchronized (volumeQueueLock) {
            revision = queuedRevision.get();
            epoch = resetEpoch;
            clear = clearPending;
            clearPending = false;
            if (!volumeOps.isEmpty()) {
                batch = volumeOps;
                processingCount = queuedCount;
                processingBytes = queuedBytes;
                volumeOps = new ArrayDeque<>();
                queuedCount = queuedBytes = 0;
            }
        }
        try {
            if (clear) {
                volume.clear();
                volumeUpdates.incrementAndGet();
            }
            if (batch != null) {
                while (!batch.isEmpty() && epoch == resetEpoch) {
                    Consumer<OcclusionVolume> op = batch.removeFirst();
                    op.accept(volume);
                    if (!(op instanceof ColumnUpdate)) volumeUpdates.incrementAndGet();
                }
            }
        } finally {
            if (batch != null) {
                batch.clear();
                synchronized (volumeQueueLock) {
                    processingCount = processingBytes = 0;
                }
            }
        }
        sectionCount = volume.sectionCount();
        CameraSample eye = camera;
        if (eye == null || revision != queuedRevision.get()) return;
        Target[] list = published;
        int hits = 0, casts = 0;
        for (Target t : list) {
            Bounds bounds = t.bounds;
            if (bounds == null) continue;
            Result previous = t.result;
            boolean visible;
            // "Near" is solely a hysteresis condition. Reuse requires the exact immutable inputs.
            if (reuse && previous != null && previous.camera == eye && previous.bounds == bounds
                    && previous.revision == revision && nowMillis >= previous.at
                    && nowMillis - previous.at <= Hysteresis.STALE_MILLIS) {
                visible = previous.streak == 0;
                hits++;
            } else {
                visible = Raycaster.boxVisible(volume, eye.x, eye.y, eye.z, bounds.x0, bounds.y0, bounds.z0,
                    bounds.x1, bounds.y1, bounds.z1);
                casts++;
            }
            boolean consecutive = previous != null && previous.bounds == bounds && previous.revision == revision
                && previous.camera.near(eye) && nowMillis - previous.at <= Hysteresis.STALE_MILLIS;
            int streak = visible ? 0 : consecutive ? Math.min(previous.streak + 1, Hysteresis.HIDE_AFTER) : 1;
            t.result = new Result(bounds, eye, revision, nowMillis, streak);
        }
        boxesTested.addAndGet(list.length);
        if (hits != 0) exactReuses.addAndGet(hits);
        if (casts != 0) rayTests.addAndGet(casts);
        passes.incrementAndGet();
        lastPassTargets = list.length;
        lastPassMicros = (System.nanoTime() - start) / 1000L;
    }

    /** Direct access for tests and diagnostics; only safe on the worker or when no worker runs. */
    public OcclusionVolume volumeForTests() { return volume; }

    static final class Target {
        final long key;
        volatile Bounds bounds;
        volatile Result result;
        long lastQueried;

        Target(long key) { this.key = key; }
    }

    private record CameraSample(double x, double y, double z) {
        boolean near(CameraSample other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz <= CAMERA_TOLERANCE * CAMERA_TOLERANCE;
        }
    }

    private record Bounds(double x0, double y0, double z0, double x1, double y1, double z1) {
        boolean matches(double x0, double y0, double z0, double x1, double y1, double z1) {
            return this.x0 == x0 && this.y0 == y0 && this.z0 == z0 && this.x1 == x1 && this.y1 == y1 && this.z1 == z1;
        }
    }

    private record Result(Bounds bounds, CameraSample camera, long revision, long at, int streak) {}
}
