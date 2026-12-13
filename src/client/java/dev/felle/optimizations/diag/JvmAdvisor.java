package dev.felle.optimizations.diag;

import dev.felle.optimizations.core.LunarEnv;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Looks at the running JVM and prints suggestions. It never changes anything. */
public final class JvmAdvisor {
    private JvmAdvisor() {}

    public record Env(long maxHeapBytes, List<String> gcNames, List<String> jvmArgs, int javaFeature, int cpus, boolean lunar) {}

    public static Env current() {
        List<String> gcs = new ArrayList<>();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) gcs.add(b.getName());
        return new Env(Runtime.getRuntime().maxMemory(), gcs, ManagementFactory.getRuntimeMXBean().getInputArguments(),
            Runtime.version().feature(), Runtime.getRuntime().availableProcessors(), LunarEnv.onLunar());
    }

    public static List<String> advise(Env env) {
        List<String> out = new ArrayList<>();
        double heapGb = env.maxHeapBytes() / (1024.0 * 1024 * 1024);
        String where = env.lunar() ? "Lunar's launcher settings (Settings > Allocated memory)" : "your launcher's JVM arguments (-Xmx)";
        if (heapGb < 2.5) {
            out.add(String.format(Locale.ROOT, "Max heap is %.1f GB. 3-4 GB is a good amount for 26.3; raise it in %s.", heapGb, where));
        } else if (heapGb > 10) {
            out.add(String.format(Locale.ROOT, "Max heap is %.1f GB. More than about 8 GB rarely helps and can make GC pauses longer; consider 4-6 GB in %s.", heapGb, where));
        }
        String gcs = String.join(",", env.gcNames()).toLowerCase(Locale.ROOT);
        boolean g1 = gcs.contains("g1");
        boolean zgc = gcs.contains("zgc");
        boolean shenandoah = gcs.contains("shenandoah");
        if (!g1 && !zgc && !shenandoah) {
            out.add("The game is not using G1 or ZGC (" + String.join(", ", env.gcNames()) + "). G1 (-XX:+UseG1GC) or ZGC (-XX:+UseZGC) keeps frame times smoother.");
        }
        if (zgc && heapGb < 4) {
            out.add("ZGC works best with at least 4 GB of heap; with less, G1 is usually smoother.");
        }
        boolean hasXms = false;
        for (String a : env.jvmArgs()) if (a.startsWith("-Xms")) hasXms = true;
        if (!hasXms && heapGb >= 2.5 && !env.lunar()) {
            out.add("Setting -Xms to the same value as -Xmx avoids heap resizing pauses during play.");
        }
        if (env.cpus() <= 4) {
            out.add("Only " + env.cpus() + " CPU threads are available; keep Sodium's chunk update threads at their default.");
        }
        if (env.javaFeature() < 25) {
            out.add("Running on Java " + env.javaFeature() + "; Minecraft 26.3 expects Java 25 or newer.");
        }
        return out;
    }
}
