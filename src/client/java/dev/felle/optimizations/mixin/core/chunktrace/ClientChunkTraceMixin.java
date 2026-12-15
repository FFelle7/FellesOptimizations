package dev.felle.optimizations.mixin.core.chunktrace;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.felle.optimizations.diag.ClientChunkTrace;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ClientPacketListener.class)
public abstract class ClientChunkTraceMixin {
    @WrapOperation(method = "handleLevelChunkWithLight", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/ClientChunkCache;replaceWithPacketData(IILnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;)Lnet/minecraft/world/level/chunk/LevelChunk;"))
    private LevelChunk fellesopt$install(ClientChunkCache cache, int x, int z, ClientboundLevelChunkPacketData packet,
                                        Operation<LevelChunk> original,
                                        @Share("chunkTrace") LocalRef<ClientChunkTrace.Sample> sample) {
        if (!ClientChunkTrace.recording()) return original.call(cache, x, z, packet);
        var install = ClientChunkTrace.beginInstall();
        try {
            LevelChunk chunk = original.call(cache, x, z, packet);
            if (chunk != null) sample.set(ClientChunkTrace.installed(x, z, install));
            return chunk;
        } finally {
            ClientChunkTrace.endInstall(install);
        }
    }

    @WrapOperation(method = "handleLevelChunkWithLight", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"))
    private void fellesopt$light(ClientLevel level, Runnable update, Operation<Void> original,
                                 @Share("chunkTrace") LocalRef<ClientChunkTrace.Sample> sampleRef) {
        ClientChunkTrace.Sample sample = sampleRef.get();
        if (sample == null) {
            original.call(level, update);
            return;
        }
        original.call(level, (Runnable) () -> {
            long began = System.nanoTime();
            update.run();
            ClientChunkTrace.applied(sample, began);
        });
    }
}
