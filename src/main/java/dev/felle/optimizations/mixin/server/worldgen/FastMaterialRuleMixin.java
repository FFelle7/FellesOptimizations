package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.sim.worldgen.MaterialRuleOptimizer;
import dev.felle.optimizations.sim.worldgen.SingleBiomeRuleContext;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MaterialSystem.class)
public abstract class FastMaterialRuleMixin {
    @WrapOperation(
        method = "buildSurface",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/material/rule/MaterialRule;compile(Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;"
        )
    )
    private RuleEvaluator fellesopt$compileOptimized(
        MaterialRule rule, MaterialRuleContext ctx, Operation<RuleEvaluator> original
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return original.call(rule, ctx);
        }
        return MaterialRuleOptimizer.compile(rule, ctx);
    }

    @WrapOperation(
        method = "buildSurface",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/BiomeManager;getBiome(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;"
        )
    )
    private Holder<Biome> fellesopt$fastColumnBiome(
        BiomeManager manager, BlockPos pos, Operation<Holder<Biome>> original,
        @Local MaterialRuleContext ctx
    ) {
        if (WorldgenOptimizations.isRuntimeEnabled() && (Object) ctx instanceof SingleBiomeRuleContext sb) {
            Holder<Biome> single = sb.fellesopt$singleBiome();
            if (single != null) {
                return single;
            }
        }
        return original.call(manager, pos);
    }
}
