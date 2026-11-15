package dev.felle.optimizations.visibility;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

/**
 * Which block positions are full opaque cubes, stored as one 4096-bit set per 16x16x16 chunk section.
 *
 * <p>Owned by the visibility worker thread: not thread-safe. Sections that were never set count as empty (air),
 * so missing data can only make things visible, never hidden.
 */
public final class OcclusionVolume {
    /** Words per section: 4096 bits / 64. */
    public static final int WORDS = 64;

    private final Long2ObjectOpenHashMap<long[]> sections = new Long2ObjectOpenHashMap<>();

    // One-entry cache for the hot ray-marching loop.
    private long cachedKey = Long.MIN_VALUE;
    private long[] cachedBits;

    public static long key(int sx, int sy, int sz) {
        return ((long) (sx & 0x3FFFFF) << 42) | ((long) (sz & 0x3FFFFF) << 20) | (sy & 0xFFFFF);
    }

    static int keyX(long key) { return (int) (key >> 42) << 10 >> 10; }

    static int keyZ(long key) { return (int) (key >> 20 & 0x3FFFFF) << 10 >> 10; }

    /** Bit index of a block inside its section, from local coordinates 0..15. */
    public static int index(int lx, int ly, int lz) { return (ly << 8) | (lz << 4) | lx; }

    /** Replaces one section. {@code bits} null or all zero removes it. The array is kept, not copied. */
    public void setSection(int sx, int sy, int sz, long[] bits) {
        long key = key(sx, sy, sz);
        if (bits == null || isEmpty(bits)) sections.remove(key);
        else sections.put(key, bits);
        invalidateCache();
    }

    public void setBlock(int x, int y, int z, boolean solid) {
        long key = key(x >> 4, y >> 4, z >> 4);
        long[] bits = sections.get(key);
        int i = index(x & 15, y & 15, z & 15);
        if (bits == null) {
            if (!solid) return;
            bits = new long[WORDS];
            sections.put(key, bits);
        }
        if (solid) bits[i >>> 6] |= 1L << (i & 63);
        else bits[i >>> 6] &= ~(1L << (i & 63));
        invalidateCache();
    }

    /** Drops every section of one chunk column. */
    public void removeColumn(int cx, int cz) {
        ObjectIterator<Long2ObjectMap.Entry<long[]>> it = sections.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            long key = it.next().getLongKey();
            if (keyX(key) == cx && keyZ(key) == cz) it.remove();
        }
        invalidateCache();
    }

    public void clear() {
        sections.clear();
        invalidateCache();
    }

    public boolean isSolid(int x, int y, int z) {
        long key = key(x >> 4, y >> 4, z >> 4);
        long[] bits;
        if (key == cachedKey) {
            bits = cachedBits;
        } else {
            bits = sections.get(key);
            cachedKey = key;
            cachedBits = bits;
        }
        if (bits == null) return false;
        int i = index(x & 15, y & 15, z & 15);
        return (bits[i >>> 6] & (1L << (i & 63))) != 0;
    }

    /** True when the section holding this block has no solid blocks at all. */
    public boolean sectionEmpty(int x, int y, int z) {
        return sections.get(key(x >> 4, y >> 4, z >> 4)) == null;
    }

    public int sectionCount() { return sections.size(); }

    private void invalidateCache() {
        cachedKey = Long.MIN_VALUE;
        cachedBits = null;
    }

    private static boolean isEmpty(long[] bits) {
        for (long w : bits) if (w != 0) return false;
        return true;
    }
}
