package dev.felle.optimizations.mixin.core.chunktrace;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.diag.ClientChunkTrace;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelChunk.class)
abstract class ChunkSectionReadTraceMixin {
    @WrapOperation(method = "replaceWithPacketData", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;read(Lnet/minecraft/network/FriendlyByteBuf;)V"))
    private void fellesopt$sectionRead(LevelChunkSection section, FriendlyByteBuf buffer, Operation<Void> original) {
        ClientChunkTrace.Install install = ClientChunkTrace.currentInstall();
        if (install == null) {
            original.call(section, buffer);
            return;
        }
        long begin = System.nanoTime();
        original.call(section, buffer);
        install.sectionRead(System.nanoTime() - begin);
    }
}
