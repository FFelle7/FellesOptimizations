package dev.felle.optimizations.smoke.audit;

import java.util.IdentityHashMap;
import java.util.List;

/** Measures collection identity only. A matching list does not qualify its writers or rendered output. */
final class ItemListReuseAudit {
    enum Result { EXCLUDED, FIRST_USE, REPEAT, CAPPED }

    private static final Class<?> SMALL_IMMUTABLE = List.of(1).getClass();
    private static final Class<?> LARGE_IMMUTABLE = List.of(1, 2, 3).getClass();

    private final int limit;
    private final IdentityHashMap<List<?>, Long> domains = new IdentityHashMap<>();

    ItemListReuseAudit(int limit) { this.limit = limit; }

    Result observe(List<?> quads, int domain) {
        if (domain < 0 || domain >= Long.SIZE || quads.isEmpty()) return Result.EXCLUDED;
        Class<?> type = quads.getClass();
        if (type != SMALL_IMMUTABLE && type != LARGE_IMMUTABLE) return Result.EXCLUDED;
        long domainBit = 1L << domain;
        Long previous = domains.get(quads);
        if (previous != null && (previous & domainBit) != 0) return Result.REPEAT;
        if (previous == null && domains.size() >= limit) return Result.CAPPED;
        domains.put(quads, previous == null ? domainBit : previous | domainBit);
        return Result.FIRST_USE;
    }
}
