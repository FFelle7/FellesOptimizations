package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.FastClimateParameterList;
import dev.felle.optimizations.sim.worldgen.FastClimateTree;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferArena;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * WG-14 / WG-14B: Allocation-free, pooled-buffer {@link MultiNoiseBiomeSource#createResolverForChunk}.
 *
 * <p>Uses pooled {@link ScopedDensityBuffer}s from {@link DensityBuffer#create(int)} (reused via
 * {@link FastDensityBufferArenaMixin}) instead of 6 unpooled {@code float[]} allocations per chunk (954.3 MiB in
 * 2500x2500 Royale JFR), pre-resolves the chunk's biome grid into a single compact {@code Holder<Biome>[]}, and
 * passes primitive quantized coordinates directly to {@link FastClimateTree} with zero {@code Climate.TargetPoint}
 * allocations.
 */
@Mixin(MultiNoiseBiomeSource.class)
public abstract class FastMultiNoiseBiomeSourceMixin {
    @Shadow
    protected abstract Climate.ParameterList<Holder<Biome>> parameters();

    @WrapMethod(method = "createResolverForChunk")
    @SuppressWarnings("unchecked")
    private BiomeResolver fellesopt$fastCreateResolverForChunk(
        Climate.Sampler sampler, int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
        Operation<BiomeResolver> original
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return original.call(sampler, minX, minY, minZ, sizeX, sizeY, sizeZ);
        }
        Climate.ParameterList<Holder<Biome>> params = this.parameters();
        if (!(params instanceof FastClimateParameterList<?> fastList)) {
            return original.call(sampler, minX, minY, minZ, sizeX, sizeY, sizeZ);
        }
        FastClimateTree<Holder<Biome>> tree = ((FastClimateParameterList<Holder<Biome>>) fastList).fellesopt$getFastTree();
        if (tree == null) {
            return original.call(sampler, minX, minY, minZ, sizeX, sizeY, sizeZ);
        }

        DensityVolume volume = new DensityVolume(
            sizeX, sizeY, sizeZ,
            QuartPos.toBlock(minX), QuartPos.toBlock(minY), QuartPos.toBlock(minZ),
            4, 4, 4
        );
        int len = volume.size();
        Holder<Biome>[] resolved = new Holder[len];
        try (
            ScopedDensityBuffer bTemp = DensityBufferArena.GLOBAL.acquire(len);
            ScopedDensityBuffer bHumid = DensityBufferArena.GLOBAL.acquire(len);
            ScopedDensityBuffer bCont = DensityBufferArena.GLOBAL.acquire(len);
            ScopedDensityBuffer bEros = DensityBufferArena.GLOBAL.acquire(len);
            ScopedDensityBuffer bDepth = DensityBufferArena.GLOBAL.acquire(len);
            ScopedDensityBuffer bWeird = DensityBufferArena.GLOBAL.acquire(len)
        ) {
            sampler.temperature().sampleVolume(bTemp, volume);
            sampler.humidity().sampleVolume(bHumid, volume);
            sampler.continentalness().sampleVolume(bCont, volume);
            sampler.erosion().sampleVolume(bEros, volume);
            sampler.depth().sampleVolume(bDepth, volume);
            sampler.weirdness().sampleVolume(bWeird, volume);

            float[] tArr = ((DensityBufferAccessor) (Object) bTemp).fellesopt$values();
            float[] hArr = ((DensityBufferAccessor) (Object) bHumid).fellesopt$values();
            float[] cArr = ((DensityBufferAccessor) (Object) bCont).fellesopt$values();
            float[] eArr = ((DensityBufferAccessor) (Object) bEros).fellesopt$values();
            float[] dArr = ((DensityBufferAccessor) (Object) bDepth).fellesopt$values();
            float[] wArr = ((DensityBufferAccessor) (Object) bWeird).fellesopt$values();

            // Iterate in exact vanilla ChunkAccess/LevelChunkSection.fillBiomesFromNoise order:
            // per 4-quart section in Y, then (dx, ly, dz) so Climate.RTree lastLeaf tie-breaking
            // on exact overlapping biome parameter boundaries matches vanilla bit-for-bit.
            for (int sy = 0; sy < sizeY; sy += 4) {
                int yEnd = Math.min(sy + 4, sizeY);
                for (int dx = 0; dx < sizeX; dx++) {
                    for (int dy = sy; dy < yEnd; dy++) {
                        for (int dz = 0; dz < sizeZ; dz++) {
                            int i = volume.indexUnchecked(dx, dy, dz);
                            resolved[i] = tree.search(
                                Climate.quantizeCoord(tArr[i]),
                                Climate.quantizeCoord(hArr[i]),
                                Climate.quantizeCoord(cArr[i]),
                                Climate.quantizeCoord(eArr[i]),
                                Climate.quantizeCoord(dArr[i]),
                                Climate.quantizeCoord(wArr[i])
                            );
                        }
                    }
                }
            }
        }

        return (qx, qy, qz) -> resolved[volume.indexUnchecked(qx - minX, qy - minY, qz - minZ)];
    }
}
