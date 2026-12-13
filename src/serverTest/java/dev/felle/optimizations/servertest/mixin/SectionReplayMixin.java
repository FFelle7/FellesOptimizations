package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.servertest.SectionReplay;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ClientboundLevelChunkPacketData.class)
abstract class SectionReplayMixin {
    @WrapOperation(method = "extractChunkData", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;write(Lnet/minecraft/network/FriendlyByteBuf;)V"))
    private static void fellesopt$copySealedSection(LevelChunkSection section, FriendlyByteBuf buffer, Operation<Void> original) {
        if (!SectionReplay.tryCopy(section, buffer)) original.call(section, buffer);
    }
}
