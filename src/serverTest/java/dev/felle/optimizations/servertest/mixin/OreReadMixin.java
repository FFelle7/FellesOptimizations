package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.servertest.DecorationTrace;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(OreFeature.class)
public abstract class OreReadMixin {
    @WrapOperation(method = "doPlace", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;getBlockState(III)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState lab$read(LevelChunkSection section, int x, int y, int z, Operation<BlockState> original) {
        BlockState observed = original.call(section, x, y, z);
        DecorationTrace.change(section, x, y, z, observed, null);
        return observed;
    }
}
