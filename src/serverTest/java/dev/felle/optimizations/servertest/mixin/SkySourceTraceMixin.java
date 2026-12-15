package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.servertest.StageFingerprint;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ProtoChunk.class)
abstract class SkySourceTraceMixin {
    @WrapMethod(method="setPersistedStatus")
    private void lab$status(ChunkStatus target, Operation<Void> original) {
        original.call(target);
        if (target==ChunkStatus.INITIALIZE_LIGHT || target==ChunkStatus.FEATURES)
            StageFingerprint.sky("status"+target.getIndex(),(ProtoChunk)(Object)this);
    }

    @WrapMethod(method="setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;")
    private BlockState lab$canopy(BlockPos pos,BlockState value,int flags,Operation<BlockState> original) {
        boolean watch = pos.getZ()==720 && pos.getX()>=718 && pos.getX()<=719 && pos.getY()>=125 && pos.getY()<=126;
        if (!watch) return original.call(pos,value,flags);
        var chunk=(ProtoChunk)(Object)this;
        String suffix="_"+pos.getX()+"_"+pos.getY();
        StageFingerprint.sky("pre"+suffix,chunk);
        BlockState result=original.call(pos,value,flags);
        StageFingerprint.sky("post"+suffix,chunk);
        return result;
    }
}
