package dev.felle.optimizations.mixin.render.chunkvis;

import dev.felle.optimizations.diag.ChunkVisibilityLatency;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Records client main-thread chunk packet arrival timestamps for {@link ChunkVisibilityLatency}.
 *
 * <p>Guards on {@link Minecraft#isSameThread()} so Netty I/O thread handoffs are never double-counted, and
 * injects at {@code HEAD} so {@code ClientChunkEvents.CHUNK_LOAD} fires afterward to measure {@code recv -> install}.
 */
@Mixin(ClientPacketListener.class)
public abstract class ChunkVisibilityClientMixin {
    @Inject(method = "handleLevelChunkWithLight", at = @At("HEAD"))
    private void fellesopt$onChunkReceived(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) return;
        ChunkVisibilityLatency.onClientReceived(ChunkPos.pack(packet.x(), packet.z()));
    }
}
