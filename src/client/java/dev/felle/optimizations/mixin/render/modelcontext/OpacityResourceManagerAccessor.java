package dev.felle.optimizations.mixin.render.modelcontext;

import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ReloadableResourceManager.class)
public interface OpacityResourceManagerAccessor {
    @Accessor("resources")
    CloseableResourceManager fellesopt$resourceGeneration();
}
