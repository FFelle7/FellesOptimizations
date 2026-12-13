package dev.felle.optimizations.sim;

/**
 * Duck interface implemented on {@code LayerLightSectionStorage} when {@code cow_light_storage} is active.
 */
public interface CowLightStorageHost {
    CowLightSectionSnapshot fellesopt$getVisibleSnapshot();

    void fellesopt$markDirtyTopColumn(long columnZeroNode);
}
