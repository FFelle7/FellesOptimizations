package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Retains a bounded warm pool of idle {@link TransientBlockAllocator} blocks across frames instead of
 * destroying every unused 512 KiB GL/CPU block on the first quiet frame and immediately re-allocating
 * ({@code glBufferStorage} + {@code glMapBufferRange}) on the next burst frame.
 *
 * <p>Benefits both {@code GlTransientMemory$PersistentMapping} (NVIDIA-qualified, AMD, modern Intel)
 * and portable {@code GlTransientMemory$Fallback}. All retained blocks are freed immediately in {@link #close()}.
 */
@Mixin(value = TransientBlockAllocator.class, remap = false)
public abstract class TransientBlockAllocatorMixin<T extends TransientBlockAllocator.Allocator.Block> {
    @Shadow @Final private long blockSize;
    @Shadow @Final private TransientBlockAllocator.Allocator<T> allocator;
    @Shadow @Final private ReferenceArrayList<T> specialBlocks;
    @Shadow @Final private ReferenceArrayList<T> freeBlocks;
    @Shadow @Final private ReferenceArrayList<T> usedBlocks;
    @Shadow private T currentBlock;
    @Shadow private long currentOffset;

    @Unique private static final Runnable NOOP = () -> {};
    @Unique private int fellesopt$idleFrames;
    @Unique private boolean fellesopt$closing;

    @Inject(method = "close", at = @At("HEAD"), remap = false)
    private void fellesopt$beginClose(CallbackInfo ci) {
        this.fellesopt$closing = true;
    }

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void fellesopt$finishClose(CallbackInfo ci) {
        if (!this.freeBlocks.isEmpty()) {
            this.freeBlocks.forEach(this.allocator::free);
            this.freeBlocks.clear();
        }
        this.fellesopt$idleFrames = 0;
        this.fellesopt$closing = false;
    }

    /**
     * @author FellesOptimizations
     * @reason Retain bounded warm blocks across frames to eliminate glBufferStorage/glDeleteBuffers churn spikes.
     */
    @Overwrite(remap = false)
    public Runnable rotate() {
        this.currentBlock = null;
        this.currentOffset = this.blockSize;

        if (this.fellesopt$closing) {
            if (!this.freeBlocks.isEmpty()) {
                this.freeBlocks.forEach(this.allocator::free);
                this.freeBlocks.clear();
            }
            this.fellesopt$idleFrames = 0;
        } else if (!this.freeBlocks.isEmpty()) {
            int maxWarm = TransientMemoryPool.maxWarmBlocks();
            int trimmed = 0;
            while (this.freeBlocks.size() > maxWarm) {
                this.allocator.free(this.freeBlocks.pop());
                trimmed++;
            }
            if (!this.freeBlocks.isEmpty()) {
                if (++this.fellesopt$idleFrames >= TransientMemoryPool.IDLE_FRAMES_BEFORE_TRIM) {
                    this.allocator.free(this.freeBlocks.pop());
                    trimmed++;
                    this.fellesopt$idleFrames = TransientMemoryPool.IDLE_TRIM_STEP_RESET;
                }
            } else {
                this.fellesopt$idleFrames = 0;
            }
            if (trimmed > 0) {
                TransientMemoryPool.recordTrimmed(trimmed);
            }
            if (!this.freeBlocks.isEmpty()) {
                TransientMemoryPool.recordRetained(this.freeBlocks.size());
            }
        } else {
            this.fellesopt$idleFrames = 0;
        }

        boolean noUsed = this.usedBlocks.isEmpty();
        boolean noSpecial = this.specialBlocks.isEmpty();
        if (noUsed && noSpecial) {
            return NOOP;
        }

        final ReferenceArrayList<T> used = noUsed ? null : this.usedBlocks.clone();
        if (!noUsed) {
            this.usedBlocks.clear();
        }
        final ReferenceArrayList<T> special = noSpecial ? null : this.specialBlocks.clone();
        if (!noSpecial) {
            this.specialBlocks.clear();
        }
        return () -> {
            if (used != null) {
                int maxWarm = this.fellesopt$closing ? 0 : TransientMemoryPool.maxWarmBlocks();
                this.freeBlocks.ensureCapacity(Math.min(maxWarm, this.freeBlocks.size() + used.size()));
                for (int i = 0, n = used.size(); i < n; i++) {
                    T block = used.get(i);
                    if (block.suboptimal() || this.fellesopt$closing || this.freeBlocks.size() >= maxWarm) {
                        this.allocator.free(block);
                    } else {
                        this.freeBlocks.add(block);
                    }
                }
            }
            if (special != null) {
                for (int i = 0, n = special.size(); i < n; i++) {
                    this.allocator.free(special.get(i));
                }
            }
        };
    }
}
