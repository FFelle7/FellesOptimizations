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
 * Camera- and travel-directional neighborhood selector for {@link ChunkTaskPriorityQueue#pop()}.
 *
 * <p>Vanilla pops chunks strictly one Chebyshev ticket-priority ring at a time in scanline order
 * ({@code z = -RD..+RD}), forcing forward-visible chunks at ring {@code R} to sit unmeshable
 * waiting for their ring {@code R + 1} forward neighbors while all behind-camera chunks in ring
 * {@code R} drain first.
 *
 * <p>This selector scans a bounded lookahead window across {@code [topPriorityQueueIndex ..
 * topPriorityQueueIndex + LOOKAHEAD_BUCKETS]} (up to {@code MAX_SCAN} queued keys total) and pops
 * the dependency-ready chunk with the lowest {@link DirectionalChunkGenFocus#score}. Chunks within
 * 3 chunks of any viewer always score strictly below all farther chunks, level-0 critical tickets
 * stay strictly intra-bucket, and every 8th pop falls through to vanilla strict FIFO on
 * {@code topPriorityQueueIndex} so behind-camera chunks never starve.
 */
@Mixin(ChunkTaskPriorityQueue.class)
public abstract class DirectionalChunkGenPriorityMixin implements DimensionQueue {
    @Shadow @Final private List<Long2ObjectLinkedOpenHashMap<List<Runnable>>> queuesPerPriority;
    @Shadow private volatile int topPriorityQueueIndex;
    @Shadow public abstract boolean hasWork();

    @Unique private static final int MAX_SCAN = 128;
    @Unique private static final int LOOKAHEAD_BUCKETS = Math.max(0, Math.min(12,
            Integer.getInteger("fellesopt.chunkLookaheadBuckets", 0)));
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
        int queueCount = this.queuesPerPriority.size();
        int maxBucket = idx == 0 ? 0 : Math.min(queueCount - 1, idx + LOOKAHEAD_BUCKETS);
        Long2ObjectLinkedOpenHashMap<List<Runnable>> topMap = this.queuesPerPriority.get(idx);
        if (maxBucket == idx && topMap.size() <= 1) {
            return;
        }
        // Reserve every 8th pop for strict FIFO on topPriorityQueueIndex so behind-camera chunks never starve.
        if ((++this.fellesopt$popCounter & 7) == 0) {
            return;
        }
        DirectionalChunkGenFocus focus = this.fellesopt$focus;
        if (focus == null || !focus.fresh(System.nanoTime())) {
            return;
        }

        long bestKey = 0L;
        int bestBucket = -1;
        Long2ObjectLinkedOpenHashMap<List<Runnable>> bestMap = null;
        float bestScore = Float.POSITIVE_INFINITY;
        int scanned = 0;

        for (int b = idx; b <= maxBucket && scanned < MAX_SCAN; b++) {
            Long2ObjectLinkedOpenHashMap<List<Runnable>> map = this.queuesPerPriority.get(b);
            if (map.isEmpty()) {
                continue;
            }
            LongIterator it = map.keySet().iterator();
            while (it.hasNext() && scanned < MAX_SCAN) {
                long key = it.nextLong();
                float score = focus.score(ChunkPos.getX(key), ChunkPos.getZ(key), DIRECTION_BIAS);
                if (score < bestScore) {
                    bestScore = score;
                    bestKey = key;
                    bestBucket = b;
                    bestMap = map;
                }
                scanned++;
            }
        }
        if (bestMap == null) {
            return;
        }

        List<Runnable> tasks = bestMap.remove(bestKey);
        if (bestBucket == idx) {
            DirectionalChunkGenFocus.INTRA_BUCKET_POPS.increment();
            while (this.hasWork() && this.queuesPerPriority.get(this.topPriorityQueueIndex).isEmpty()) {
                this.topPriorityQueueIndex++;
            }
        } else {
            DirectionalChunkGenFocus.CROSS_BUCKET_POPS.increment();
        }
        cir.setReturnValue(new ChunkTaskPriorityQueue.TasksForChunk(bestKey, tasks));
    }
}
