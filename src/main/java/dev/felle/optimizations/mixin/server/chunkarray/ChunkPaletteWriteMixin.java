package dev.felle.optimizations.mixin.server.chunkarray;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.BulkPaletteWrite;
import net.minecraft.network.FriendlyByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.world.level.chunk.PalettedContainer$Data")
abstract class ChunkPaletteWriteMixin {
    @WrapOperation(method = "write", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/FriendlyByteBuf;writeFixedSizeLongArray([J)Lnet/minecraft/network/FriendlyByteBuf;"))
    private FriendlyByteBuf fellesopt$writePaletteStorage(FriendlyByteBuf buffer, long[] values,
                                                        Operation<FriendlyByteBuf> original) {
        return BulkPaletteWrite.tryWrite(buffer, values) ? buffer : original.call(buffer, values);
    }
}
