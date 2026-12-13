package dev.felle.optimizations.mixin.server.chunksend;

import net.minecraft.server.level.ChunkTaskDispatcher;
import net.minecraft.server.level.ChunkTaskPriorityQueue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkTaskDispatcher.class)
public interface ChunkTaskDispatcherAccessor {
    @Accessor("queue") ChunkTaskPriorityQueue fellesopt$queue();
}
