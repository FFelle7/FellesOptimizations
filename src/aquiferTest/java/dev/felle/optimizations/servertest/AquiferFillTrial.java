package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HexFormat;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Synchronous development GameTest. Run in an isolated server with fastDoFill enabled.
 * The server supplies the registries and structure manager. Only detached ProtoChunks
 * are filled. No surface building, terrain publication, chunk tickets or saves.
 */
public final class AquiferFillTrial {
    private static final int COUNT=16, SECTIONS=24;
    private static final ThreadMXBean CPU=(ThreadMXBean)ManagementFactory.getThreadMXBean();
    private static final HexFormat HEX=HexFormat.of();

    private static void require(boolean value,String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    private static final class Context {
        final long seed;
        final boolean absent;
        final PalettedContainerFactory containers;
        final LevelHeightAccessor height;
        final StructureManager structures;
        final RandomState random;
        final NoiseSettings settings;
        final MethodHandle create,fill;
        final long[] expectedHits=new long[COUNT], expectedMisses=new long[COUNT];
        boolean observed;

        Context(GameTestHelper helper,long seed,boolean absent) throws Exception {
            this.seed=seed;
            this.absent=absent;
            var level=helper.getLevel();
            require(level.getServer().isSameThread(),"Run on the GameTest server thread");
            structures=level.structureManager();
            var registries=level.registryAccess();
            var holder=registries.lookupOrThrow(Registries.NOISE_SETTINGS)
                    .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
            var biomes=registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                    .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
            var gen=new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(biomes),holder);
            random=RandomState.create(registries.lookupOrThrow(Registries.NOISE),seed,holder.value());
            containers=PalettedContainerFactory.create(registries);
            height=LevelHeightAccessor.create(gen.getMinY(),gen.getGenDepth());
            settings=holder.value().noiseSettings().clampToHeightAccessor(height);
            require(holder.value().materialRule().value()!=null && gen.getMinY()==-64 && gen.getGenDepth()==384,
                    "Expected the standard Overworld");
            var lookup=MethodHandles.privateLookupIn(NoiseBasedChunkGenerator.class,MethodHandles.lookup());
            create=lookup.findVirtual(NoiseBasedChunkGenerator.class,"createNoiseChunk",
                    MethodType.methodType(NoiseChunk.class,ChunkAccess.class,StructureManager.class,
                            Blender.class,RandomState.class,NoiseSettings.class)).bindTo(gen);
            fill=lookup.findVirtual(NoiseBasedChunkGenerator.class,"doFill",
                    MethodType.methodType(void.class,NoiseChunk.class,ChunkAccess.class)).bindTo(gen);
        }
    }

    // Sample all sixteen Z rows of the earlier four-column aquifer fixture,
    // cycling the X coordinate without inspecting the terrain or timing.
    private static ChunkPos position(int i) {
        return new ChunkPos(-26+(i&3),-12-i);
    }

    private static final class Batch implements AutoCloseable {
        final ProtoChunk[] chunks=new ProtoChunk[COUNT];
        final NoiseChunk[] owners=new NoiseChunk[COUNT];
        void prepare(Context c) throws Throwable {
            for (int i=0;i<COUNT;i++) {
                ProtoChunk chunk=chunks[i]=new ProtoChunk(position(i),UpgradeData.EMPTY,c.height,c.containers,null);
                NoiseChunk owner=owners[i]=(NoiseChunk)c.create.invokeExact((ChunkAccess)chunk,c.structures,
                        Blender.empty(),c.random,c.settings);
                require(chunk.getSections().length==SECTIONS,"Unexpected section count");
                if (owner.aquifer() instanceof AquiferTrialView view) {
                    require(!c.absent && view.fellesopt$rankHits()==0 && view.fellesopt$rankMisses()==0,
                            "Leaked or pre-used rank Mixin");
                } else require(c.absent,"Missing rank Mixin");
            }
        }
        public void close() {
            for (NoiseChunk n:owners) if (n!=null) n.close();
        }
    }

    private static void fill(Context c,Batch b,boolean tile) throws Throwable {
        for (int i=0;i<COUNT;i++) {
            NoiseChunk noise=b.owners[i];
            if (tile) ((AquiferTrialView)noise.aquifer()).fellesopt$rankTrial(true);
            c.fill.invokeExact(noise,(ChunkAccess)b.chunks[i]);
        }
    }

    private record Counts(long hits,long misses) {}
    private static Counts counts(Context c,Batch b,boolean tile) {
        long hits=0,misses=0;
        for (int i=0;i<COUNT;i++) {
            var aq=b.owners[i].aquifer();
            if (c.absent) {
                require(!(aq instanceof AquiferTrialView),"Rank Mixin on absent control");
                continue;
            }
            var view=(AquiferTrialView)aq;
            long h=view.fellesopt$rankHits(),m=view.fellesopt$rankMisses();
            require(h>=0 && m>=0 && (tile || (h==0 && m==0)),"Contaminated control or invalid counts");
            if (tile) {
                if (c.observed) require(h==c.expectedHits[i] && m==c.expectedMisses[i],"Changed per-owner coverage");
                c.expectedHits[i]=h;
                c.expectedMisses[i]=m;
            }
            hits+=h;
            misses+=m;
        }
        if (tile) {
            require(hits>0 && misses>0,"Expected both warm sites and cold fallback");
            c.observed=true;
        }
        return new Counts(hits,misses);
    }

    private static final class Oracle {
        final BlockState[][] states=new BlockState[COUNT][SECTIONS*4096];
        final long[][][] maps=new long[COUNT][Heightmap.Types.values().length][];
        final short[][][] post=new short[COUNT][SECTIONS][];
        int heightmaps,marks;
        String hash;

        private static EnumMap<Heightmap.Types,long[]> heights(ProtoChunk chunk) {
            var found=new EnumMap<Heightmap.Types,long[]>(Heightmap.Types.class);
            for (var entry:chunk.getHeightmaps()) {
                require(found.put(entry.getKey(),entry.getValue().getRawData())==null,"Duplicate heightmap");
            }
            require(found.containsKey(Heightmap.Types.OCEAN_FLOOR_WG) &&
                    found.containsKey(Heightmap.Types.WORLD_SURFACE_WG),"Missing generated heightmap");
            return found;
        }

        void capture(Context c,Batch b) throws Exception {
            MessageDigest blocks=MessageDigest.getInstance("SHA-256");
            MessageDigest heights=MessageDigest.getInstance("SHA-256");
            MessageDigest order=MessageDigest.getInstance("SHA-256");
            ByteBuffer section=ByteBuffer.allocate(4096*4);
            for (int i=0;i<COUNT;i++) {
                ProtoChunk chunk=b.chunks[i];
                byte[] key=ByteBuffer.allocate(12).putInt(i).putInt(-26+(i&3)).putInt(-12-i).array();
                blocks.update(key);
                heights.update(key);
                order.update(key);
                var sections=chunk.getSections();
                var pending=chunk.getPostProcessing();
                require(pending.length==SECTIONS,"Unexpected post-processing sections");
                for (int s=0;s<SECTIONS;s++) {
                    section.clear();
                    var source=sections[s];
                    for (int n=0;n<4096;n++) {
                        BlockState state=source.getBlockState(n&15,n>>>8,(n>>>4)&15);
                        states[i][s*4096+n]=state;
                        section.putInt(Block.getId(state));
                    }
                    blocks.update(section.array());
                    short[] sequence=pending[s]==null ? null : pending[s].toShortArray();
                    post[i][s]=sequence;
                    int count=sequence==null ? -1 : sequence.length;
                    var bytes=ByteBuffer.allocate(8+2*Math.max(count,0)).putInt(s).putInt(count);
                    if (sequence!=null) {
                        marks+=count;
                        for (short packed:sequence) bytes.putShort(packed);
                    }
                    order.update(bytes.array());
                }
                for (var entry:heights(chunk).entrySet()) {
                    int type=entry.getKey().ordinal();
                    long[] data=maps[i][type]=entry.getValue().clone();
                    var buffer=ByteBuffer.allocate(8+8*data.length).putInt(type).putInt(data.length);
                    for (long word:data) buffer.putLong(word);
                    heights.update(buffer.array());
                    heightmaps++;
                }
            }
            byte[] blocksHash=blocks.digest(), heightsHash=heights.digest(), orderHash=order.digest();
            var all=MessageDigest.getInstance("SHA-256");
            all.update(blocksHash);
            all.update(heightsHash);
            all.update(orderHash);
            hash=HEX.formatHex(all.digest());
            System.out.println("FILL_REFERENCE seed="+c.seed+" absent="+c.absent+" chunks="+COUNT+" hash="+hash+
                    " blocks="+(COUNT*SECTIONS*4096)+" heightmaps="+heightmaps+" marks="+marks+
                    " states="+HEX.formatHex(blocksHash)+" heights="+HEX.formatHex(heightsHash)+
                    " order="+HEX.formatHex(orderHash));
            require(marks>0,"No ordered fluid marks in fixture");
        }

        void validate(Batch b) {
            for (int i=0;i<COUNT;i++) {
                var chunk=b.chunks[i];
                var sections=chunk.getSections();
                var pending=chunk.getPostProcessing();
                require(sections.length==SECTIONS && pending.length==SECTIONS,"Section shape changed");
                for (int s=0;s<SECTIONS;s++) {
                    var actual=sections[s];
                    for (int n=0;n<4096;n++) {
                        if (states[i][s*4096+n]!=actual.getBlockState(n&15,n>>>8,(n>>>4)&15))
                            throw new AssertionError("Block mismatch "+position(i)+" section "+s+" offset "+n);
                    }
                    if (!Arrays.equals(post[i][s],pending[s]==null?null:pending[s].toShortArray()))
                        throw new AssertionError("Post-processing sequence mismatch "+position(i)+" section "+s);
                }
                var actual=heights(chunk);
                for (var type:Heightmap.Types.values()) {
                    if (!Arrays.equals(maps[i][type.ordinal()],actual.get(type)))
                        throw new AssertionError("Heightmap mismatch "+position(i)+" "+type);
                }
            }
        }
    }

    private static Oracle reference(Context c) throws Throwable {
        Oracle oracle=new Oracle();
        boolean prior=WorldgenOptimizations.isRuntimeEnabled();
        try (Batch b=new Batch()) {
            WorldgenOptimizations.setRuntimeEnabled(false);
            b.prepare(c);
            long before=WorldgenOptimizations.DO_FILL_CHUNKS.sum();
            fill(c,b,false);
            require(WorldgenOptimizations.DO_FILL_CHUNKS.sum()==before,"Reference entered fast fill");
            counts(c,b,false);
            oracle.capture(c,b);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(prior);
        }
        return oracle;
    }

    private static void window(Context c,Oracle truth,int slot,boolean tile) throws Throwable {
        try (Batch b=new Batch()) {
            b.prepare(c);
            require(WorldgenOptimizations.isRuntimeEnabled(),"Fast fill switched off");
            long tid=Thread.currentThread().threadId();
            long completed=WorldgenOptimizations.DO_FILL_CHUNKS.sum();
            long allocated=CPU.getThreadAllocatedBytes(tid);
            long cpu=CPU.getCurrentThreadCpuTime();
            long wall=System.nanoTime();
            fill(c,b,tile);
            wall=System.nanoTime()-wall;
            cpu=CPU.getCurrentThreadCpuTime()-cpu;
            allocated=CPU.getThreadAllocatedBytes(tid)-allocated;
            completed=WorldgenOptimizations.DO_FILL_CHUNKS.sum()-completed;
            require(completed==COUNT && wall>0 && cpu>=0 && allocated>=0,"Incomplete or overlapping fast fill");
            Counts activity=counts(c,b,tile);
            truth.validate(b);
            String arm=c.absent?"absent":tile?"tile":"direct";
            System.out.println("FILL_ROW "+c.seed+" "+slot+" "+arm+" "+COUNT+" "+truth.hash+" "+
                    (COUNT*SECTIONS*4096)+" "+truth.heightmaps+" "+truth.marks+" "+wall+" "+cpu+" "+
                    allocated+" "+activity.hits+" "+activity.misses+" "+completed);
        }
    }

    public static void run(GameTestHelper helper) throws Exception {
        long started=System.nanoTime();
        long seed=Long.getLong("fellesopt.aquiferTrialSeed",624003L);
        boolean absent=Boolean.getBoolean("fellesopt.rankAbsent");
        require(seed==624003L || seed==761991L,"Unreviewed aquifer fixture seed");
        require(CPU.isThreadAllocatedMemoryEnabled() && CPU.isCurrentThreadCpuTimeSupported() &&
                CPU.isThreadCpuTimeEnabled(),"Need Java thread meters");
        require(WorldgenOptimizations.fastDoFillEnabled(),"Enable fellesopt.fastDoFill for this GameTest");
        boolean initial=WorldgenOptimizations.isRuntimeEnabled();
        try {
            var c=new Context(helper,seed,absent);
            var truth=reference(c);
            WorldgenOptimizations.setRuntimeEnabled(true);
            System.out.println("FILL_FIELDS seed slot arm chunks hash blocks heightmaps marks elapsed_ns cpu_ns allocated_bytes hits misses fast_fills");
            for (int slot=-24;slot<40;slot++) {
                int phase=Math.floorMod(slot,4);
                boolean tile=(phase==1 || phase==2)^(seed==761991L)^((Math.floorDiv(slot,4)&1)!=0);
                window(c,truth,slot,tile && !absent);
            }
            require(c.observed!=absent,"Missing or unexpected treatment");
            System.out.println("FILL_TIME seed="+seed+" windows=64 warmup=24 elapsed_ns="+(System.nanoTime()-started));
        } catch (Exception | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Noise generator invocation failed",failure);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(initial);
        }
    }
}
