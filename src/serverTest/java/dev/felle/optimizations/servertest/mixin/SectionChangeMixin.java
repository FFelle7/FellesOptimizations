package dev.felle.optimizations.servertest.mixin;

import dev.felle.optimizations.servertest.DecorationTrace;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunkSection.class)
public abstract class SectionChangeMixin {
    @Inject(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("RETURN"))
    private void lab$write(int x, int y, int z, BlockState state, boolean check, CallbackInfoReturnable<BlockState> cir) {
        DecorationTrace.change((LevelChunkSection)(Object)this, x, y, z, cir.getReturnValue(), state);
    }
}
