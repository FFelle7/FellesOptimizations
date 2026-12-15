package dev.felle.optimizations.mixin.server.chunksend;

import dev.felle.optimizations.sim.chunksend.DimensionQueue;
import dev.felle.optimizations.sim.chunksend.DirectionalChunkGenFocus;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.List;
import net.minecraft.server.level.ChunkTaskPriorityQueue;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Camera-directional intra-priority selector for {@link ChunkTaskPriorityQueue#pop()}.
 *
 * <p>Vanilla pops chunks at the same ticket priority level strictly in FIFO scanline order ({@code z = -RD..+RD}),
 * forcing forward-center horizon chunks to wait behind 30-60 off-axis flank chunks before their neighbors finish
 * generating. Within the highest non-empty priority bucket, this mixin scans up to 64 queued keys and dispatches the
 * chunk best aligned with the forward view of any player in the queue's own dimension, while reserving every 8th pop
 * for strict FIFO so behind-camera chunks never starve.
 */
@Mixin(ChunkTaskPriorityQueue.class)
public abstract class DirectionalChunkGenPriorityMixin implements DimensionQueue {
    @Shadow @Final private List<Long2ObjectLinkedOpenHashMap<List<Runnable>>> queuesPerPriority;
    @Shadow private volatile int topPriorityQueueIndex;
    @Shadow public abstract boolean hasWork();

    @Unique private static final int MAX_SCAN = 128;
    @Unique private static final float DIRECTION_BIAS = 0.55f;
    @Unique private int fellesopt$popCounter;
    @Unique private volatile DirectionalChunkGenFocus fellesopt$focus;

    @Override
    public void fellesopt$focus(DirectionalChunkGenFocus focus) {
        this.fellesopt$focus = focus;
    }

    @Inject(method = "pop", at = @At("HEAD"), cancellable = true)
    private void fellesopt$directionalPop(CallbackInfoReturnable<ChunkTaskPriorityQueue.TasksForChunk> cir) {
        if (!this.hasWork()) {
            return;
        }
        int idx = this.topPriorityQueueIndex;
        Long2ObjectLinkedOpenHashMap<List<Runnable>> map = this.queuesPerPriority.get(idx);
        if (map.size() <= 1) {
            return;
        }
        // Reserve every 8th pop for strict FIFO so behind-camera chunks make guaranteed forward progress.
        if ((++this.fellesopt$popCounter & 7) == 0) {
            return;
        }
        DirectionalChunkGenFocus focus = this.fellesopt$focus;
        if (focus == null || !focus.fresh(System.nanoTime())) {
            return;
        }

        long bestKey = 0L;
        float bestScore = Float.POSITIVE_INFINITY;
        boolean found = false;
        int scanned = 0;
        LongIterator it = map.keySet().iterator();
        while (it.hasNext() && scanned < MAX_SCAN) {
            long key = it.nextLong();
            float score = focus.score(ChunkPos.getX(key), ChunkPos.getZ(key), DIRECTION_BIAS);
            if (score < bestScore) {
                bestScore = score;
                bestKey = key;
                found = true;
            }
            scanned++;
        }
        if (!found) {
            return;
        }

        List<Runnable> tasks = map.remove(bestKey);
        while (this.hasWork() && this.queuesPerPriority.get(this.topPriorityQueueIndex).isEmpty()) {
            this.topPriorityQueueIndex++;
        }
        cir.setReturnValue(new ChunkTaskPriorityQueue.TasksForChunk(bestKey, tasks));
    }
}
