package dev.felle.optimizations.mixin.server.sharedsections;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.SharedChunkSections;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Opt-in live shared chunk section wire-byte reuse inside {@link ClientboundLevelChunkPacketData#extractChunkData}.
 *
 * <p>Gated by {@code -Dfellesopt.sharedChunkSections=true} in {@code MixinGate}. Keeps packet buffers, heightmaps,
 * block entities, and light updates recipient-local, and falls back to vanilla on any ineligible section.
 */
@Mixin(ClientboundLevelChunkPacketData.class)
abstract class SharedSectionWriteMixin {
    @WrapOperation(method = "extractChunkData", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;write(Lnet/minecraft/network/FriendlyByteBuf;)V"))
    private static void fellesopt$writeSharedSection(LevelChunkSection section, FriendlyByteBuf buffer,
                                                     Operation<Void> original) {
        if (!SharedChunkSections.canSharePacket() || !(section instanceof LevelChunkSectionCountsAccessor counts)
            || !SharedChunkSections.tryWrite(section, counts.fellesopt$nonEmptyBlockCount(),
            counts.fellesopt$fluidCount(), buffer, original::call)) {
            original.call(section, buffer);
        }
    }
}
