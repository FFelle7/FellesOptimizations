package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.FastUniformSection;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Lossless fast-path for {@link NoiseBasedChunkGenerator#doFill} (WG-3 + WG-18).
 *
 * <p>WG-18 adds top-down section-major iteration with O(1) uniform-solid section fill (keeping all-stone/netherrack
 * underground sections as 0-byte {@code SingleValuePalette} + {@code ZeroBitStorage} instead of 4,096
 * {@code setBlockState} calls and 2 KiB bit arrays) and contiguous {@code (ly, lz, lx)} writes for mixed sections.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class FastDoFillMixin {
    @Shadow @Final private Holder<NoiseGeneratorSettings> settings;

    @WrapMethod(method = "doFill")
    private void fellesopt$fastDoFill(NoiseChunk noiseChunk, ChunkAccess chunk, Operation<Void> original) {
        if (SharedConstants.DEBUG_AQUIFERS || !WorldgenOptimizations.isRuntimeEnabled()) {
            original.call(noiseChunk, chunk);
            return;
        }
        NoiseGeneratorSettings cfg = this.settings.value();
        BlockState defaultBlock = cfg.defaultBlock();
        BlockState air = Blocks.AIR.defaultBlockState();
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Aquifer aquifer = noiseChunk.aquifer();
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        // Fluid ticks marked while filling a section, one bit per block indexed (z, x, top-down y): vanilla fills column
        // by column, and fluids are ticked in mark order afterwards, so the marks are replayed in that order.
        long[] fluidMarks = new long[64];
        boolean anyFluidMarks;
        DensityVolume volume = noiseChunk.volume();
        DensitySampler.Bound finalDensity = noiseChunk.cachingSamplers().get(cfg.noiseRouter().finalDensity());

        boolean isNoiseAquifer = aquifer instanceof NoiseBasedAquiferAccessor;
        int skipAboveY = isNoiseAquifer ? ((NoiseBasedAquiferAccessor) aquifer).fellesopt$skipSamplingAboveY() : Integer.MAX_VALUE;
        Aquifer.FluidPicker globalPicker = isNoiseAquifer ? ((NoiseBasedAquiferAccessor) aquifer).fellesopt$globalFluidPicker() : null;

        LevelChunkSection[] sections = chunk.getSections();
        int minSectionY = chunk.getMinSectionY();
        int sizeZ = volume.sizeZ();
        int sizeX = volume.sizeX();
        int sizeY = volume.sizeY();
        long solidBypass = 0L;
        long skyAirBypass = 0L;

        boolean sectionAligned = sizeX == 16 && sizeZ == 16 && (sizeY & 15) == 0
            && (volume.minBlockY() & 15) == 0
            && volume.stepBlockX() == 1 && volume.stepBlockY() == 1 && volume.stepBlockZ() == 1;
        boolean defaultSolidPlain = !defaultBlock.isAir()
            && !defaultBlock.isRandomlyTicking()
            && defaultBlock.getFluidState().isEmpty();

        try (ScopedDensityBuffer densityBuffer = finalDensity.sampleVolume(volume)) {
            float[] densities = ((DensityBufferAccessor) densityBuffer).fellesopt$values();

            if (sectionAligned) {
                int[] oceanH = new int[256];
                int[] worldH = new int[256];
                for (int lz = 0; lz < 16; lz++) {
                    int row = lz << 4;
                    for (int lx = 0; lx < 16; lx++) {
                        oceanH[row | lx] = oceanFloor.getFirstAvailable(lx, lz);
                        worldH[row | lx] = worldSurface.getFirstAvailable(lx, lz);
                    }
                }
                int minBlockX = volume.minBlockX();
                int minBlockY = volume.minBlockY();
                int minBlockZ = volume.minBlockZ();
                int numSec = sizeY >> 4;

                for (int secOff = numSec - 1; secOff >= 0; secOff--) {
                    int baseLy = secOff << 4;
                    int baseBlockY = minBlockY + baseLy;
                    LevelChunkSection sec = sections[(baseBlockY >> 4) - minSectionY];

                    // WG-18: O(1) uniform-solid underground section fast path.
                    if (isNoiseAquifer && defaultSolidPlain && sec.hasOnlyAir()) {
                        boolean allSolid = true;
                        outerCheck:
                        for (int ly = baseLy + 15; ly >= baseLy; ly--) {
                            for (int lz = 0; lz < 16; lz++) {
                                for (int lx = 0; lx < 16; lx++) {
                                    if (!(densities[volume.indexUnchecked(lx, ly, lz)] > 0.0f)) {
                                        allSolid = false;
                                        break outerCheck;
                                    }
                                }
                            }
                        }
                        if (allSolid && ((FastUniformSection) (Object) sec).fellesopt$tryFillUniformSolid(defaultBlock)) {
                            int topY = baseBlockY + 15;
                            for (int lz = 0; lz < 16; lz++) {
                                int row = lz << 4;
                                for (int lx = 0; lx < 16; lx++) {
                                    int col = row | lx;
                                    if (topY >= oceanH[col] - 1 && oceanFloor.update(lx, topY, lz, defaultBlock)) {
                                        oceanH[col] = topY + 1;
                                    }
                                    if (topY >= worldH[col] - 1 && worldSurface.update(lx, topY, lz, defaultBlock)) {
                                        worldH[col] = topY + 1;
                                    }
                                }
                            }
                            solidBypass += 4096L;
                            continue;
                        }
                    }

                    // Mixed section: top-down Y, contiguous (lz, lx) matching PalettedContainer layout.
                    anyFluidMarks = false;
                    for (int localY = 15; localY >= 0; localY--) {
                        int ly = baseLy + localY;
                        int blockY = baseBlockY + localY;
                        for (int lz = 0; lz < 16; lz++) {
                            int blockZ = minBlockZ + lz;
                            int row = lz << 4;
                            for (int lx = 0; lx < 16; lx++) {
                                float density = densities[volume.indexUnchecked(lx, ly, lz)];
                                BlockState state;
                                boolean checkFluidUpdate;
                                if (isNoiseAquifer) {
                                    if (density > 0.0f) {
                                        state = defaultBlock;
                                        checkFluidUpdate = false;
                                        solidBypass++;
                                    } else if (blockY > skipAboveY) {
                                        state = globalPicker.computeFluid(minBlockX + lx, blockY, blockZ).at(blockY);
                                        checkFluidUpdate = false;
                                        if (state == air) {
                                            skyAirBypass++;
                                            continue;
                                        }
                                    } else {
                                        state = aquifer.computeSubstance(minBlockX + lx, blockY, blockZ, density);
                                        if (state == null) state = defaultBlock;
                                        checkFluidUpdate = true;
                                    }
                                } else {
                                    state = aquifer.computeSubstance(minBlockX + lx, blockY, blockZ, density);
                                    if (state == null) state = defaultBlock;
                                    checkFluidUpdate = true;
                                }

                                if (state == air) continue;

                                sec.setBlockState(lx, localY, lz, state, false);
                                int col = row | lx;
                                if (blockY >= oceanH[col] - 1 && oceanFloor.update(lx, blockY, lz, state)) {
                                    oceanH[col] = blockY + 1;
                                }
                                if (blockY >= worldH[col] - 1 && worldSurface.update(lx, blockY, lz, state)) {
                                    worldH[col] = blockY + 1;
                                }
                                if (checkFluidUpdate && aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                                    int mark = lz << 8 | lx << 4 | 15 - localY;
                                    fluidMarks[mark >>> 6] |= 1L << mark;
                                    anyFluidMarks = true;
                                }
                            }
                        }
                    }
                    if (anyFluidMarks) {
                        for (int word = 0; word < fluidMarks.length; word++) {
                            for (long bits = fluidMarks[word]; bits != 0; bits &= bits - 1) {
                                int mark = word << 6 | Long.numberOfTrailingZeros(bits);
                                mutablePos.set(minBlockX + (mark >>> 4 & 15), baseBlockY + 15 - (mark & 15), minBlockZ + (mark >>> 8));
                                chunk.markPosForPostProcessing(mutablePos);
                            }
                            fluidMarks[word] = 0L;
                        }
                    }
                }
            } else {
                for (int lz = 0; lz < sizeZ; lz++) {
                    int blockZ = volume.blockZ(lz);
                    for (int lx = 0; lx < sizeX; lx++) {
                        int blockX = volume.blockX(lx);
                        int oceanH = oceanFloor.getFirstAvailable(lx, lz);
                        int worldH = worldSurface.getFirstAvailable(lx, lz);
                        int cachedSecY = Integer.MIN_VALUE;
                        LevelChunkSection cachedSec = null;

                        for (int ly = sizeY - 1; ly >= 0; ly--) {
                            int blockY = volume.blockY(ly);
                            float density = densities[volume.indexUnchecked(lx, ly, lz)];
                            BlockState state;
                            boolean checkFluidUpdate;
                            if (isNoiseAquifer) {
                                if (density > 0.0f) {
                                    state = defaultBlock;
                                    checkFluidUpdate = false;
                                    solidBypass++;
                                } else if (blockY > skipAboveY) {
                                    state = globalPicker.computeFluid(blockX, blockY, blockZ).at(blockY);
                                    checkFluidUpdate = false;
                                    if (state == air) {
                                        skyAirBypass++;
                                        continue;
                                    }
                                } else {
                                    state = aquifer.computeSubstance(blockX, blockY, blockZ, density);
                                    if (state == null) state = defaultBlock;
                                    checkFluidUpdate = true;
                                }
                            } else {
                                state = aquifer.computeSubstance(blockX, blockY, blockZ, density);
                                if (state == null) state = defaultBlock;
                                checkFluidUpdate = true;
                            }

                            if (state == air) continue;

                            int secY = blockY >> 4;
                            if (secY != cachedSecY) {
                                cachedSecY = secY;
                                cachedSec = sections[secY - minSectionY];
                            }
                            cachedSec.setBlockState(lx, blockY & 15, lz, state, false);

                            if (blockY >= oceanH - 1 && oceanFloor.update(lx, blockY, lz, state)) {
                                oceanH = blockY + 1;
                            }
                            if (blockY >= worldH - 1 && worldSurface.update(lx, blockY, lz, state)) {
                                worldH = blockY + 1;
                            }
                            if (checkFluidUpdate && aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                                mutablePos.set(blockX, blockY, blockZ);
                                chunk.markPosForPostProcessing(mutablePos);
                            }
                        }
                    }
                }
            }
        }
        WorldgenOptimizations.DO_FILL_CHUNKS.increment();
        WorldgenOptimizations.DO_FILL_SOLID_BYPASS.add(solidBypass);
        WorldgenOptimizations.DO_FILL_SKY_AIR_BYPASS.add(skyAirBypass);
    }
}
