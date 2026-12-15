package dev.felle.optimizations.mixin.server.worldgentrace;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.diag.WorldgenTrace;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class WorldgenGeneratorTraceMixin {
    @WrapMethod(method = "doFill")
    private void fellesopt$traceDoFill(NoiseChunk noiseChunk, ChunkAccess chunk, Operation<Void> original) {
        long t0 = System.nanoTime();
        try {
            original.call(noiseChunk, chunk);
        } finally {
            WorldgenTrace.recordDoFill(System.nanoTime() - t0);
        }
    }

    @WrapMethod(method = "buildSurface")
    private void fellesopt$traceBuildSurface(ChunkAccess chunk, NoiseChunk noiseChunk, RandomState randomState,
                                             BiomeManager biomes, Set<Holder<Biome>> biomeSet, MaterialRule rule,
                                             Operation<Void> original) {
        long t0 = System.nanoTime();
        try {
            original.call(chunk, noiseChunk, randomState, biomes, biomeSet, rule);
        } finally {
            WorldgenTrace.recordBuildSurface(System.nanoTime() - t0);
        }
    }

    @WrapMethod(method = "generateCarvers")
    private void fellesopt$traceGenerateCarvers(ChunkAccess chunk, Blender blender, NoiseChunk noiseChunk,
                                                RandomState randomState, BiomeManager biomes, WorldGenRegion region,
                                                MaterialRule rule, Operation<Void> original) {
        long t0 = System.nanoTime();
        try {
            original.call(chunk, blender, noiseChunk, randomState, biomes, region, rule);
        } finally {
            WorldgenTrace.recordGenerateCarvers(System.nanoTime() - t0);
        }
    }
}
