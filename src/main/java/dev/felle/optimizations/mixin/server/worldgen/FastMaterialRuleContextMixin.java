package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.SingleBiomeRuleContext;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * WG-20B: Single-biome O(1) fast path for {@link MaterialRuleContext#getBiome()}.
 *
 * <p>When a chunk's {@code possibleBiomes} (which includes the 1-quart Voronoi neighborhood) contains exactly one
 * biome, every {@code getBiome()} query inside {@code buildSurface} is guaranteed to return that biome without
 * running 3D Voronoi lookup in {@code BiomeManager.getBiome}.
 */
@Mixin(MaterialRuleContext.class)
public abstract class FastMaterialRuleContextMixin implements SingleBiomeRuleContext {
    @Shadow @Final private Set<Holder<Biome>> possibleBiomes;
    @Unique private Holder<Biome> fellesopt$singleBiome;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$captureSingleBiome(CallbackInfo ci) {
        if (this.possibleBiomes != null && this.possibleBiomes.size() == 1) {
            this.fellesopt$singleBiome = this.possibleBiomes.iterator().next();
        }
    }

    @Inject(method = "getBiome", at = @At("HEAD"), cancellable = true)
    private void fellesopt$fastGetBiome(CallbackInfoReturnable<Holder<Biome>> cir) {
        Holder<Biome> single = this.fellesopt$singleBiome;
        if (single != null && WorldgenOptimizations.isRuntimeEnabled()) {
            cir.setReturnValue(single);
        }
    }

    @Override
    public Holder<Biome> fellesopt$singleBiome() {
        return this.fellesopt$singleBiome;
    }
}
