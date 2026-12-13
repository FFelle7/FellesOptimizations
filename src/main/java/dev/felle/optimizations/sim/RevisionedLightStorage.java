package dev.felle.optimizations.sim;

/**
 * Lock-free per-column lighting revision tracker attached to {@code LayerLightSectionStorage}.
 *
 * <p>Even revisions represent a quiescent state where {@code visibleSectionData} and {@code queuedSections} are
 * consistent for the stripe; odd revisions indicate an in-progress update on the light worker or server thread.
 */
public interface RevisionedLightStorage {
    long fellesopt$columnRevision(long chunkPosLong);
}
