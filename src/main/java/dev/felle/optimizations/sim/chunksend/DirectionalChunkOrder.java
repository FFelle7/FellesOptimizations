package dev.felle.optimizations.sim.chunksend;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongFunction;
import net.minecraft.world.level.ChunkPos;

/** Server-thread state of one PlayerChunkSender. Only previously sent positions in this map count as neighbors. */
public final class DirectionalChunkOrder {
    public static final int MAX_RECENT = 1024;
    private static final float BIAS = 0.45f;
    private static final float CLUSTER = 0.55f;
    private static final float MIN_FACTOR = CLUSTER / (1.0f + 0.15f * 8);
    private final LongLinkedOpenHashSet recent = new LongLinkedOpenHashSet(16);
    private WeakReference<Object> owner;
    private long hits, misses, evictions;

    public void begin(Object chunkMap) {
        if (owner == null || owner.get() != chunkMap) {
            evictions += recent.size();
            recent.clear();
            owner = new WeakReference<>(chunkMap);
        }
    }

    public void add(long key) {
        if (recent.size() == MAX_RECENT && !recent.contains(key)) {
            recent.removeFirstLong();
            evictions++;
        }
        recent.addAndMoveToLast(key);
    }

    public void remove(long key) {
        if (recent.remove(key)) evictions++;
    }

    public int entries() { return recent.size(); }
    public long hits() { return hits; }
    public long misses() { return misses; }
    public long evictions() { return evictions; }
    // Two primitive long arrays at up to 2048 slots each, including retained capacity after clear().
    public long estimatedMaxBytes() { return 512L + 16L * 2049; }

    /**
     * Keep the best <i>ready</i> quota. A missing send dependency must not use a slot every tick while ready
     * chunks starve. Probe only candidates that can improve the sorted prefix, at most once per pending key.
     * The owner removes the final selection after iteration, leaving all other pending work intact.
     */
    public <T> List<T> selectReady(LongSet pending, int quota, int px, int pz, float fx, float fz, LongFunction<T> ready) {
        int cap = Math.min(quota, pending.size());
        if (cap <= 0) return List.of();
        var selected = new ArrayList<T>(cap);
        float[] scores = new float[cap];
        var it = pending.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            int n = selected.size();
            float cutoff = n < cap ? Float.POSITIVE_INFINITY : scores[cap - 1];
            float score = score(key, px, pz, fx, fz, cutoff);
            if (score >= cutoff) continue;
            T chunk = ready.apply(key);
            if (chunk == null) continue;
            int pos = Math.min(n, cap - 1);
            while (pos > 0 && scores[pos - 1] > score) {
                scores[pos] = scores[pos - 1];
                pos--;
            }
            scores[pos] = score;
            if (n == cap) selected.removeLast();
            selected.add(pos, chunk);
        }
        return selected;
    }

    public float score(long key, int px, int pz, float fx, float fz, float cutoff) {
        int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
        int dx = x - px, dz = z - pz;
        // Even eight sent neighbors cannot improve the prefix, so skip all eight hash probes.
        if (cutoff < Float.POSITIVE_INFINITY &&
                DirectionalChunkGenFocus.score(dx, dz, fx, fz, BIAS, MIN_FACTOR) >= cutoff) return cutoff;
        int neighbors = 0;
        if (!recent.isEmpty() && (long) dx * dx + (long) dz * dz > 9) {
            for (int i = -1; i <= 1; i++) {
                for (int j = -1; j <= 1; j++) {
                    if ((i != 0 || j != 0) && recent.contains(ChunkPos.pack(x + i, z + j))) neighbors++;
                }
            }
            hits += neighbors;
            misses += 8 - neighbors;
        }
        float factor = neighbors == 0 ? 1f : CLUSTER / (1f + 0.15f * neighbors);
        return DirectionalChunkGenFocus.score(dx, dz, fx, fz, BIAS, factor);
    }
}
