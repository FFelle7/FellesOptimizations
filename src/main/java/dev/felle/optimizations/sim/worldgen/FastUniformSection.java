package dev.felle.optimizations.sim.worldgen;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Internal hook implemented by {@code LevelChunkSection} (WG-18) to fill an empty section with a single uniform
 * non-ticking, non-fluid block state in O(1) using {@code SingleValuePalette} + {@code ZeroBitStorage}.
 */
public interface FastUniformSection {
    boolean fellesopt$tryFillUniformSolid(BlockState state);

    BlockState fellesopt$getUniformBlockState();
}
