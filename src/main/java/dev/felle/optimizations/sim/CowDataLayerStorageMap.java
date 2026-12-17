package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongSet;

/**
 * Duck interface implemented on {@code DataLayerStorageMap} when {@code cow_light_storage} is active.
 */
public interface CowDataLayerStorageMap {
    /** An empty snapshot can only stand in for a fresh vanilla map. */
    boolean fellesopt$canStartEmpty();

    void fellesopt$attachDirtyTracker(LongSet dirtySections);

    void fellesopt$installReadOnlyProxy();

    void fellesopt$setCowSnapshot(CowLightSectionSnapshot snapshot);

    CowLightSectionSnapshot fellesopt$getCowSnapshot();
}
