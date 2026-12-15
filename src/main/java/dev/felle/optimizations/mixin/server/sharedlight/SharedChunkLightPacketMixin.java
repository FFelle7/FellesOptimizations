package dev.felle.optimizations.mixin.server.sharedlight;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.SharedChunkLight;
import java.util.BitSet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Intercepts {@link ClientboundLightUpdatePacketData} construction inside {@link ClientboundLevelChunkWithLightPacket}
 * to serve revision-validated immutable lighting snapshots across recipients (S1-Light).
 */
@Mixin(ClientboundLevelChunkWithLightPacket.class)
public abstract class SharedChunkLightPacketMixin {
    @WrapOperation(
        method = "<init>(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)V",
        at = @At(
            value = "NEW",
            target = "(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/lighting/LevelLightEngine;Ljava/util/BitSet;Ljava/util/BitSet;)Lnet/minecraft/network/protocol/game/ClientboundLightUpdatePacketData;"
        )
    )
    private static ClientboundLightUpdatePacketData fellesopt$sharedLightData(
        ChunkPos pos, LevelLightEngine engine, BitSet skyMask, BitSet blockMask,
        Operation<ClientboundLightUpdatePacketData> original
    ) {
        return SharedChunkLight.getOrBuild(pos, engine, skyMask, blockMask,
            () -> original.call(pos, engine, skyMask, blockMask));
    }
}
