package dev.felle.optimizations.render;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.world.level.material.MapColor;

/** Last uploaded color bytes, owned by map preparation on the client thread. */
public final class MapColorMirror {
    public static final int PIXELS = 128 * 128;
    // Reserve room for tokens, array headers, weak references, backing table and LRU links.
    private static final int MAX_ENTRIES = 496;
    private record Entry(WeakReference<Object> pixels, byte[] colors) {}
    private static final Map<Object, Entry> MIRRORS = new LinkedHashMap<>(16, 0.75f, true);

    private static long conversions, uploads, hits, misses, evictions, generation;

    private MapColorMirror() {}

    public static void recordUpload(int converted) {
        conversions += converted;
        uploads++;
    }

    public static long conversions() { return conversions; }
    public static long uploads() { return uploads; }

    @FunctionalInterface public interface Writer { void set(int x, int y, int rgba); }

    public static byte[] previous(Object token, Object pixels) {
        Entry entry = MIRRORS.get(token);
        if (entry == null || pixels == null || entry.pixels.get() != pixels) {
            misses++;
            if (entry != null) remove(token);
            return null;
        }
        hits++;
        return entry.colors;
    }

    public static void remember(Object token, Object pixels, byte[] colors) {
        if (pixels == null || colors.length != PIXELS) {
            remove(token);
            return;
        }
        MIRRORS.put(token, new Entry(new WeakReference<>(pixels), colors.clone()));
        if (MIRRORS.size() > MAX_ENTRIES) {
            MIRRORS.remove(MIRRORS.keySet().iterator().next());
            evictions++;
        }
    }

    /** Invalidate on any failure. A texture can already contain part of the update at that point. */
    public static void update(Object token, byte[] before, byte[] now, Writer writer, Runnable upload) {
        int first = Arrays.mismatch(before, now);
        if (first < 0) return;
        boolean committed = false;
        try {
            int changed = 0;
            for (int i = first; i < PIXELS; i++) {
                if (before[i] != now[i]) {
                    writer.set(i & 127, i >>> 7, MapColor.getColorFromPackedId(now[i]));
                    changed++;
                }
            }
            upload.run();
            recordUpload(changed);
            System.arraycopy(now, first, before, first, PIXELS-first);
            committed = true;
        } finally {
            if (!committed) remove(token);
        }
    }

    public static int entries() { return MIRRORS.size(); }
    public static long estimatedBytes() { return 16_384L + (PIXELS+256L)*entries(); }
    public static long hits() { return hits; }
    public static long misses() { return misses; }
    public static long evictions() { return evictions; }
    public static long generation() { return generation; }
    public static void remove(Object token) { MIRRORS.remove(token); }
    public static void clear() { MIRRORS.clear(); generation++; }
}
