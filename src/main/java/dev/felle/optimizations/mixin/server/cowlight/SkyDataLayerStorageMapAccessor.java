package dev.felle.optimizations.mixin.server.cowlight;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.lighting.SkyLightSectionStorage$SkyDataLayerStorageMap")
public interface SkyDataLayerStorageMapAccessor {
    @Accessor("currentLowestY")
    int fellesopt$getCurrentLowestY();

    @Accessor("topSections")
    Long2IntOpenHashMap fellesopt$getTopSections();
}
