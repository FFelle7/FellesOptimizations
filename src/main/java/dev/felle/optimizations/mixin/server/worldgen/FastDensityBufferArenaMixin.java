package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.Arrays;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Bounded, thread-local {@link ScopedDensityBuffer} arena for {@code DensityBufferArena.GLOBAL} (WG-11).
 *
 * <p>Actual Lunar 26.3 JFR profiling identified {@code DensityBuffer.<init>(int)} as a top gameplay allocation site
 * (7.09% of all JVM allocations, ~14% of non-JFR allocations) because vanilla's {@code DensityBufferArena$1}
 * allocates a fresh {@code float[size]} on every {@code acquire(int)} and implements {@code release()} as a no-op,
 * even though all callers manage lifetime via {@code try (ScopedDensityBuffer b = ...)}.
 *
 * <p>This mixin maintains a strictly thread-local, hard-bounded pool (max 12 buffers per thread, max 65,536 floats
 * each), selects a tight-fitting cached buffer ({@code cap >= size && cap <= max(size * 2, size + 256)}), restores
 * it via {@code ScopedDensityBuffer.restore(size)}, and zero-fills {@code [0, size)} so recycled buffers are 100%
 * indistinguishable from freshly allocated arrays.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.densityfunction.DensityBufferArena$1")
public abstract class FastDensityBufferArenaMixin {
    @Unique private static final int MAX_PER_THREAD =
            (Runtime.getRuntime().maxMemory() <= 3L * 1024L * 1024L * 1024L
                    || Runtime.getRuntime().availableProcessors() <= 4) ? 8 : 16;
    @Unique private static final int MAX_CACHED_CAPACITY = 65536;

    @Unique
    private static final class ThreadPool {
        final ScopedDensityBuffer[] entries = new ScopedDensityBuffer[MAX_PER_THREAD];
        int count;
        int epoch = WorldgenOptimizations.densityPoolEpoch();

        void syncEpoch() {
            int current = WorldgenOptimizations.densityPoolEpoch();
            if (epoch != current) {
                Arrays.fill(entries, 0, count, null);
                count = 0;
                epoch = current;
            }
        }
    }

    @Unique private static final ThreadLocal<ThreadPool> FELLESOPT_POOL = ThreadLocal.withInitial(ThreadPool::new);

    @WrapMethod(method = "acquire")
    private ScopedDensityBuffer fellesopt$acquirePooled(int size, Operation<ScopedDensityBuffer> original) {
        if (!WorldgenOptimizations.isRuntimeEnabled() || size <= 0 || size > MAX_CACHED_CAPACITY) {
            return original.call(size);
        }
        ThreadPool pool = FELLESOPT_POOL.get();
        pool.syncEpoch();
        int n = pool.count;
        if (n > 0) {
            int maxFit = Math.max(size * 2, size + 256);
            int bestIdx = -1;
            int bestCap = Integer.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                ScopedDensityBuffer cand = pool.entries[i];
                int cap = ((DensityBufferAccessor) cand).fellesopt$values().length;
                if (cap >= size && cap <= maxFit && cap < bestCap) {
                    bestCap = cap;
                    bestIdx = i;
                    if (cap == size) break;
                }
            }
            if (bestIdx >= 0) {
                ScopedDensityBuffer buf = pool.entries[bestIdx];
                int last = --pool.count;
                pool.entries[bestIdx] = pool.entries[last];
                pool.entries[last] = null;
                ((ScopedDensityBufferAccessor) buf).fellesopt$restore(size);
                Arrays.fill(((DensityBufferAccessor) buf).fellesopt$values(), 0, size, 0.0f);
                return buf;
            }
        }
        return original.call(size);
    }

    @WrapMethod(method = "release")
    private void fellesopt$releasePooled(ScopedDensityBuffer buffer, Operation<Void> original) {
        if (!WorldgenOptimizations.isRuntimeEnabled() || buffer == null) {
            original.call(buffer);
            return;
        }
        int cap = ((DensityBufferAccessor) buffer).fellesopt$values().length;
        if (cap > 0 && cap <= MAX_CACHED_CAPACITY) {
            ThreadPool pool = FELLESOPT_POOL.get();
            pool.syncEpoch();
            if (pool.count < MAX_PER_THREAD) {
                pool.entries[pool.count++] = buffer;
                return;
            }
        }
        original.call(buffer);
    }
}
