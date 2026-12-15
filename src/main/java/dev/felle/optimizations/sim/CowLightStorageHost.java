package dev.felle.optimizations.sim;

import java.util.Map;

/**
 * Duck interface implemented on {@code LayerLightSectionStorage} when {@code cow_light_storage} is active.
 */
public interface CowLightStorageHost {
    // Checked once for each storage at construction. The two light owners load independently.
    // A block-only dimension need not have loaded SkyLightSectionStorage yet.
    static boolean supports(boolean sky, String storage, String dataMap, Map<String, String> decisions) {
        String game = "net.minecraft.world.level.lighting.";
        String mixin = "dev.felle.optimizations.mixin.server.cowlight.";
        String owner = sky ? "Sky" : "Block";
        String expected = game + owner + "LightSectionStorage";
        return expected.equals(storage)
            && (expected + "$" + owner + "DataLayerStorageMap").equals(dataMap)
            && "applied".equals(decisions.get(mixin + "LayerLightSectionStorageCowMixin@" + game + "LayerLightSectionStorage"))
            && "applied".equals(decisions.get(mixin + "DataLayerStorageMapCowMixin@" + game + "DataLayerStorageMap"))
            && "applied".equals(decisions.get(mixin + "LightEngineQueueCowMixin@" + game + "LightEngine"))
            && (!sky || ("applied".equals(decisions.get(mixin + "SkyLightSectionStorageCowMixin@" + expected))
                     && "applied".equals(decisions.get(mixin + "SkyDataLayerStorageMapAccessor@" + dataMap))));
    }

    /** Null when a required transformation was missing or another implementation owns this storage. */
    CowLightSectionSnapshot fellesopt$getVisibleSnapshot();

    void fellesopt$markDirtyTopColumn(long columnZeroNode);
}
