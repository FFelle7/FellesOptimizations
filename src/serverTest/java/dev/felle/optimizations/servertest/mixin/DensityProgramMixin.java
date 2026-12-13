package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.felle.optimizations.servertest.DensityProgram;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin({BinaryFunction.class, UnaryFunction.class, ClampFunction.class})
abstract class DensityProgramMixin {
    @ModifyReturnValue(method = "compileSampler", at = @At("RETURN"))
    private DensitySampler fellesopt$compile(DensitySampler sampler) {
        return DensityProgram.ENABLED ? DensityProgram.compile(sampler) : sampler;
    }
}
