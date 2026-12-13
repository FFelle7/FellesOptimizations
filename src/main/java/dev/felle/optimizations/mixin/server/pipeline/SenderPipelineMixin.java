package dev.felle.optimizations.mixin.server.pipeline;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.diag.ChunkVisibilityLatency;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the same dispatch boundary with vanilla or directional ordering. */
@Mixin(PlayerChunkSender.class)
abstract class SenderPipelineMixin {
    @Shadow @Final private boolean memoryConnection;
    @Unique private final ChunkVisibilityLatency.Sender fellesopt$trace = new ChunkVisibilityLatency.Sender();

    @Inject(method = "markChunkPendingToSend", at = @At("TAIL"))
    private void fellesopt$pending(LevelChunk chunk, CallbackInfo ci) {
        fellesopt$trace.pending(chunk.getLevel().dimension(), chunk.getPos().pack());
    }

    @Inject(method = "dropChunk", at = @At("TAIL"))
    private void fellesopt$drop(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        fellesopt$trace.drop(pos.pack());
    }

    @WrapOperation(method = "sendNextChunks", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/network/PlayerChunkSender;sendChunk(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;)V"))
    private void fellesopt$dispatch(ServerGamePacketListenerImpl listener, ServerLevel level, LevelChunk chunk, Operation<Void> original) {
        ServerPlayer player = listener.player;
        ChunkPos pos = chunk.getPos();
        ChunkPos eye = player.chunkPosition();
        float yaw = player.getYRot() * (float) (Math.PI / 180.0);
        boolean forward = (pos.z() - eye.z()) * Mth.cos(yaw) > (pos.x() - eye.x()) * Mth.sin(yaw);
        fellesopt$trace.dispatch(level.dimension(), pos.pack(), forward, memoryConnection);
        original.call(listener, level, chunk);
    }
}
