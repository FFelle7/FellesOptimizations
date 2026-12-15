package dev.felle.optimizations.mixin.server.sharedsections;

import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelChunkSection.class)
public interface LevelChunkSectionCountsAccessor {
    @Accessor("nonEmptyBlockCount")
    short fellesopt$nonEmptyBlockCount();

    @Accessor("fluidCount")
    short fellesopt$fluidCount();
}
