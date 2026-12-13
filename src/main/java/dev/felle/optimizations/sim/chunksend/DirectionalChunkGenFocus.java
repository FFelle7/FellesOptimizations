package dev.felle.optimizations.sim.chunksend;

import java.util.List;

/**
 * Immutable inputs for one level tick. Only that level's generation and light queues receive the snapshot.
 * The worker never walks a global player map or retains a player or level across world replacement.
 */
public final class DirectionalChunkGenFocus {
    private static final long STALE_NS = 2_000_000_000L;
    /** With more viewers than this in one dimension, "ahead of the camera" favours nobody: keep the vanilla order. */
    public static final int MAX_VIEWERS = 8;
    /** Chunks within three of the viewer always come first, nearest first, as in vanilla. */
    private static final int NEAR_DIST_SQ = 9;

    public record Viewer(int cx, int cz, float fx, float fz) {}

    private final Viewer[] viewers;
    private final long updatedNs;

    private DirectionalChunkGenFocus(List<Viewer> viewers, long updatedNs) {
        this.viewers = viewers.toArray(Viewer[]::new);
        this.updatedNs = updatedNs;
    }

    public static DirectionalChunkGenFocus capture(List<Viewer> viewers, long nowNs) {
        if (viewers.isEmpty() || viewers.size() > MAX_VIEWERS) return null;
        return new DirectionalChunkGenFocus(viewers, nowNs);
    }

    public boolean fresh(long nowNs) {
        return nowNs - updatedNs <= STALE_NS;
    }

    /**
     * Lower is sooner. Near chunks score their squared distance; every farther chunk scores above all of them, by its
     * distance weighted towards the view direction and by {@code farFactor}.
     */
    public static float score(int dx, int dz, float fx, float fz, float bias, float farFactor) {
        // A teleport or a second viewer at world-border distances can overflow an int squared distance.
        float distSq = (long) dx * dx + (long) dz * dz;
        if (distSq <= NEAR_DIST_SQ) return distSq;
        float cosAngle = (dx * fx + dz * fz) / (float) Math.sqrt(distSq);
        return NEAR_DIST_SQ + 1 + distSq * (1.0f - bias * cosAngle) * farFactor;
    }

    /** The score for whichever viewer wants the chunk soonest. */
    public float score(int cx, int cz, float bias) {
        float best = Float.POSITIVE_INFINITY;
        for (Viewer viewer : viewers) {
            best = Math.min(best, score(cx - viewer.cx(), cz - viewer.cz(), viewer.fx(), viewer.fz(), bias, 1.0f));
        }
        return best;
    }

}
