package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.FastCountablePaletteData;
import dev.felle.optimizations.sim.worldgen.FastPaletteCount;
import dev.felle.optimizations.sim.worldgen.FastUniformSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * WG-18: Zero-allocation O(1) uniform solid section fill for {@link LevelChunkSection}.
 */
@Mixin(LevelChunkSection.class)
public abstract class FastUniformSectionMixin implements FastUniformSection {
    @Shadow private short nonEmptyBlockCount;
    @Shadow private short fluidCount;
    @Shadow private short tickingBlockCount;
    @Shadow private short tickingFluidCount;
    @Shadow @Final private PalettedContainer<BlockState> states;

    @Override
    @SuppressWarnings("unchecked")
    public boolean fellesopt$tryFillUniformSolid(BlockState state) {
        Object data = FastPaletteCount.readData(this.states);
        if (data instanceof FastCountablePaletteData<?> fastData
            && ((FastCountablePaletteData<BlockState>) fastData).fellesopt$tryReplaceSingleValue(state)) {
            this.nonEmptyBlockCount = 4096;
            this.fluidCount = 0;
            this.tickingBlockCount = 0;
            this.tickingFluidCount = 0;
            return true;
        }
        return false;
    }

    @Override
    @SuppressWarnings("unchecked")
    public BlockState fellesopt$getUniformBlockState() {
        Object data = FastPaletteCount.readData(this.states);
        if (data instanceof FastCountablePaletteData<?> fastData) {
            return ((FastCountablePaletteData<BlockState>) fastData).fellesopt$getSingleValue();
        }
        return null;
    }
}
