package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.ParallelWorldgenScheduler;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StaticCache2D;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Spatial-locked parallel dispatch for world-generation stages that vanilla runs synchronously on the single-threaded
 * {@code ConsecutiveExecutor("worldgen")} (WG-5).
 *
 * <p>Unblocks {@code worldgenTaskDispatcher} immediately by returning a {@link CompletableFuture} backed by
 * {@link ParallelWorldgenScheduler} on {@link Util#backgroundExecutor()}, guaranteeing strict spatial exclusion across
 * each stage's write footprint ({@code FEATURES} locks its {@code max(1, blockStateWriteRadius)} neighborhood;
 * {@code STRUCTURE_REFERENCES} and {@code SPAWN} lock their own chunk {@code radius = 0}).
 */
@Mixin(ChunkMap.class)
public abstract class ParallelWorldgenMixin {
    @Shadow @Final private ServerLevel level;

    @WrapMethod(method = "applyStep")
    private CompletableFuture<ChunkAccess> fellesopt$parallelApplyStep(
        GenerationChunkHolder holder, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
        Operation<CompletableFuture<ChunkAccess>> original
    ) {
        ChunkStatus target = step.targetStatus();
        // Only offload heavy feature decoration (FEATURES); lightweight stages like STRUCTURE_REFERENCES stay inline
        // so they never suffer head-of-line queueing behind slow FEATURES tasks. INITIALIZE_LIGHT is also scheduled:
        // it reads its own chunk's blocks while writing sky sources, which a neighbour's FEATURES could now be changing.
        if (target != ChunkStatus.FEATURES && target != ChunkStatus.INITIALIZE_LIGHT) {
            return original.call(holder, step, cache);
        }
        int lockRadius = Math.max(1, step.blockStateWriteRadius());
        ChunkPos pos = holder.getPos();
        boolean dedicated = this.level.getServer().isDedicatedServer();
        ParallelWorldgenScheduler scheduler = ParallelWorldgenScheduler.forOwner(
            this.level, Util.backgroundExecutor(), dedicated);
        if (target == ChunkStatus.INITIALIZE_LIGHT) {
            return scheduler.submitWhileRunning(pos.x(), pos.z(), 0, () -> original.call(holder, step, cache));
        }
        return scheduler.submit(pos.x(), pos.z(), lockRadius, () -> original.call(holder, step, cache));
    }
}
