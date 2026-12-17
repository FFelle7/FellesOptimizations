package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.backend.opengl.DirectStateAccess;
import com.mojang.renderpearl.backend.opengl.GlTransientMemory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes inherited {@code GlTransientMemory.dsa} to {@link FallbackTransientMemoryMixin}. */
@Mixin(value = GlTransientMemory.class, remap = false)
public interface GlTransientMemoryAccessor {
    @Accessor("dsa")
    DirectStateAccess fellesopt$dsa();
}
