package dev.felle.optimizations.mixin.server.cowlight;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.lighting.SkyLightSectionStorage$SkyDataLayerStorageMap")
public interface SkyDataLayerStorageMapAccessor {
    @Accessor("currentLowestY")
    int fellesopt$getCurrentLowestY();

    @Accessor("currentLowestY")
    void fellesopt$setCurrentLowestY(int value);

    @Accessor("topSections")
    Long2IntOpenHashMap fellesopt$getTopSections();

    @Mutable
    @Accessor("topSections")
    void fellesopt$setTopSections(Long2IntOpenHashMap value);
}
