package dev.felle.optimizations.render.gpu;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts what instancing left to the original path, by label. At most {@code bound} distinct labels are kept; the rest
 * are pooled as "other". Render thread only; touched only on the fallback path.
 */
public final class FallbackTally {
    private final int bound;
    private final Map<String, long[]> counts = new HashMap<>();
    private long other;

    public FallbackTally(int bound) {
        this.bound = bound;
    }

    public void add(String label) {
        long[] count = counts.get(label);
        if (count == null) {
            if (counts.size() >= bound) {
                other++;
                return;
            }
            counts.put(label, count = new long[1]);
        }
        count[0]++;
    }

    /** The {@code limit} largest entries, largest first and then by name. */
    public String summary(int limit) {
        var entries = new java.util.ArrayList<Map.Entry<String, Long>>();
        counts.forEach((label, count) -> entries.add(Map.entry(label, count[0])));
        if (other > 0) entries.add(Map.entry("other", other));
        if (entries.isEmpty()) return "none";
        entries.sort(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        var text = new StringBuilder("{");
        for (int i = 0; i < Math.min(limit, entries.size()); i++) {
            if (i > 0) text.append(", ");
            text.append(entries.get(i).getKey()).append('=').append(entries.get(i).getValue());
        }
        return text.append('}').toString();
    }

    public void clear() {
        counts.clear();
        other = 0;
    }
}
