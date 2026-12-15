package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.LongAdder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;

/** Disposable TCP servers only. No channel, player, chunk or payload escapes the event loop. */
public final class WireCensus implements ModInitializer {
    public static final String MODE = System.getProperty("fellesopt.wireLab", "off");
    public static final boolean VIEW = MODE.equals("view") && !FabricLoader.getInstance().isModLoaded("krypton");
    private static final ThreadMXBean BEAN = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    public static long cpu() { return BEAN.getCurrentThreadCpuTime(); }
    public static long allocated() { return BEAN.getCurrentThreadAllocatedBytes(); }
    public static final Bucket CHUNK = new Bucket(), OTHER = new Bucket(), DEFLATE = new Bucket(),
        SMALL = new Bucket(), DIRECT = new Bucket();

    @Override public void onInitialize() {
        if (!BEAN.isThreadCpuTimeEnabled() || !BEAN.isThreadAllocatedMemoryEnabled()) {
            throw new IllegalStateException("Lab requires thread CPU and allocation counters");
        }
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            CHUNK.publish("chunk");
            OTHER.publish("other");
            DEFLATE.publish("deflate");
            DIRECT.publish("view");
            SMALL.publish("pass");
        });
    }

    public static final class Bucket {
        private final LongAdder calls = new LongAdder(), bytes = new LongAdder(), wire = new LongAdder(),
            elapsed = new LongAdder(), compute = new LongAdder(), allocated = new LongAdder(), offLoop = new LongAdder();
        public void add(long t, long c, long a, int in, int out, boolean owner) {
            long end = System.nanoTime(), cpuTime = cpu(), alloc = allocated();
            calls.increment();
            bytes.add(in);
            wire.add(out);
            elapsed.add(end-t);
            compute.add(cpuTime-c);
            allocated.add(alloc-a);
            if (!owner) offLoop.increment();
        }
        private void publish(String stage) {
            System.out.printf("WIRE_CENSUS %s calls=%d input=%d output=%d wallNs=%d cpuNs=%d allocated=%d offLoop=%d%n",
                stage, calls.sum(), bytes.sum(), wire.sum(), elapsed.sum(), compute.sum(), allocated.sum(), offLoop.sum());
        }
    }
}
