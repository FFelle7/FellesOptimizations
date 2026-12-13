package dev.felle.optimizations.mixin.server.chunkread;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.BulkPaletteRead;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Opt-in bulk big-endian long-array decode on client/server chunk palette deserialization (CH1). */
@Mixin(PalettedContainer.class)
public abstract class ChunkPaletteReadMixin {
    @WrapOperation(
        method = "read",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/network/FriendlyByteBuf;readFixedSizeLongArray([J)[J")
    )
    private long[] fellesopt$bulkReadLongs(FriendlyByteBuf buffer, long[] destination,
                                           Operation<long[]> original) {
        if (BulkPaletteRead.tryRead(buffer, destination)) {
            return destination;
        }
        return original.call(buffer, destination);
    }
}
