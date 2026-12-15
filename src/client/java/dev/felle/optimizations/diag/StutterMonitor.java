package dev.felle.optimizations.diag;

import com.sun.management.GarbageCollectionNotificationInfo;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Feeds JVM GC pause notifications into a {@link StutterDetector}. */
public final class StutterMonitor {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");
    public static final StutterDetector DETECTOR = new StutterDetector();
    public static final AtomicLong GC_PAUSES = new AtomicLong();
    public static final AtomicLong GC_PAUSE_MICROS = new AtomicLong();
    private static boolean installed;

    private StutterMonitor() {}

    public static synchronized void install() {
        if (installed) return;
        installed = true;
        // GcInfo times are milliseconds since JVM start; map them onto the nanoTime clock once.
        long jvmStartOffsetNanos = System.nanoTime() - ManagementFactory.getRuntimeMXBean().getUptime() * 1_000_000L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!(bean instanceof NotificationEmitter emitter)) continue;
            emitter.addNotificationListener((notification, handback) -> {
                try {
                    if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())) return;
                    GarbageCollectionNotificationInfo info = GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
                    if (!isPause(info.getGcName())) return;
                    long start = jvmStartOffsetNanos + info.getGcInfo().getStartTime() * 1_000_000L;
                    long end = jvmStartOffsetNanos + info.getGcInfo().getEndTime() * 1_000_000L;
                    if (end < start) return;
                    if (end == start) end = start + info.getGcInfo().getDuration() * 1_000_000L;
                    GC_PAUSES.incrementAndGet();
                    GC_PAUSE_MICROS.addAndGet((end - start) / 1000L);
                    DETECTOR.gcPause(start, end);
                } catch (Throwable ignored) {
                    // diagnostics must never disturb the game
                }
            }, null, null);
        }
    }

    /** Concurrent collector phases do not stop the game; only pauses count. */
    static boolean isPause(String gcName) {
        String n = gcName.toLowerCase(Locale.ROOT);
        return !n.contains("concurrent") && !n.contains("cycles");
    }

    public static void frame(long endNanos, long frameNanos) {
        DETECTOR.frame(endNanos, frameNanos);
    }

    public static void logSummary() {
        LOG.info("FellesOptimizations stutter: {} spikes ({} GC, {} other), {} GC pauses", DETECTOR.spikes(), DETECTOR.gcSpikes(),
            DETECTOR.otherSpikes(), GC_PAUSES.get());
    }
}
