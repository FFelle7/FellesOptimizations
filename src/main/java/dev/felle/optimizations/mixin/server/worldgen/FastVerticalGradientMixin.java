package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.FastPositionalRandom;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * WG-15: Eliminates {@code XoroshiroRandomSource} allocations in {@code VerticalGradientCondition$1.compute()}
 * (508 MiB / 87% of all XoroshiroRandomSource allocations in Actual Lunar JFR).
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.material.condition.VerticalGradientCondition$1")
public abstract class FastVerticalGradientMixin extends MaterialRuleContext.LazyYCondition {
    @Shadow @Final int val$trueAtAndBelow;
    @Shadow @Final int val$falseAtAndAbove;
    @Shadow @Final PositionalRandomFactory val$randomFactory;

    protected FastVerticalGradientMixin(MaterialRuleContext context) {
        super(context);
    }

    @WrapMethod(method = "compute")
    private boolean fellesopt$fastCompute(Operation<Boolean> original) {
        if (!WorldgenOptimizations.isRuntimeEnabled() || !(this.val$randomFactory instanceof FastPositionalRandom fast)) {
            return original.call();
        }
        int y = this.context.blockY();
        if (y <= this.val$trueAtAndBelow) {
            return true;
        }
        if (y >= this.val$falseAtAndAbove) {
            return false;
        }
        double probability = Mth.map(y, this.val$trueAtAndBelow, this.val$falseAtAndAbove, 1.0, 0.0);
        return (double) fast.fellesopt$nextFloatAt(this.context.blockX(), y, this.context.blockZ()) < probability;
    }
}
