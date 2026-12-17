package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongSet;

/**
 * Lock-free per-column lighting revision tracker attached to {@code LayerLightSectionStorage}.
 *
 * <p>Even revisions represent a quiescent state where {@code visibleSectionData} and {@code queuedSections} are
 * consistent for the stripe; odd revisions indicate an in-progress update on the light worker or server thread.
 */
public interface RevisionedLightStorage {
    long fellesopt$columnRevision(long chunkPosLong);

    /** Bumps revision stripes for sections/columns modified outside {@code changedSections} (e.g. removal-only COW swaps). */
    default void fellesopt$bumpDirtyStripes(LongSet sections, LongSet zeroColumns) {}
}
