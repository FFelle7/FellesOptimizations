package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import dev.felle.optimizations.sim.SharedChunkSections;
import dev.felle.optimizations.sim.TrackedBitStorage;
import dev.felle.optimizations.sim.worldgen.FastPaletteCount;
import dev.felle.optimizations.sim.worldgen.FourBitStorage;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/**
 * One arm per isolated GameTest JVM. Use -Dfellesopt.fastPaletteCount=true
 * -Dfellesopt.sharedChunkSections=true in both. First run with fourBitWords=false
 * and -Dfellesopt.benchFourBitPack=record. For all subsequent launches replace
 * record with the pin column. Never toggle the production optimization in-process.
 * Measures pack() on independent copies of generated block palettes only, without
 * NBT, compression, disk I/O, packet encoding, biome packing or terrain rendering.
 */
final class PalettePackTiming {
    private static final int SWEEPS = 256, WARMUP = 8, WINDOWS = 12;
    private static volatile Object sink;
    private final String expected;
    private final boolean enabled = WorldgenOptimizations.FOUR_BIT_REQUESTED;
    private final List<PalettedContainer<BlockState>> blocks = new ArrayList<>(96);

    PalettePackTiming(String expected) {
        this.expected = expected;
        require((!enabled && expected.equals("record")) || expected.matches("[0-9a-f]{64}"),
            "Provide the control SHA-256 pin. Only the disabled arm can record.");
        require(SharedChunkSections.isActive() && WorldgenOptimizations.fastPaletteCountEnabled(),
            "Both S1 and WG-7 must be enabled");
        require(!Boolean.getBoolean(ChunkPacketWorkload.PROPERTY) && !Boolean.getBoolean(ChunkPacketWorkload.SECTION_PROPERTY),
            "Use a separate JVM for packet benchmarks");
    }

    void add(ChunkPos pos, LevelChunkSection[] sections) {
        require(pos.x() == 48 + blocks.size() / 24 && pos.z() == 48 && sections.length == 24,
            "Unexpected surface fixture");
        for (LevelChunkSection section : sections) blocks.add(section.getStates().copy());
    }

    private record Audit(String pin, int linear, int sparse, int admittedShape, int proofable, int proven) {}

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    /** Thread-local evidence outside measurement. No reliance on process-wide save counts. */
    private Audit audit(Strategy<BlockState> strategy) throws Exception {
        require(blocks.size() == 96 && WorldgenOptimizations.isRuntimeEnabled(), "Missing fixture or inactive WG-7");
        var remap = (int[]) FourBitWordParity.scratch("FELLESOPT_REMAP");
        var out = (int[]) FourBitWordParity.scratch("FELLESOPT_BUF_4096");
        long[] words = enabled ? (long[]) FourBitWordParity.scratch("FELLESOPT_PACK_WORDS") : null;
        require(remap.length == 513 && remap[512] == 0 && out.length == 4096, "Unexpected WG-7 scratch");
        int[] oldRemap = remap.clone(), oldOut = out.clone();
        long[] oldWords = enabled ? words.clone() : null;
        int linear = 0, sparse = 0, admitted = 0, proofable = 0, proven = 0;
        var digest = MessageDigest.getInstance("SHA-256");
        try (var hash = new DataOutputStream(new BufferedOutputStream(
                new DigestOutputStream(OutputStream.nullOutputStream(), digest)))) {
            hash.writeUTF("26.3 seed=624003 overworld reference surface x=48..51 z=48 sections=24");
            for (int index = 0; index < blocks.size(); index++) {
                var section = blocks.get(index);
                var data = FastPaletteCount.readData(section);
                require(data != null, "Section data unavailable");
                var storage = (BitStorage) field(data, "storage");
                var palette = (Palette<?>) field(data, "palette");
                int n = palette.getSize();
                require(storage.getSize() == 4096 && n > 0, "Unexpected block section");
                boolean simple = storage.getClass() == SimpleBitStorage.class;
                if (simple) {
                    require(storage instanceof TrackedBitStorage tracked && !tracked.fellesopt$rawExposed(),
                        "Untracked or aliased storage");
                    require((storage instanceof FourBitStorage) == enabled, "Wrong storage mixin arm");
                }
                boolean four = simple && storage.getBits() == 4 && n <= 16
                    && palette.getClass().getName().equals("net.minecraft.world.level.chunk.LinearPalette");
                hash.writeInt(index);
                hash.writeUTF(storage.getClass().getName());
                hash.writeUTF(palette.getClass().getName());
                hash.writeInt(storage.getBits());
                hash.writeInt(n);
                for (int i = 0; i < n; i++) {
                    var state = (BlockState) palette.valueFor(i);
                    hash.writeInt(Block.getId(state));
                    hash.writeUTF(state.toString());
                }
                int[] ids = new int[4096];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = storage.get(i);
                    hash.writeInt(ids[i]);
                }
                // Independent uniform-row predicate using logical IDs, not packed input words.
                int rows = 0;
                if (four) {
                    linear++;
                    for (int i = 0; i < ids.length; i += 17 * 16) {
                        boolean same = true;
                        for (int j = 1; j < 16; j++) same &= ids[i] == ids[i+j];
                        if (same) rows++;
                    }
                    if (rows >= 8) admitted++; else sparse++;
                }
                Arrays.fill(out, -1);
                remap[15] = 12345;
                if (enabled) Arrays.fill(words, -1L);
                var packed = section.pack(strategy);
                require(remap[512] == 0, "WG-7 scratch not released");
                if (enabled && four) {
                    for (int i = 0; i < ids.length; i++)
                        if (((words[i >> 4] >>> ((i & 15) * 4)) & 15L) != ids[i])
                            throw new IllegalStateException("Local snapshot differs");
                }
                // Generic WG-7 clears only n slots. The four-bit path clears 16.
                // Never count a full 16-ID palette as proven by this sentinel.
                if (four && n < 16) {
                    if (rows >= 8) proofable++;
                    boolean direct = enabled && rows >= 8;
                    require(remap[15] == (direct ? -1 : 12345), "Wrong local WG-7 branch");
                    if (direct) proven++;
                }
                var entries = packed.paletteEntries();
                int bits = packed.bitsPerEntry();
                long[] saved = packed.storage().map(stream -> {
                    try (stream) { return stream.toArray(); }
                }).orElseGet(() -> new long[0]);
                int lanes = bits == 0 ? 0 : 64 / bits;
                require(bits >= 0 && bits <= 32 && saved.length == (bits == 0 ? 0 : (4095 / lanes + 1)),
                    "Wrong saved storage shape");
                int next = 0;
                for (int i = 0; i < ids.length; i++) {
                    int id = bits == 0 ? 0 : (int) ((saved[i / lanes] >>> (bits * (i % lanes))) & ((1L << bits) - 1));
                    if (id > next || id >= entries.size() || out[i] != id || entries.get(id) != palette.valueFor(ids[i]))
                        throw new IllegalStateException("Saved identity or first-appearance order differs");
                    if (id == next) next++;
                }
                require(entries.size() == next, "Unused destination palette entries");
                hash.writeInt(bits);
                hash.writeInt(entries.size());
                for (BlockState state : entries) hash.writeInt(Block.getId(state));
                hash.writeInt(saved.length);
                for (long word : saved) hash.writeLong(word);
            }
        } finally {
            System.arraycopy(oldRemap, 0, remap, 0, oldRemap.length);
            System.arraycopy(oldOut, 0, out, 0, oldOut.length);
            if (enabled) System.arraycopy(oldWords, 0, words, 0, oldWords.length);
        }
        String pin = HexFormat.of().formatHex(digest.digest());
        require(expected.equals("record") || expected.equals(pin), "Surface fixture or output SHA-256 mismatch");
        require(proofable > 0 && proven == (enabled ? proofable : 0), "No verifiable four-bit admissions");
        return new Audit(pin, linear, sparse, admitted, proofable, proven);
    }

    List<String> capture(Strategy<BlockState> strategy) throws Exception {
        Audit initial = audit(strategy);
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        require(bean.isCurrentThreadCpuTimeSupported() && bean.isThreadAllocatedMemorySupported(), "Missing JVM metrics");
        boolean wasCpu = bean.isThreadCpuTimeEnabled(), wasAlloc = bean.isThreadAllocatedMemoryEnabled();
        var report = new ArrayList<String>();
        report.add("pin,enabled,sections,linear,sparse,admitted_shape,proofable,proven,phase,window,sweeps,calls,wall_ns,cpu_ns,allocated_bytes,checksum");
        long reference = 0;
        try {
            if (!wasCpu) bean.setThreadCpuTimeEnabled(true);
            if (!wasAlloc) bean.setThreadAllocatedMemoryEnabled(true);
            for (int round = -WARMUP; round < WINDOWS; round++) {
                long bytes = bean.getCurrentThreadAllocatedBytes();
                long cpu = bean.getCurrentThreadCpuTime();
                long wall = System.nanoTime();
                long checksum = replay(strategy);
                wall = System.nanoTime() - wall;
                cpu = bean.getCurrentThreadCpuTime() - cpu;
                bytes = bean.getCurrentThreadAllocatedBytes() - bytes;
                if (round == -WARMUP) reference = checksum;
                require(checksum == reference && wall > 0 && cpu >= 0 && bytes >= 0, "Bad timing window");
                report.add(initial.pin + "," + enabled + "," + blocks.size() + "," + initial.linear + ","
                    + initial.sparse + "," + initial.admittedShape + "," + initial.proofable + "," + initial.proven
                    + "," + (round < 0 ? "warmup" : "measure") + "," + round + "," + SWEEPS + ","
                    + (SWEEPS * blocks.size()) + "," + wall + "," + cpu + "," + bytes + "," + checksum);
            }
        } finally {
            sink = null;
            if (!wasAlloc) bean.setThreadAllocatedMemoryEnabled(false);
            if (!wasCpu) bean.setThreadCpuTimeEnabled(false);
        }
        require(initial.equals(audit(strategy)), "Surface input, output or local admission drifted during timing");
        return report;
    }

    private long replay(Strategy<BlockState> strategy) {
        long checksum = 0;
        for (int pass = 0; pass < SWEEPS; pass++) for (int i = 0; i < blocks.size(); i++) {
            var packed = blocks.get(i).pack(strategy);
            sink = packed; // Materialize the complete result, including the lazy storage stream.
            checksum = 31 * checksum + 257 * packed.bitsPerEntry() + packed.paletteEntries().size();
        }
        return checksum;
    }
}
