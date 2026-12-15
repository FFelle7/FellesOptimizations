package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.Features;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Minecraft's background pool ({@code Worker-Main-N}: chunk generation, loading and other background jobs) runs at
 * normal priority, the same as the render and server threads, and has one thread per core but one. This lowers those
 * workers one step, so a busy generation burst yields to the threads that make frames and ticks. Nothing about what
 * runs changes; Windows honours Java thread priorities. The pool creates threads lazily, so it is rechecked every
 * few seconds. Only threads still at the priority we expect are touched.
 */
public final class WorkerPriority {
    static final String PREFIX = "Worker-Main-";
    /** Below Sodium's chunk-meshing workers (priority 3) and Render/Server (5), so visible meshes aren't starved by worldgen. */
    static final int LOWERED = Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 3);
    private static final int CHECK_EVERY_TICKS = 60;
    private static boolean applied;
    private static final Map<Thread, Integer> OWNED = new WeakHashMap<>();
    private static volatile int lastLowered;

    private WorkerPriority() {}

    /** Client tick. */
    public static void tick() {
        try {
            boolean on = Features.WORKER_PRIORITY.active();
            if (!on && !applied && OWNED.isEmpty()) return;
            if (on == applied && ClientTicks.now() % CHECK_EVERY_TICKS != 0) return;
            applied = on;
            lastLowered = apply(on);
        } catch (Throwable t) {
            Features.WORKER_PRIORITY.fail("worker priority", t);
        }
    }

    /** Lowers (or restores) every matching worker; returns how many are at the lowered priority now. */
    static int apply(boolean lower) {
        if (!lower) {
            var entries = OWNED.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                Thread thread = entry.getKey();
                if (thread != null && thread.isAlive() && thread.getPriority() == LOWERED) {
                    thread.setPriority(entry.getValue());
                }
                entries.remove();
            }
            return 0;
        }
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) root = root.getParent();
        Thread[] threads = new Thread[root.activeCount() + 16];
        int n = root.enumerate(threads, true);
        int lowered = 0;
        for (int i = 0; i < n; i++) {
            Thread thread = threads[i];
            if (thread == null || !thread.getName().startsWith(PREFIX)) continue;
            int priority = thread.getPriority();
            if (priority == Thread.NORM_PRIORITY && !OWNED.containsKey(thread)) {
                thread.setPriority(LOWERED);
                OWNED.put(thread, priority);
            }
            if (OWNED.containsKey(thread) && thread.getPriority() == LOWERED) lowered++;
        }
        return lowered;
    }

    public static int lastLoweredCount() { return lastLowered; }
}
