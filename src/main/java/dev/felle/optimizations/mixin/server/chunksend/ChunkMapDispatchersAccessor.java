package dev.felle.optimizations.mixin.server.chunksend;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTaskDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkMap.class)
public interface ChunkMapDispatchersAccessor {
    @Accessor("worldgenTaskDispatcher") ChunkTaskDispatcher fellesopt$worldgenDispatcher();

    @Accessor("lightTaskDispatcher") ChunkTaskDispatcher fellesopt$lightDispatcher();
}
