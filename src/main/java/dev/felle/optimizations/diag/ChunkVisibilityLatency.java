package dev.felle.optimizations.diag;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.Arrays;
import java.util.Locale;

/**
 * Optional F6 trace. A sender owns its pending times. Only the integrated connection publishes
 * dispatch timestamps to the client. Section eligibility is a sampled renderer predicate, not
 * proof of mesh upload, a draw, or on-screen pixels. Client callbacks run on the client owner.
 */
public final class ChunkVisibilityLatency {
    private static final int MAX_TRACKED = 4096;
    private static final int MAX_TRACKED_VISIBLE = 512;
    private static final int MAX_SAMPLES = 2048;

    @FunctionalInterface
    public interface SectionVisibilityProbe {
        boolean isSectionCompiledAndVisible(int chunkX, int blockY, int chunkZ);
    }

    @FunctionalInterface
    public interface NeighborReadinessProbe {
        boolean areAll8NeighborsLoaded(int chunkX, int chunkZ);
    }

    private static final Long2LongOpenHashMap PENDING_NS = new Long2LongOpenHashMap(1024);
    private static final Long2LongOpenHashMap SENT_NS = new Long2LongOpenHashMap(1024);
    private static final Long2LongOpenHashMap RECV_NS = new Long2LongOpenHashMap(1024);
    private static final Long2LongOpenHashMap FORWARD_FLAG = new Long2LongOpenHashMap(1024);

    // Awaiting the first positive renderer predicate, in installation order.
    private static final Long2LongLinkedOpenHashMap VISIBLE_INSTALL_NS = new Long2LongLinkedOpenHashMap(256);
    private static final Long2LongOpenHashMap VISIBLE_NEIGHBORS_NS = new Long2LongOpenHashMap(256);
    private static final Long2LongOpenHashMap VISIBLE_PENDING_NS = new Long2LongOpenHashMap(256);
    private static final Long2LongOpenHashMap VISIBLE_FWD_FLAG = new Long2LongOpenHashMap(256);
    private static final Long2IntOpenHashMap VISIBLE_SAMPLE_Y = new Long2IntOpenHashMap(256);
    private static long probeRevision;
    private static boolean polling;

    private static final float[] QUEUE_TO_SEND_ALL_MS = new float[MAX_SAMPLES];
    private static final float[] QUEUE_TO_SEND_FWD_MS = new float[MAX_SAMPLES];
    private static final float[] SEND_TO_RECV_MS = new float[MAX_SAMPLES];
    private static final float[] RECV_TO_INSTALL_MS = new float[MAX_SAMPLES];
    private static final float[] INSTALL_TO_NEIGHBORS_MS = new float[MAX_SAMPLES];
    private static final float[] NEIGHBORS_TO_VISIBLE_MS = new float[MAX_SAMPLES];
    private static final float[] INSTALL_TO_VISIBLE_MS = new float[MAX_SAMPLES];
    private static final float[] E2E_INSTALL_ALL_MS = new float[MAX_SAMPLES];
    private static final float[] E2E_INSTALL_FWD_MS = new float[MAX_SAMPLES];
    private static final float[] TRUE_E2E_ALL_MS = new float[MAX_SAMPLES];
    private static final float[] TRUE_E2E_FWD_MS = new float[MAX_SAMPLES];

    // Load only for a trace. All four windows share a single index in order of observed eligibility.
    private static final class MatchedForward {
        static final float[] TO_INSTALL = new float[MAX_SAMPLES];
        static final float[] TO_NEIGHBORS = new float[MAX_SAMPLES];
        static final float[] TO_ELIGIBLE = new float[MAX_SAMPLES];
        static final float[] TOTAL = new float[MAX_SAMPLES];
    }
    private static int matchedForwardCount;

    private static int q2sAllCount, q2sFwdCount, s2rCount, r2iCount, i2nCount, n2vCount, i2vCount;
    private static int e2eInstallAllCount, e2eInstallFwdCount, trueE2eAllCount, trueE2eFwdCount;
    private static long totalPending, totalSent, totalRecv, totalInstalled, totalFirstVisible, droppedEvictions;
    private static volatile boolean sameJvmSession;
    private static volatile long epoch;
    private static long canceled, unobserved, unmatched;

    static {
        PENDING_NS.defaultReturnValue(-1L);
        SENT_NS.defaultReturnValue(-1L);
        RECV_NS.defaultReturnValue(-1L);
        FORWARD_FLAG.defaultReturnValue(0L);
        VISIBLE_INSTALL_NS.defaultReturnValue(-1L);
        VISIBLE_NEIGHBORS_NS.defaultReturnValue(-1L);
        VISIBLE_PENDING_NS.defaultReturnValue(-1L);
        VISIBLE_FWD_FLAG.defaultReturnValue(0L);
        VISIBLE_SAMPLE_Y.defaultReturnValue(64);
    }

    private ChunkVisibilityLatency() {}

    public static synchronized void reset() {
        epoch++;
        probeRevision++;
        matchedForwardCount = 0;
        canceled = unobserved = unmatched = 0;
        PENDING_NS.clear();
        SENT_NS.clear();
        RECV_NS.clear();
        FORWARD_FLAG.clear();
        VISIBLE_INSTALL_NS.clear();
        VISIBLE_NEIGHBORS_NS.clear();
        VISIBLE_PENDING_NS.clear();
        VISIBLE_FWD_FLAG.clear();
        VISIBLE_SAMPLE_Y.clear();
        q2sAllCount = q2sFwdCount = s2rCount = r2iCount = i2nCount = n2vCount = i2vCount = 0;
        e2eInstallAllCount = e2eInstallFwdCount = trueE2eAllCount = trueE2eFwdCount = 0;
        totalPending = totalSent = totalRecv = totalInstalled = totalFirstVisible = droppedEvictions = 0;
        sameJvmSession = false;
    }

    /** One bounded map per PlayerChunkSender. No level, player or packet references. */
    public static final class Sender {
        private final Long2LongLinkedOpenHashMap queued = new Long2LongLinkedOpenHashMap(16);
        private Object dimension;
        private long generation;

        public void pending(Object dimension, long key) {
            synchronized (ChunkVisibilityLatency.class) {
                if (generation != epoch || dimension != this.dimension) {
                    if (generation == epoch) canceled += queued.size();
                    queued.clear();
                    generation = epoch;
                    this.dimension = dimension;
                }
                if (queued.containsKey(key)) return;
                if (queued.size() >= MAX_TRACKED) {
                    queued.removeFirstLong();
                    droppedEvictions++;
                }
                queued.put(key, System.nanoTime());
                totalPending++;
            }
        }

        public void drop(long key) {
            synchronized (ChunkVisibilityLatency.class) {
                if (generation == epoch && queued.containsKey(key)) {
                    queued.remove(key);
                    canceled++;
                }
            }
        }

        public void dispatch(Object dimension, long key, boolean forward, boolean memory) {
            synchronized (ChunkVisibilityLatency.class) {
                totalSent++;
                long now = System.nanoTime();
                long start = -1;
                if (generation == epoch && this.dimension == dimension && queued.containsKey(key)) {
                    start = queued.remove(key);
                    float ms = (now - start) * 1e-6f;
                    record(QUEUE_TO_SEND_ALL_MS, q2sAllCount++, ms);
                    if (forward) record(QUEUE_TO_SEND_FWD_MS, q2sFwdCount++, ms);
                } else {
                    unmatched++;
                }
                if (!memory) return;
                sameJvmSession = true;
                if (PENDING_NS.size() >= MAX_TRACKED) {
                    droppedEvictions += PENDING_NS.size();
                    PENDING_NS.clear();
                    SENT_NS.clear();
                    FORWARD_FLAG.clear();
                }
                PENDING_NS.put(key, start);
                SENT_NS.put(key, now);
                FORWARD_FLAG.put(key, forward ? 1L : 0L);
            }
        }
    }

    public static synchronized void onClientReceived(long packedChunkPos) {
        long now = System.nanoTime();
        totalRecv++;
        if (sameJvmSession) {
            long tSent = SENT_NS.remove(packedChunkPos);
            if (tSent >= 0L && now >= tSent) {
                record(SEND_TO_RECV_MS, s2rCount++, (now - tSent) * 1e-6f);
            }
        }
        if (RECV_NS.size() >= MAX_TRACKED) {
            droppedEvictions += RECV_NS.size();
            RECV_NS.clear();
        }
        RECV_NS.put(packedChunkPos, now);
    }

    public static synchronized void onClientChunkInstalled(long packedChunkPos, int surfaceBlockY) {
        probeRevision++;
        // Even a replacement with an unobserved packet must retire the previous surface and timing.
        forgetProbe(packedChunkPos);
        long tRecv = RECV_NS.remove(packedChunkPos);
        if (tRecv < 0L) return;
        long now = System.nanoTime();
        totalInstalled++;
        if (now >= tRecv) {
            record(RECV_TO_INSTALL_MS, r2iCount++, (now - tRecv) * 1e-6f);
        }
        long tPending = -1L;
        boolean fwd = false;
        if (sameJvmSession) {
            tPending = PENDING_NS.remove(packedChunkPos);
            fwd = FORWARD_FLAG.remove(packedChunkPos) != 0L;
            if (tPending >= 0L && now >= tPending) {
                float e2e = (now - tPending) * 1e-6f;
                record(E2E_INSTALL_ALL_MS, e2eInstallAllCount++, e2e);
                if (fwd) {
                    record(E2E_INSTALL_FWD_MS, e2eInstallFwdCount++, e2e);
                }
            }
        }
        if (VISIBLE_INSTALL_NS.size() >= MAX_TRACKED_VISIBLE) {
            forgetProbe(VISIBLE_INSTALL_NS.firstLongKey());
            droppedEvictions++;
        }
        VISIBLE_INSTALL_NS.put(packedChunkPos, now);
        if (tPending >= 0L) {
            VISIBLE_PENDING_NS.put(packedChunkPos, tPending);
        }
        if (fwd) {
            VISIBLE_FWD_FLAG.put(packedChunkPos, 1L);
        }
        VISIBLE_SAMPLE_Y.put(packedChunkPos, surfaceBlockY);
    }

    public static synchronized void onClientChunkUnloaded(long packedChunkPos) {
        probeRevision++;
        RECV_NS.remove(packedChunkPos);
        SENT_NS.remove(packedChunkPos);
        PENDING_NS.remove(packedChunkPos);
        FORWARD_FLAG.remove(packedChunkPos);
        forgetProbe(packedChunkPos);
    }

    private static void forgetProbe(long packedChunkPos) {
        if (VISIBLE_INSTALL_NS.remove(packedChunkPos) != -1) unobserved++;
        VISIBLE_NEIGHBORS_NS.remove(packedChunkPos);
        VISIBLE_PENDING_NS.remove(packedChunkPos);
        VISIBLE_FWD_FLAG.remove(packedChunkPos);
        VISIBLE_SAMPLE_Y.remove(packedChunkPos);
    }

    public static void pollFirstVisible(SectionVisibilityProbe probe) {
        pollFirstVisible(probe, null);
    }

    // One client-owner batch. Scratch holds no renderer, packet, level or probe references.
    private static final class Batch {
        static final long[] keys = new long[MAX_TRACKED_VISIBLE];
        static final int[] sampleY = new int[MAX_TRACKED_VISIBLE];
        static final boolean[] neighbors = new boolean[MAX_TRACKED_VISIBLE];
        static final boolean[] eligible = new boolean[MAX_TRACKED_VISIBLE];
    }

    /**
     * Polls newly installed chunks once per render frame using {@code LevelRenderer.isSectionCompiledAndVisible}
     * and optional 8-neighbor readiness check, measuring first observed neighbor readiness separately from section eligibility.
     */
    public static void pollFirstVisible(SectionVisibilityProbe probe, NeighborReadinessProbe neighborProbe) {
        int size = 0;
        long revision, now;
        synchronized (ChunkVisibilityLatency.class) {
            if (polling || VISIBLE_INSTALL_NS.isEmpty()) return;
            revision = probeRevision;
            now = System.nanoTime();
            var it = VISIBLE_INSTALL_NS.keySet().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                Batch.keys[size] = key;
                Batch.sampleY[size] = VISIBLE_SAMPLE_Y.get(key);
                Batch.neighbors[size] = neighborProbe != null && VISIBLE_NEIGHBORS_NS.get(key) < 0L;
                size++;
            }
            polling = true;
        }
        // Renderer and client world queries must never hold up the integrated sender's timestamps.
        boolean complete = false;
        try {
            for (int i = 0; i < size; i++) {
                int cx = (int) Batch.keys[i], cz = (int) (Batch.keys[i] >> 32);
                Batch.neighbors[i] = Batch.neighbors[i] && neighborProbe.areAll8NeighborsLoaded(cx, cz);
                Batch.eligible[i] = probe.isSectionCompiledAndVisible(cx, Batch.sampleY[i], cz);
            }
            complete = true;
        } finally {
            synchronized (ChunkVisibilityLatency.class) {
                polling = false;
                if (complete && revision == probeRevision) publishBatch(size, now);
            }
        }
    }

    private static void publishBatch(int size, long now) {
        for (int i = 0; i < size; i++) {
            long packed = Batch.keys[i];
            if (Batch.neighbors[i]) {
                VISIBLE_NEIGHBORS_NS.put(packed, now);
                long installed = VISIBLE_INSTALL_NS.get(packed);
                if (now >= installed) record(INSTALL_TO_NEIGHBORS_MS, i2nCount++, (now - installed) * 1e-6f);
            }
            if (!Batch.eligible[i]) continue;
            long tInstall = VISIBLE_INSTALL_NS.remove(packed);
            long tNeighbors = VISIBLE_NEIGHBORS_NS.remove(packed);
            long tPending = VISIBLE_PENDING_NS.remove(packed);
            boolean fwd = VISIBLE_FWD_FLAG.remove(packed) != 0L;
            VISIBLE_SAMPLE_Y.remove(packed);
            totalFirstVisible++;
            if (tInstall >= 0L && now >= tInstall) {
                record(INSTALL_TO_VISIBLE_MS, i2vCount++, (now - tInstall) * 1e-6f);
            }
            if (tNeighbors >= 0L && now >= tNeighbors) {
                record(NEIGHBORS_TO_VISIBLE_MS, n2vCount++, (now - tNeighbors) * 1e-6f);
            }
            if (sameJvmSession && tPending >= 0L && now >= tPending) {
                float trueE2e = (now - tPending) * 1e-6f;
                record(TRUE_E2E_ALL_MS, trueE2eAllCount++, trueE2e);
                if (fwd) {
                    record(TRUE_E2E_FWD_MS, trueE2eFwdCount++, trueE2e);
                    if (tInstall >= tPending && tNeighbors >= tInstall && now >= tNeighbors) {
                        int index = matchedForwardCount++;
                        record(MatchedForward.TO_INSTALL, index, (tInstall - tPending) * 1e-6f);
                        record(MatchedForward.TO_NEIGHBORS, index, (tNeighbors - tInstall) * 1e-6f);
                        record(MatchedForward.TO_ELIGIBLE, index, (now - tNeighbors) * 1e-6f);
                        record(MatchedForward.TOTAL, index, trueE2e);
                    }
                }
            }
        }
    }

    private static void record(float[] ring, int idx, float valMs) {
        ring[idx & (MAX_SAMPLES - 1)] = valMs;
    }

    private static String pctSummary(float[] ring, int count) {
        int n = Math.min(count, MAX_SAMPLES);
        if (n == 0) return "n=0";
        float[] copy = Arrays.copyOf(ring, n);
        Arrays.sort(copy);
        float p50 = copy[(n - 1) / 2];
        float p95 = copy[(int) Math.ceil(n * 0.95) - 1];
        float p99 = copy[(int) Math.ceil(n * 0.99) - 1];
        float max = copy[n - 1];
        return String.format(Locale.ROOT, "n=%d total=%d p50=%.2fms p95=%.2fms p99=%.2fms max=%.2fms", n, count, p50, p95, p99, max);
    }

    public static synchronized String summary() {
        long oldest = VISIBLE_INSTALL_NS.isEmpty() ? 0L : System.nanoTime() - VISIBLE_INSTALL_NS.get(VISIBLE_INSTALL_NS.firstLongKey());
        return String.format(Locale.ROOT,
            "ChunkVisibilityLatency(%s): pending=%d dispatch=%d handler=%d installed=%d eligible=%d canceled=%d unmatched=%d awaitingEligibility=%d oldestMs=%.2f unresolvedRemoved=%d evictions=%d | queue->dispatch_all(%s) | queue->dispatch_fwd(%s) | dispatch->handler(%s) | handler->install(%s) | install->nbr8(%s) | nbr8->eligible(%s) | install->eligible(%s) | queue->install_fwd(%s) | queue->eligible_all(%s) | queue->eligible_fwd(%s)",
            sameJvmSession ? "integrated" : "remote",
            totalPending, totalSent, totalRecv, totalInstalled, totalFirstVisible,
            canceled, unmatched, VISIBLE_INSTALL_NS.size(), oldest / 1e6, unobserved, droppedEvictions,
            pctSummary(QUEUE_TO_SEND_ALL_MS, q2sAllCount),
            pctSummary(QUEUE_TO_SEND_FWD_MS, q2sFwdCount),
            pctSummary(SEND_TO_RECV_MS, s2rCount),
            pctSummary(RECV_TO_INSTALL_MS, r2iCount),
            pctSummary(INSTALL_TO_NEIGHBORS_MS, i2nCount),
            pctSummary(NEIGHBORS_TO_VISIBLE_MS, n2vCount),
            pctSummary(INSTALL_TO_VISIBLE_MS, i2vCount),
            pctSummary(E2E_INSTALL_FWD_MS, e2eInstallFwdCount),
            pctSummary(TRUE_E2E_ALL_MS, trueE2eAllCount),
            pctSummary(TRUE_E2E_FWD_MS, trueE2eFwdCount))
            + " | matched_fwd_queue->install(" + pctSummary(MatchedForward.TO_INSTALL, matchedForwardCount)
            + ") | matched_fwd_install->nbr8(" + pctSummary(MatchedForward.TO_NEIGHBORS, matchedForwardCount)
            + ") | matched_fwd_nbr8->eligible(" + pctSummary(MatchedForward.TO_ELIGIBLE, matchedForwardCount)
            + ") | matched_fwd_queue->eligible(" + pctSummary(MatchedForward.TOTAL, matchedForwardCount) + ")";
    }
}
