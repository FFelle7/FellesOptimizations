package dev.felle.optimizations.mixin.server.worldgen;

import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MaterialRuleContext.class)
public interface MaterialRuleContextAccessor {
    @Accessor("expectedVolume")
    DensityVolume fellesopt$expectedVolume();

    @Accessor("densitySamplers")
    DensitySamplerSet fellesopt$densitySamplers();
}
