package dev.felle.optimizations.core;

import java.util.concurrent.atomic.LongAdder;

/** Optional counts at hot hooks that do not already publish metrics. */
public final class WorkloadCounters {
    private WorkloadCounters() {}
    public static final boolean DETAIL = Boolean.getBoolean("fellesopt.workloadCounters");
    public static final LongAdder LIGHT_TASKS = new LongAdder();
    public static final LongAdder ENCHANTMENT_ITERATIONS = new LongAdder();
    public static final LongAdder SLOT_MATCHES = new LongAdder();
    public static final LongAdder SLOT_FALLBACKS = new LongAdder();
}
