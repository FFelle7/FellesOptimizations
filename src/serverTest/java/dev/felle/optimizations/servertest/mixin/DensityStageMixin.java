package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.servertest.StageFingerprint;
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

/** Observe completed stages while the worker still owns the generation task. */
@Mixin(value = NoiseBasedChunkGenerator.class, priority = 1250)
public abstract class DensityStageMixin {
    @WrapMethod(method = "doFill")
    private void fellesopt$afterDensity(NoiseChunk noise, ChunkAccess chunk, Operation<Void> original) {
        original.call(noise, chunk);
        StageFingerprint.record("fill", chunk);
    }

    @WrapMethod(method = "buildSurface")
    private void fellesopt$afterSurface(ChunkAccess chunk, NoiseChunk noise, RandomState state,
            BiomeManager manager, Set<Holder<Biome>> biomes, MaterialRule rule, Operation<Void> original) {
        original.call(chunk, noise, state, manager, biomes, rule);
        StageFingerprint.record("surface", chunk);
    }

    @WrapMethod(method = "generateCarvers")
    private void fellesopt$afterCarvers(ChunkAccess chunk, Blender blender, NoiseChunk noise, RandomState state,
            BiomeManager manager, WorldGenRegion region, MaterialRule rule, Operation<Void> original) {
        original.call(chunk, blender, noise, state, manager, region, rule);
        StageFingerprint.record("carvers", chunk);
    }
}
