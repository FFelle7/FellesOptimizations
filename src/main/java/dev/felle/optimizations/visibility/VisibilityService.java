package dev.felle.optimizations.visibility;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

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
    public enum ConsumerKey { ENTITY, BLOCK_ENTITY, PARTICLE_SECTION }
    /** Targets nobody asked about for this long are dropped. */
    public static final long EVICT_MILLIS = 1000;
    /** A result counts only if the camera has moved less than this many blocks since it was taken. */
    public static final double CAMERA_TOLERANCE = 1.0;
    /** Limit shared ray casting to 20 Hz, independently of the client's frame rate. */
    public static final long PASS_INTERVAL_MILLIS = 50;

    private final OcclusionVolume volume = new OcclusionVolume();
    private final ConcurrentLinkedQueue<Consumer<OcclusionVolume>> volumeOps = new ConcurrentLinkedQueue<>();

    // Render thread only.
    private final EnumMap<ConsumerKey, Long2ObjectOpenHashMap<Target>> consumers = new EnumMap<>(ConsumerKey.class);
    private boolean targetsChanged;

    private volatile Target[] published = new Target[0];
    private volatile double camX, camY, camZ;
    private volatile boolean cameraKnown;

    private final Consumer<Throwable> onFailure;
    private volatile Thread worker;
    private volatile boolean running;

    // Statistics (read by /fellesopt stats).
    public final AtomicLong passes = new AtomicLong();
    public final AtomicLong boxesTested = new AtomicLong();
    public final AtomicLong volumeUpdates = new AtomicLong();
    private volatile long lastPassMicros;
    private volatile int lastPassTargets;
    private volatile int sectionCount;

    public VisibilityService(Consumer<Throwable> onFailure) {
        this.onFailure = onFailure;
        for (ConsumerKey consumer : ConsumerKey.values()) consumers.put(consumer, new Long2ObjectOpenHashMap<>());
    }

    // ---- render thread -----------------------------------------------------------------------------------

    public void setCamera(double x, double y, double z) {
        camX = x;
        camY = y;
        camZ = z;
        cameraKnown = true;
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
        t.minX = minX; t.minY = minY; t.minZ = minZ;
        t.maxX = maxX; t.maxY = maxY; t.maxZ = maxZ;
        t.lastQueried = nowMillis;
        if (!running && worker != null) return false;
        if (!t.hysteresis.hidden(nowMillis)) return false;
        double dx = t.resultCamX - camX, dy = t.resultCamY - camY, dz = t.resultCamZ - camZ;
        return dx * dx + dy * dy + dz * dz <= CAMERA_TOLERANCE * CAMERA_TOLERANCE;
    }

    /** Ends a frame: drops forgotten targets and publishes the target list for the next bounded worker pass. */
    public void endFrame(long nowMillis) {
        for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) {
            ObjectIterator<Target> it = targets.values().iterator();
            while (it.hasNext()) {
                if (nowMillis - it.next().lastQueried > EVICT_MILLIS) {
                    it.remove();
                    targetsChanged = true;
                }
            }
        }
        if (targetsChanged) {
            ArrayList<Target> all = new ArrayList<>();
            for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) all.addAll(targets.values());
            published = all.toArray(new Target[0]);
            targetsChanged = false;
        }
    }

    /** Queues a change to the occlusion volume; applied by the worker before its next pass. Any thread. */
    public void submit(Consumer<OcclusionVolume> op) {
        volumeOps.add(op);
    }

    /** Forgets every block and target, for example after a dimension change. Render thread. */
    public void clear() {
        volumeOps.add(OcclusionVolume::clear);
        for (Long2ObjectOpenHashMap<Target> targets : consumers.values()) targets.clear();
        published = new Target[0];
        targetsChanged = false;
        cameraKnown = false;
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
        worker = null;
        if (t != null) LockSupport.unpark(t);
    }

    private void workerLoop() {
        long nextPass = System.nanoTime();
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
        Consumer<OcclusionVolume> op;
        while ((op = volumeOps.poll()) != null) {
            op.accept(volume);
            volumeUpdates.incrementAndGet();
        }
        sectionCount = volume.sectionCount();
        if (!cameraKnown) return;
        double cx = camX, cy = camY, cz = camZ;
        Target[] list = published;
        for (Target t : list) {
            boolean visible = Raycaster.boxVisible(volume, cx, cy, cz, t.minX, t.minY, t.minZ, t.maxX, t.maxY, t.maxZ);
            t.resultCamX = cx;
            t.resultCamY = cy;
            t.resultCamZ = cz;
            t.hysteresis.report(visible, nowMillis);
        }
        boxesTested.addAndGet(list.length);
        passes.incrementAndGet();
        lastPassTargets = list.length;
        lastPassMicros = (System.nanoTime() - start) / 1000L;
    }

    /** Direct access for tests and diagnostics; only safe on the worker or when no worker runs. */
    public OcclusionVolume volumeForTests() { return volume; }

    static final class Target {
        final long key;
        final Hysteresis hysteresis = new Hysteresis();
        volatile double minX, minY, minZ, maxX, maxY, maxZ;
        volatile double resultCamX, resultCamY, resultCamZ;
        long lastQueried;

        Target(long key) { this.key = key; }
    }
}
