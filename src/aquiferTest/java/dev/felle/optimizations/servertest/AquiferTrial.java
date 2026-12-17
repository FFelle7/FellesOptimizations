package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;

/**
 * Single-threaded 26.3 GameTest fixture. The loader has completed startup.
 * All aquifers belong to these detached NoiseChunks. No live level is accessed.
 * Each window times complete computeSubstance calls and schedule reads on cold
 * owners. Density sampling, owner setup, checking and printing stay outside.
 */
public final class AquiferTrial {
    private static final boolean ABSENT=Boolean.getBoolean("fellesopt.rankAbsent");
    private static final AquiferTrialView ABSENT_VIEW=new AquiferTrialView() {
        public void fellesopt$rankTrial(boolean active) { throw new AssertionError("Unexpected activation"); }
        public long fellesopt$rankHits() { return 0; }
        public long fellesopt$rankMisses() { return 0; }
    };
    private static final int CAP=16*384*16;
    private static final ThreadMXBean CPU=(ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static final com.sun.management.OperatingSystemMXBean OS=
            (com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();

    // Frozen stock rows from fluid-r3imw_e5. Combined, states, schedule, locations, probes.
    private static final String[] STOCK_624003={
        "ca89b600520791068ac252716df3a6698cf899f61e57c16607d5391da363e79b",
        "81abfe805110c32638750f9de27034824fcf220b7a08d44d5b1dddd165bf1830",
        "265b654997d0e9a80088185de9f8cab24f1b93e6477577959c354727116abea9",
        "6032d119c9e3be2c27d2e89ac0263fdf6c5b0c391b36e562afc5a4916f085882",
        "d91240c2a7a258ccc9dfe22396f26580c1b1a09792a129d48a6ce9b112c44c04"
    };
    private static final String[] STOCK_761991={
        "100c3d98edab420efc53bbc922d66a921416099d20eed277e4ab41b0293a7b10",
        "1f6d743ccd53f55f10d69ee1d7b19f389f43a9af33b6b12d60c7438b9a3d8154",
        "2ce9eb332093a5d8ba47d5f86ef7f13461917b70351a3fb4f59998d95ec57aec",
        "a3896ab74d0b65419e6b8b1ae5ddb911a0fadcf23092d4d057cb2536b0f352b0",
        "82ac0b9af26c638f89d85aa6ec054d347299f52321db22924ff00478a43ad4f9"
    };

    private static void require(boolean ok,String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static long gcMillis() {
        long sum=0;
        for (var collector:ManagementFactory.getGarbageCollectorMXBeans()) {
            long ms=collector.getCollectionTime();
            if (ms>=0) sum+=ms;
        }
        return sum;
    }

    // One bounded pre-measurement wait for background startup and JIT work.
    // No resampling, discarding windows or changing the counterbalanced order.
    private static void settle() throws InterruptedException {
        for (int attempt=1;attempt<=6;attempt++) {
            long cpu=OS.getProcessCpuTime(), start=System.nanoTime();
            Thread.sleep(40);
            long wall=System.nanoTime()-start, busy=OS.getProcessCpuTime()-cpu;
            if (cpu<0 || busy<0 || busy*2<=wall || attempt==6) {
                System.out.println("AQUIFER_SETTLE attempts="+attempt+" wall_ns="+wall+" process_cpu_ns="+busy);
                return;
            }
        }
    }

    private static Field field(Object owner,String name) throws Exception {
        Field f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private record World(NoiseGeneratorSettings settings,RandomState state,Aquifer.FluidPicker picker) {}

    // The full density result remains live for the same lifetime as in FastDoFill.
    // Every measured batch has fresh aquifers and completely empty site/status caches.
    private static final class Live implements AutoCloseable {
        final NoiseChunk noise;
        final DensityVolume volume;
        final ScopedDensityBuffer density;
        final Aquifer aq;
        final long[] sites;
        final int skip;
        final AquiferTrialView view;
        final long switchBytes, switchNanos;
        Live(World world,int x,int z,boolean active) throws Exception {
            volume=new DensityVolume(16,384,16,x,-64,z);
            noise=new NoiseChunk(world.state,Beardifier.EMPTY,world.settings,world.picker,Blender.empty(),volume);
            density=noise.cachingSamplers().get(world.settings.noiseRouter().finalDensity()).sampleVolume(volume);
            aq=noise.aquifer();
            require((aq instanceof AquiferTrialView)!=ABSENT,"Unexpected test aquifer Mixin state");
            view=ABSENT ? ABSENT_VIEW : (AquiferTrialView)aq;
            unmodified();
            skip=field(aq,"skipSamplingAboveY").getInt(aq);
            sites=(long[])field(aq,"aquiferLocationCache").get(aq);
            require(density.size()==CAP && sites.length>0,"Invalid owner");
            for (long p:sites) require(p==Long.MAX_VALUE,"Reused site");
            for (Object status:(Object[])field(aq,"aquiferCache").get(aq)) require(status==null,"Reused status");
            long id=Thread.currentThread().threadId();
            long before=CPU.getThreadAllocatedBytes(id), start=System.nanoTime();
            if (active) view.fellesopt$rankTrial(true);
            switchNanos=System.nanoTime()-start;
            switchBytes=CPU.getThreadAllocatedBytes(id)-before;
            unmodified();
        }
        void unmodified() {
            require(view.fellesopt$rankHits()==0 && view.fellesopt$rankMisses()==0,
                    "Unexpected ranking on a new or disabled owner");
        }
        public void close() {
            density.close();
            noise.close();
        }
    }

    private static final class Census {
        long solid,sky,lava,calls,ties,cutoff,stationary,signals,marks;
        long queries() { return calls-lava; }
    }
    private record Calls(int x,int z,int[] cells,float[] values) {}
    private record Result(BlockState[] blocks,boolean[] flags,long[] sites) {
        Result(int size,long[] sites) { this(new BlockState[size],new boolean[size],sites); }
    }
    private record Chunk(Calls main,Result truth,Calls stress,Result stationary,int skip) {}

    // This is the entire timed path, including cold site creation, fluid pressure
    // and scheduling decisions. Collecting the raw outputs is identical in each arm.
    private static void evaluate(Aquifer aquifer,Calls input,Result result) {
        for (int i=0;i<input.cells.length;i++) {
            int cell=input.cells[i];
            result.blocks[i]=aquifer.computeSubstance(input.x+(cell&15),(cell>>>8)-64,
                    input.z+((cell>>>4)&15),input.values[i]);
            result.flags[i]=aquifer.shouldScheduleFluidUpdate();
        }
    }

    private static void compare(Result expected,Result actual,int index) {
        require(expected.blocks.length==actual.blocks.length,"Wrong result size");
        for (int j=0;j<expected.blocks.length;j++) {
            if (actual.blocks[j]!=expected.blocks[j] || actual.flags[j]!=expected.flags[j])
                throw new AssertionError("Block identity or schedule changed in chunk "+index+" at call "+j);
        }
        int site=Arrays.mismatch(expected.sites,actual.sites);
        if (site>=0) throw new AssertionError("Location changed in chunk "+index+" at site "+site);
    }

    // Gather actual non-solid positions below the skip plane, including early lava
    // exits. No filtering by the search result, pair distance or predicted savings.
    private static Calls select(Live live,int x,int z,Census stats) {
        int[] cells=new int[CAP];
        float[] values=new float[CAP];
        int n=0;
        for (int h=383;h>=0;--h) for (int dz=0;dz<16;dz++) for (int dx=0;dx<16;dx++) {
            float v=live.density.get(live.volume.indexUnchecked(dx,h,dz));
            require(Float.isFinite(v),"Invalid density");
            if (v>0) { stats.solid++; continue; }
            if (h-64>live.skip) { stats.sky++; continue; }
            cells[n]=(h<<8)|(dz<<4)|dx;
            values[n++]=v;
        }
        stats.calls+=n;
        return new Calls(x,z,Arrays.copyOf(cells,n),Arrays.copyOf(values,n));
    }

    // Independent tie census and untimed probe selection. Exercise cold then
    // repeated queries, positive resets, both signs of zero and pressure changes
    // at the exact same coordinate. Include both sides of horizontal grid seams.
    private static Calls probes(World world,Live owner,Calls main,Census stats) throws Exception {
        Aquifer aq=owner.aq;
        int mx=field(aq,"minGridX").getInt(aq), my=field(aq,"minGridY").getInt(aq);
        int mz=field(aq,"minGridZ").getInt(aq), width=field(aq,"gridSizeX").getInt(aq);
        int plane=width*field(aq,"gridSizeZ").getInt(aq);
        int[] distances=new int[12], used=new int[5];
        int[] chosen=new int[80];
        int n=0;
        for (int i=0;i<main.cells.length;i++) {
            int cell=main.cells[i];
            int x=main.x+(cell&15), y=(cell>>>8)-64, z=main.z+((cell>>>4)&15);
            if (world.picker.computeFluid(x,y,z).at(y).is(Blocks.LAVA)) {
                stats.lava++;
                continue;
            }
            int gx=Math.floorDiv(x-5,16)-mx, gy=Math.floorDiv(y+1,12)-my, gz=Math.floorDiv(z-5,16)-mz;
            int j=0;
            for (int u=gx;u<=gx+1;u++) for (int v=gy-1;v<=gy+1;v++) for (int w=gz;w<=gz+1;w++) {
                long p=owner.sites[u+v*plane+w*width];
                require(p!=Long.MAX_VALUE,"Unresolved reference site");
                int dx=x-BlockPos.getX(p),dy=y-BlockPos.getY(p),dz=z-BlockPos.getZ(p);
                distances[j++]=dx*dx+dy*dy+dz*dz;
            }
            Arrays.sort(distances);
            for (int k=0;k<4;k++) if (distances[k]==distances[k+1]) stats.ties++;
            if (distances[3]==distances[4]) stats.cutoff++;
            int group=distances[0]==distances[1]?0:distances[3]==distances[4]?1:
                    Math.floorMod(y+1,12)==0?2:((x&15)==4 || (x&15)==5 || (z&15)==4 || (z&15)==5)?3:4;
            if (used[group]++<16) chosen[n++]=i;
        }
        float[] sweep={1.0f,-0.0f,0.0f,-0.00001f,-0.03125f,-0.125f,-0.5f,-1.0f};
        int[] cells=new int[n*(sweep.length+3)];
        float[] values=new float[cells.length];
        int p=0;
        for (int k=0;k<n;k++) {
            int index=chosen[k];
            Arrays.fill(cells,p,p+sweep.length+3,main.cells[index]);
            values[p++]=main.values[index];
            values[p++]=main.values[index];
            for (float v:sweep) values[p++]=v;
            values[p++]=main.values[index];
        }
        stats.stationary+=p;
        return new Calls(main.x,main.z,cells,values);
    }

    private static int id(BlockState state) {
        if (state==null) return -1;
        int id=Block.getId(state);
        require(id>=0 && Block.stateById(id)==state,"Noncanonical block state");
        return id;
    }

    private static final class Fingerprint {
        final MessageDigest states,schedule,locations,probes;
        Fingerprint() throws Exception {
            states=sha(); schedule=sha(); locations=sha(); probes=sha();
        }
        static MessageDigest sha() throws Exception { return MessageDigest.getInstance("SHA-256"); }
        static void sites(MessageDigest h,long[] words) {
            var data=ByteBuffer.allocate(4+8*words.length).putInt(words.length);
            for (long word:words) data.putLong(word);
            h.update(data.array());
        }
        void add(World world,Calls q,Result r,boolean probe,Census stats) {
            var values=ByteBuffer.allocate(12+12*q.cells.length).putInt(q.x).putInt(q.z).putInt(q.cells.length);
            byte[] flags=new byte[q.cells.length];
            for (int i=0;i<q.cells.length;i++) {
                values.putInt(q.cells[i]).putInt(Float.floatToRawIntBits(q.values[i])).putInt(id(r.blocks[i]));
                BlockState state=r.blocks[i]==null?world.settings.defaultBlock():r.blocks[i];
                boolean mark=r.flags[i] && !state.isAir() && !state.getFluidState().isEmpty();
                flags[i]=(byte)((r.flags[i]?1:0)|(mark?2:0));
                if (!probe && r.flags[i]) stats.signals++;
                if (!probe && mark) stats.marks++;
            }
            (probe?probes:states).update(values.array());
            (probe?probes:schedule).update(flags);
            sites(probe?probes:locations,r.sites);
        }
        String[] finish() throws Exception {
            String[] hashes=new String[5];
            var combined=sha();
            int i=1;
            for (var h:new MessageDigest[]{states,schedule,locations,probes}) {
                byte[] result=h.digest();
                combined.update(result);
                hashes[i++]=HexFormat.of().formatHex(result);
            }
            hashes[0]=HexFormat.of().formatHex(combined.digest());
            return hashes;
        }
    }

    private static Chunk capture(World world,int i,Census stats,Fingerprint fingerprints) throws Exception {
        int x=(-26+i%4)*16, z=(-12-i/4)*16;
        Calls calls,stress;
        Result reference;
        int skip;
        try (Live owner=new Live(world,x,z,false)) {
            skip=owner.skip;
            calls=select(owner,x,z,stats);
            reference=new Result(calls.cells.length,owner.sites);
            evaluate(owner.aq,calls,reference);
            owner.unmodified();
            stress=probes(world,owner,calls,stats);
            fingerprints.add(world,calls,reference,false,stats);
        }
        try (Live owner=new Live(world,x,z,false)) {
            Result stationary=new Result(stress.cells.length,owner.sites);
            evaluate(owner.aq,stress,stationary);
            owner.unmodified();
            fingerprints.add(world,stress,stationary,true,stats);
            return new Chunk(calls,reference,stress,stationary,skip);
        }
    }

    private static void stationary(World world,Chunk[] chunks,boolean active) throws Exception {
        long h=0,m=0,expected=0;
        for (int i=0;i<chunks.length;i++) {
            var c=chunks[i];
            try (Live owner=new Live(world,c.main.x,c.main.z,active)) {
                var test=new Result(c.stress.cells.length,owner.sites);
                evaluate(owner.aq,c.stress,test);
                compare(c.stationary,test,i);
                h+=owner.view.fellesopt$rankHits();
                m+=owner.view.fellesopt$rankMisses();
                for (float v:c.stress.values) if (v<=0) expected++;
                if (!active) owner.unmodified();
            }
        }
        require(active ? h>0 && m>0 && h+m==expected : h==0 && m==0,
                "Unexpected stationary admissions "+h+" "+m+" of "+expected);
        System.out.println("AQUIFER_STRESS active="+active+" queries="+expected+" hits="+h+" misses="+m);
    }

    // Keep an enabled owner live while evaluating an untouched owner on the
    // same input. A global switch or a shared ranking counter must fail.
    private static void isolation(World world,Chunk c) throws Exception {
        var q=c.main;
        try (Live control=new Live(world,q.x,q.z,false); Live tile=new Live(world,q.x,q.z,true)) {
            require(control.sites!=tile.sites,"Shared location array");
            var expected=new Result(q.cells.length,control.sites);
            var candidate=new Result(q.cells.length,tile.sites);
            evaluate(control.aq,q,expected);
            control.unmodified();
            tile.unmodified();
            evaluate(tile.aq,q,candidate);
            control.unmodified();
            require(tile.view.fellesopt$rankHits()>0 && tile.view.fellesopt$rankMisses()>0,
                    "Isolated candidate not exercised");
            compare(c.truth,expected,-1);
            compare(c.truth,candidate,-1);
        }
    }

    private static void window(World world,Chunk[] data,long seed,int slot,String label,int repeats,
                               Census stats,String hashes) throws Exception {
        boolean active=label.equals("tile");
        long thread=Thread.currentThread().threadId();
        long gc=gcMillis(), process=OS.getProcessCpuTime(), worker=CPU.getCurrentThreadCpuTime(), startWall=System.nanoTime();
        long elapsed=0,cpu=0,bytes=0,h=0,m=0,switchNanos=0,switchBytes=0;
        for (int pass=0;pass<repeats;pass++) for (int start=0;start<data.length;start+=8) {
            Live[] owners=new Live[8];
            Result[] results=new Result[8];
            try {
                for (int j=0;j<8;j++) {
                    Chunk c=data[start+j];
                    Calls q=c.main;
                    Live owner=owners[j]=new Live(world,q.x,q.z,active);
                    switchNanos+=owner.switchNanos;
                    switchBytes+=owner.switchBytes;
                    require(c.skip==owner.skip && owner.sites!=c.truth.sites,"Unexpected owner or skip plane");
                    results[j]=new Result(q.cells.length,owner.sites);
                    for (int k=0;k<q.cells.length;k++) {
                        int cell=q.cells[k];
                        float v=owner.density.get(owner.volume.indexUnchecked(cell&15,cell>>>8,(cell>>>4)&15));
                        require(Float.floatToRawIntBits(v)==Float.floatToRawIntBits(q.values[k]),"Changed density");
                    }
                }
                long b=CPU.getThreadAllocatedBytes(thread), c=CPU.getCurrentThreadCpuTime(), t=System.nanoTime();
                for (int j=0;j<8;j++) evaluate(owners[j].aq,data[start+j].main,results[j]);
                elapsed+=System.nanoTime()-t;
                cpu+=CPU.getCurrentThreadCpuTime()-c;
                bytes+=CPU.getThreadAllocatedBytes(thread)-b;
                for (int j=0;j<8;j++) {
                    compare(data[start+j].truth,results[j],start+j);
                    h+=owners[j].view.fellesopt$rankHits();
                    m+=owners[j].view.fellesopt$rankMisses();
                    if (!active) owners[j].unmodified();
                }
            } finally {
                for (Live owner:owners) if (owner!=null) owner.close();
            }
        }
        long total=System.nanoTime()-startWall;
        worker=CPU.getCurrentThreadCpuTime()-worker;
        process=OS.getProcessCpuTime()-process;
        gc=gcMillis()-gc;
        System.out.println("AQUIFER_WINDOW seed="+seed+" slot="+slot+" wall_with_setup_ns="+total+
                " process_with_setup_ns="+process+" worker_with_setup_ns="+worker+" gc_with_setup_ms="+gc+
                " rank_setup_ns="+switchNanos+" rank_setup_bytes="+switchBytes);
        require(active ? h>0 && m>0 && h+m==stats.queries()*repeats : h==0 && m==0,
                "Unexpected admission counts "+h+" "+m+" for "+(stats.queries()*repeats));
        require(elapsed>0 && cpu>=0 && bytes>=0,"Invalid timers");
        report(seed,slot,label,data.length,stats,repeats,hashes,elapsed,cpu,bytes,h,m);
    }

    private static void report(long seed,int slot,String label,int chunks,Census stats,int repeats,
                               String hashes,long wall,long cpu,long bytes,long hits,long misses) {
        System.out.println("FLUID "+seed+" "+slot+" "+label+" "+chunks+" "+stats.calls+" "+
                stats.queries()+" "+repeats+" "+hashes+" "+wall+" "+cpu+" "+bytes+" "+hits+" "+misses);
    }

    public static void run() throws Exception {
        int size=64;
        long seed=Long.getLong("fellesopt.aquiferTrialSeed",624003L);
        require(seed==624003L || seed==761991L,"Use a seed with a pinned vanilla result");
        boolean reverse=seed==761991L;
        require(Runtime.version().feature()==25 && CPU.isThreadAllocatedMemoryEnabled() &&
                CPU.isCurrentThreadCpuTimeSupported() && CPU.isThreadCpuTimeEnabled(),"Need Java 25 thread meters");
        var lookup=VanillaRegistries.createWorldLookup();
        var settings=lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        var random=RandomState.create(lookup.lookupOrThrow(Registries.NOISE),seed,settings);
        var factory=NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker",NoiseGeneratorSettings.class);
        factory.setAccessible(true);
        var world=new World(settings,random,(Aquifer.FluidPicker)factory.invoke(null,settings));
        Census stats=new Census();
        var fingerprints=new Fingerprint();
        Chunk[] chunks=new Chunk[size];
        for (int i=0;i<size;i++) chunks[i]=capture(world,i,stats,fingerprints);
        require(stats.solid+stats.sky+stats.calls==(long)size*CAP && stats.queries()>0 && stats.ties>0 &&
                stats.cutoff>0 && stats.stationary>0,"Invalid fixture");
        String[] hashes=fingerprints.finish();
        String digest=String.join(" ",hashes);
        System.out.println("FIXTURE "+seed+" chunks="+size+" cells="+((long)size*CAP)+" solid="+stats.solid+
                " sky="+stats.sky+" lava="+stats.lava+" calls="+stats.calls+" queries="+stats.queries()+
                " ties="+stats.ties+" cutoffTies="+stats.cutoff+" stationary="+stats.stationary+
                " scheduleRequests="+stats.signals+" effectiveMarks="+stats.marks+" hash="+hashes[0]);
        System.out.println("FIELDS seed slot arm chunks calls queries repeats hash states schedule locations probes elapsed_ns cpu_ns allocated_bytes hits misses");
        String[] wanted=reverse?STOCK_761991:STOCK_624003;
        if (!Arrays.equals(wanted,hashes)) {
            System.out.println("AQUIFER_OBSERVED "+seed+" "+digest);
            throw new AssertionError("Owner fixture differs from frozen vanilla, hash index "+Arrays.mismatch(wanted,hashes));
        }
        require(stats.stationary==56320 &&
                (reverse ? stats.calls==621520 && stats.lava==79 && stats.ties==37739 && stats.cutoff==11484 &&
                        stats.signals==27635 && stats.marks==4736
                        : stats.calls==585562 && stats.lava==1143 && stats.ties==35467 && stats.cutoff==10943 &&
                        stats.signals==48386 && stats.marks==258),"Unmatched vanilla census");
        Chunk busiest=chunks[0];
        for (Chunk c:chunks) if (c.main.cells.length>busiest.main.cells.length) busiest=c;
        System.out.println("AQUIFER_HOOK present="+!ABSENT);
        if (!ABSENT) isolation(world,busiest);
        stationary(world,chunks,false);
        if (!ABSENT) stationary(world,chunks,true);
        for (int slot=-4;slot<16;slot++) {
            if (slot==0) settle();
            int phase=Math.floorMod(slot,4);
            boolean candidate=(phase==1 || phase==2)^reverse^((Math.floorDiv(slot,4)&1)!=0);
            window(world,chunks,seed,slot,ABSENT?"absent":candidate?"tile":"direct",1,stats,digest);
        }
    }
}
