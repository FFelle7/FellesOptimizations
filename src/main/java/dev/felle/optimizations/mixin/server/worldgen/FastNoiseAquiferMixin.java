package dev.felle.optimizations.mixin.server.worldgen;

import net.minecraft.world.level.levelgen.Aquifer;
import org.apache.commons.lang3.mutable.MutableDouble;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Eliminates per-block {@link MutableDouble} heap allocations inside {@link Aquifer.NoiseBasedAquifer#computeSubstance}
 * (WG-4). Each {@code NoiseBasedAquifer} instance is privately owned by a single chunk's {@code NoiseChunk}, so
 * reusing one scratch {@link MutableDouble} reset to {@code Double.NaN} per call is 100% thread-safe and bit-exact.
 */
@Mixin(Aquifer.NoiseBasedAquifer.class)
public abstract class FastNoiseAquiferMixin {
    @Unique
    private final MutableDouble fellesopt$barrierScratch = new MutableDouble(Double.NaN);

    @Redirect(
        method = "computeSubstance",
        at = @At(value = "NEW", target = "(D)Lorg/apache/commons/lang3/mutable/MutableDouble;")
    )
    private MutableDouble fellesopt$reuseBarrierScratch(double initialValue) {
        MutableDouble scratch = this.fellesopt$barrierScratch;
        scratch.setValue(initialValue);
        return scratch;
    }
}
