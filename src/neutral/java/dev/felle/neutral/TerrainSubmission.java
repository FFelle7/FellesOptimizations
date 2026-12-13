package dev.felle.neutral;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuFence;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.SectionPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Development-only witness for the two elevated panels. No client world reads on compiler workers. */
public final class TerrainSubmission {
    public interface Carrier {
        Stamp neutral$stamp();
        void neutral$stamp(Stamp stamp);
    }

    public record Stamp(int trip, int x, long serial, long start, long end) {}
    private record Callback(Stamp stamp, String layer, boolean index, long time) {}
    private record Batch(long start, long submitted, GpuFence fence, Callback[] callbacks) {}
    private static final Logger LOG=LoggerFactory.getLogger("FellesTerrainSubmission");
    private static final AtomicLong SERIAL=new AtomicLong();
    private static final ArrayList<Callback> CURRENT=new ArrayList<>(16);
    private static final ArrayDeque<Batch> PENDING=new ArrayDeque<>(8);
    private static volatile int trip;
    private static long started;
    private static int lost;
    private static boolean closed;
    private TerrainSubmission() {}

    public static void arm(int next) {
        if (!TerrainWitness.ENABLED || !Boolean.getBoolean("fellesopt.neutralSections")) return;
        if (FabricLoader.getInstance().isModLoaded("sodium")) {
            LOG.info("WITNESS_UPLOAD unavailable=Sodium");
            return;
        }
        trip=next;
    }

    public static int target(SectionPos pos) {
        int n=trip;
        return n>0 && n<=3 && pos.x()==(n==2?128:64) && pos.y()==18 && pos.z()==64 ? n : 0;
    }

    public static void completed(Carrier result,int n,int x,long start,long end) {
        result.neutral$stamp(new Stamp(n,x,SERIAL.incrementAndGet(),start,end));
    }

    public static void beginBatch() {
        if (trip==0) return;
        RenderSystem.assertOnRenderThread();
        lost+=CURRENT.size();
        CURRENT.clear();
        started=System.nanoTime();
    }

    public static void upload(Carrier mesh, ChunkSectionLayer layer, boolean index) {
        Stamp selected=mesh.neutral$stamp();
        if (selected==null) return;
        RenderSystem.assertOnRenderThread();
        if (selected.trip()!=trip || CURRENT.size()>=16 || started==0) {
            lost++;
            return;
        }
        CURRENT.add(new Callback(selected,layer.name(),index,System.nanoTime()));
    }

    public static void endBatch() {
        if (started==0) return;
        RenderSystem.assertOnRenderThread();
        long start=started;
        started=0;
        if (CURRENT.isEmpty()) return;
        if (PENDING.size()==8) {
            lost+=CURRENT.size();
            CURRENT.clear();
            return;
        }
        Callback[] callbacks=CURRENT.toArray(Callback[]::new);
        CURRENT.clear();
        GpuFence fence=RenderSystem.getDevice().createCommandEncoder().createFence();
        boolean stored=false;
        try {
            PENDING.addLast(new Batch(start,System.nanoTime(),fence,callbacks));
            stored=true;
        } finally {
            if (!stored) fence.close();
        }
    }

    public static void poll() {
        if (PENDING.isEmpty()) return;
        RenderSystem.assertOnRenderThread();
        while (!PENDING.isEmpty()) {
            Batch b=PENDING.getFirst();
            if (!b.fence.awaitCompletion(0L)) return;
            long observed=System.nanoTime();
            PENDING.removeFirst();
            b.fence.close();
            for (Callback cb:b.callbacks) {
                Stamp s=cb.stamp;
                LOG.info("WITNESS_UPLOAD trip={} x={} serial={} layer={} index={} compileStart={} compileEnd={} batchStart={} callback={} submitted={} fenceObserved={}",
                    s.trip,s.x,s.serial,cb.layer,cb.index,s.start,s.end,b.start,cb.time,b.submitted,observed);
            }
        }
    }

    public static void close() {
        if (closed) return;
        closed=true;
        trip=0;
        RenderSystem.assertOnRenderThread();
        lost+=CURRENT.size();
        CURRENT.clear();
        while (!PENDING.isEmpty()) {
            Batch b=PENDING.removeFirst();
            lost+=b.callbacks.length;
            b.fence.close();
        }
        LOG.info("WITNESS_UPLOAD_END compiled={} unmatchedCallbacks={} pending={}",SERIAL.get(),lost,PENDING.size());
    }
}
