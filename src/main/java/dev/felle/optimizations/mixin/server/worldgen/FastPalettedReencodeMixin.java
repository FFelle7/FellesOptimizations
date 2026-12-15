package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.TrackedBitStorage;
import dev.felle.optimizations.sim.worldgen.FourBitStorage;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.Arrays;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Bounded scratch and first-occurrence remap for {@link PalettedContainer#reencodeContents} (WG-7).
 *
 * <p>JFR profiling of 961-chunk worldgen identified {@code PalettedContainer.reencodeContents} as the #1 allocation
 * site (22.83% of all JVM allocations) and #2 CPU hotspot (5.68% of total CPU), because every section pack/unpack
 * allocates a fresh {@code int[4096]} (16 KiB) and performs a {@code HashMapPalette.idFor} lookup on every run
 * transition. Both callers in {@link PalettedContainer} ({@code pack} and {@code unpack}) immediately consume the
 * returned array in {@code new SimpleBitStorage(bits, size, arr)} without retaining it.
 *
 * <p>This mixin reuses thread-local scratch buffers for standard section sizes (4096 blocks / 64 biomes) and maps
 * each unique source palette ID into {@code dst} at most once in exact first-appearance order, producing 100%
 * bit-identical {@code dst} palettes and bit storage.
 */
@Mixin(PalettedContainer.class)
public abstract class FastPalettedReencodeMixin {
    @Unique private static final int BLOCK_SECTION_SIZE = 4096;
    @Unique private static final int BIOME_SECTION_SIZE = 64;
    @Unique private static final int MAX_REMAP_PALETTE = 512;

    @Unique private static final ThreadLocal<int[]> FELLESOPT_BUF_4096 =
        ThreadLocal.withInitial(() -> new int[BLOCK_SECTION_SIZE]);
    @Unique private static final ThreadLocal<int[]> FELLESOPT_BUF_64 =
        ThreadLocal.withInitial(() -> new int[BIOME_SECTION_SIZE]);
    @Unique private static final ThreadLocal<int[]> FELLESOPT_REMAP =
        ThreadLocal.withInitial(() -> new int[MAX_REMAP_PALETTE+1]);
    @Unique private static final ThreadLocal<long[]> FELLESOPT_PACK_WORDS =
        WorldgenOptimizations.FOUR_BIT_REQUESTED ? ThreadLocal.withInitial(() -> new long[256]) : null;

    @Unique
    private static boolean fellesopt$stockPalette(Palette<?> palette) {
        if (palette == null || palette.getClass().getClassLoader()!=PalettedContainer.class.getClassLoader()) return false;
        return switch (palette.getClass().getName()) {
            case "net.minecraft.world.level.chunk.LinearPalette", "net.minecraft.world.level.chunk.HashMapPalette",
                 "net.minecraft.world.level.chunk.GlobalPalette", "net.minecraft.world.level.chunk.SingleValuePalette" -> true;
            default -> false;
        };
    }

    // Called inside WG-7's existing reentry guard. In 26.3 pack() owns the container and
    // passes an empty HashMapPalette. unpack() uses a different source palette.
    @Unique
    private static <T> boolean fellesopt$tryFourBitPack(BitStorage storage, Palette<T> src, Palette<T> dst,
                                                        PaletteResize<T> noResize, int[] out, int[] remap) {
        if (out.length != BLOCK_SECTION_SIZE || storage.getBits() != 4 || dst.getClass() != HashMapPalette.class
            || !src.getClass().getName().equals("net.minecraft.world.level.chunk.LinearPalette")
            || dst.getSize() != 0 || src.getSize() < 1 || src.getSize() > 16) return false;
        if (!(storage instanceof TrackedBitStorage tracked)) {
            WorldgenOptimizations.FOUR_BIT_UNAVAILABLE.increment();
            return false;
        }
        if (tracked.fellesopt$rawExposed()) {
            WorldgenOptimizations.FOUR_BIT_ALIAS.increment();
            return false;
        }
        if (!(storage instanceof FourBitStorage access)) {
            WorldgenOptimizations.FOUR_BIT_UNAVAILABLE.increment();
            return false;
        }
        long[] words = FELLESOPT_PACK_WORDS.get();
        if (!access.fellesopt$copyFourBitWords(words)) {
            WorldgenOptimizations.FOUR_BIT_UNAVAILABLE.increment();
            return false;
        }
        // Cheap admission screen only. The sample never substitutes for validating or
        // decoding the rest of the section. Compare adjacent nibbles, ignoring the top gap.
        int uniform = 0;
        for (int w = 0; w < 256; w += 17) {
            long word = words[w];
            if (((word ^ (word >>> 4)) << 4) == 0) uniform++;
        }
        if (uniform < 8) {
            WorldgenOptimizations.FOUR_BIT_SPARSE.increment();
            return false;
        }
        // No fallback after the first destination mutation. Every represented ID,
        // including a malformed ID, reaches src.valueFor in first-appearance order.
        Arrays.fill(remap, 0, 16, -1);
        int uniformWords = 0;
        for (int w = 0; w < 256; ) {
            int start = w;
            long word = words[w++];
            if (((word ^ (word >>> 4)) << 4) == 0) {
                int id = (int) word & 15;
                int mapped = remap[id];
                if (mapped < 0) remap[id] = mapped = dst.idFor(src.valueFor(id), noResize);
                while (w < 256 && words[w] == word) w++;
                uniformWords += w - start;
                Arrays.fill(out, start << 4, w << 4, mapped);
            } else {
                for (int pos = start << 4, end = w << 4; pos < end; pos++) {
                    int id = (int) word & 15;
                    int mapped = remap[id];
                    if (mapped < 0) remap[id] = mapped = dst.idFor(src.valueFor(id), noResize);
                    out[pos] = mapped;
                    word >>>= 4;
                }
            }
        }
        WorldgenOptimizations.FOUR_BIT_UNIFORM_WORDS.add(uniformWords);
        return true;
    }

    @WrapMethod(method = "reencodeContents")
    private static <T> int[] fellesopt$fastReencodeContents(
        BitStorage storage, Palette<T> src, Palette<T> dst, Operation<int[]> original
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled() || storage==null
                || (storage.getClass()!=SimpleBitStorage.class && storage.getClass()!=ZeroBitStorage.class)
                || !fellesopt$stockPalette(src) || !fellesopt$stockPalette(dst)) {
            WorldgenOptimizations.REENCODE_FALLBACK.increment();
            return original.call(storage, src, dst);
        }
        int size=storage.getSize();
        int[] remap=FELLESOPT_REMAP.get();
        if ((size!=BLOCK_SECTION_SIZE && size!=BIOME_SECTION_SIZE) || remap[MAX_REMAP_PALETTE]!=0) {
            WorldgenOptimizations.REENCODE_FALLBACK.increment();
            return original.call(storage, src, dst);
        }
        remap[MAX_REMAP_PALETTE]=1;
        try {
            int[] out = size==BLOCK_SECTION_SIZE ? FELLESOPT_BUF_4096.get() : FELLESOPT_BUF_64.get();
            PaletteResize<T> noResize=PaletteResize.noResizeExpected();
            if (storage instanceof ZeroBitStorage) {
                Arrays.fill(out,dst.idFor(src.valueFor(0),noResize));
            } else if (WorldgenOptimizations.FOUR_BIT_REQUESTED
                    && fellesopt$tryFourBitPack(storage, src, dst, noResize, out, remap)) {
                WorldgenOptimizations.FOUR_BIT_SECTIONS.increment();
            } else {
                storage.unpack(out);
                int domain=src.getSize();
                if (domain<=0 || domain>MAX_REMAP_PALETTE) domain=0;
                Arrays.fill(remap,0,domain,-1);
                int previous=-1, mapped=-1;
                for (int i=0;i<size;i++) {
                    int id=out[i];
                    if (id!=previous) {
                        previous=id;
                        mapped=id>=0 && id<domain ? remap[id] : -1;
                        if (mapped==-1) {
                            mapped=dst.idFor(src.valueFor(id),noResize);
                            if (id>=0 && id<domain) remap[id]=mapped;
                        }
                    }
                    out[i]=mapped;
                }
            }
            WorldgenOptimizations.REENCODES.increment();
            WorldgenOptimizations.REENCODE_BYTES.add((long)size*Integer.BYTES);
            return out;
        } finally {
            remap[MAX_REMAP_PALETTE]=0;
        }
    }
}
