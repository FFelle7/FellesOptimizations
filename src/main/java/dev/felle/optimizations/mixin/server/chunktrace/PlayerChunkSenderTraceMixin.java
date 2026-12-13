package dev.felle.optimizations.mixin.server.chunktrace;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.diag.ServerChunkTrace;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.BitSet;
import java.util.List;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderTraceMixin {
    @Shadow @Final private LongSet pendingChunks;
    @Shadow @Final private boolean memoryConnection;
    @Shadow private float batchQuota;

    // Observe the returned list, even when a selector legitimately replaces collectChunksToSend.
    // Both selectors remove each selected key before returning. Nothing has been sent yet.
    @Inject(method = "sendNextChunks", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
    private void fellesopt$selection(ServerPlayer player, CallbackInfo ci, @Local List<LevelChunk> selected) {
        ServerChunkTrace trace = ServerChunkTrace.active(player.level().getServer());
        if (trace != null) trace.selection(memoryConnection, pendingChunks.size() + selected.size(),
            Mth.floor(batchQuota), selected.size());
    }

    @WrapOperation(method = "sendChunk", at = @At(value = "NEW",
        target = "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)Lnet/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket;"))
    private static ClientboundLevelChunkWithLightPacket fellesopt$construction(
        LevelChunk chunk, LevelLightEngine light, BitSet sky, BitSet block,
        Operation<ClientboundLevelChunkWithLightPacket> original, @Local(argsOnly = true) ServerLevel level) {
        ServerChunkTrace trace = ServerChunkTrace.active(level.getServer());
        if (trace == null) return original.call(chunk, light, sky, block);
        long began = System.nanoTime();
        var packet = original.call(chunk, light, sky, block);
        trace.constructed(System.nanoTime() - began);
        return packet;
    }
}
