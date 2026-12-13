package dev.felle.optimizations.sim.worldgen;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.Arrays;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * WG-1. Only used from the game's internal LevelChunkSection recount. Arbitrary
 * PalettedContainer callbacks must observe the original map traversal order.
 */
public final class FastPaletteCount {
    private static final int MAX_DIRECT_BITS = 8;
    private static final int MAX_DIRECT_SIZE = 1 << MAX_DIRECT_BITS;

    private static final ThreadLocal<int[]> SCRATCH = ThreadLocal.withInitial(() -> new int[MAX_DIRECT_SIZE + 1]);
    private static final MethodHandle DATA_GETTER = resolveDataGetter();

    private FastPaletteCount() {}

    private static MethodHandle resolveDataGetter() {
        try {
            Field f = PalettedContainer.class.getDeclaredField("data");
            f.setAccessible(true);
            return MethodHandles.lookup()
                .unreflectGetter(f)
                .asType(MethodType.methodType(Object.class, PalettedContainer.class));
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object readData(PalettedContainer<?> container) {
        if (DATA_GETTER == null) return null;
        try {
            return (Object) DATA_GETTER.invokeExact((PalettedContainer<?>) container);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Attempts direct-array counting. Returns {@code true} if handled, or {@code false} to delegate to vanilla.
     */
    public static <T> boolean tryCount(BitStorage storage, Palette<T> palette, PalettedContainer.CountConsumer<T> consumer) {
        if (storage == null || storage.getClass() != SimpleBitStorage.class || storage.getSize() != 4096
                || storage.getBits() < 4 || storage.getBits() > MAX_DIRECT_BITS || palette.getSize() <= 1) {
            WorldgenOptimizations.PALETTE_COUNTS_FALLBACK.increment();
            return false;
        }
        int[] counts = SCRATCH.get();
        // One primitive owner marker. No references to levels, palettes or callbacks survive return.
        if (counts[MAX_DIRECT_SIZE] != 0) {
            WorldgenOptimizations.PALETTE_COUNTS_FALLBACK.increment();
            return false;
        }
        counts[MAX_DIRECT_SIZE] = 1;
        try {
            int domain = 1 << storage.getBits();
            Arrays.fill(counts, 0, domain, 0);
            // Use the storage's native traversal. No raw array escape or section-cache exemption.
            storage.getAll(id -> counts[id]++);
            for (int id = 0; id < domain; id++) {
                int n = counts[id];
                if (n != 0) consumer.accept(palette.valueFor(id), n);
            }
            WorldgenOptimizations.PALETTE_COUNTS_FAST.increment();
            return true;
        } finally {
            counts[MAX_DIRECT_SIZE] = 0;
        }
    }
}
