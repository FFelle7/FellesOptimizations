package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.sim.worldgen.AquiferRankScope;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Capture the actual dimension on the worker, after owner creation and before buildSurface. */
@Mixin(value = NoiseBasedChunkGenerator.class, remap = false)
abstract class AquiferRankFillMixin {
    @WrapOperation(method = "lambda$buildTerrain$0", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseBasedChunkGenerator;doFill(Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/chunk/ChunkAccess;)V"))
    private void fellesopt$rankFill(NoiseBasedChunkGenerator generator, NoiseChunk noise,
            ChunkAccess chunk, Operation<Void> original, @Local(argsOnly = true) WorldGenRegion region,
            @Local(argsOnly = true) Blender blender) {
        AquiferRankScope.fill(generator, noise, chunk, original, region, blender);
    }
}
