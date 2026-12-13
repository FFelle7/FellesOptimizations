package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongSet;

/**
 * Duck interface implemented on {@code DataLayerStorageMap} when {@code cow_light_storage} is active.
 */
public interface CowDataLayerStorageMap {
    void fellesopt$attachDirtyTracker(LongSet dirtySections);

    void fellesopt$setCowSnapshot(CowLightSectionSnapshot snapshot);

    CowLightSectionSnapshot fellesopt$getCowSnapshot();
}
