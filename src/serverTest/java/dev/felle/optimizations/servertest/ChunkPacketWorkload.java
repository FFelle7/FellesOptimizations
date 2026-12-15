package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import io.netty.buffer.Unpooled;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32C;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** Repeated sends of the same nine generated chunks, on the real server thread. */
final class ChunkPacketWorkload {
    static final String PROPERTY = "fellesopt.benchChunkPackets";
    static final String SECTION_PROPERTY = "fellesopt.benchSectionReplay";
    private static volatile ClientboundLevelChunkWithLightPacket sink;

    private ChunkPacketWorkload() {}

    static List<String> captureSectionReplay(ServerLevel level, List<ChunkPos> positions) {
        LevelChunk[] chunks = positions.stream().map(pos -> level.getChunk(pos.x(), pos.z())).toArray(LevelChunk[]::new);
        byte[][] expected = new byte[chunks.length][];
        for (int i = 0; i < chunks.length; i++) expected[i] = sections(level, chunks[i]);
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        bean.setThreadCpuTimeEnabled(true);
        bean.setThreadAllocatedMemoryEnabled(true);
        var rows = new ArrayList<String>();
        rows.add("recipients,pair,shared,packets,wall_ns,cpu_ns,allocated_bytes,seal_wall_ns,seal_allocated_bytes,sealed_sections,retained_payload_bytes,writes_avoided,bytes_copied");
        try (var replay = new SectionReplay(chunks)) {
            for (int i = 0; i < chunks.length; i++) {
                if (!Arrays.equals(expected[i], sections(level, chunks[i]))) {
                    throw new IllegalStateException("Shared section bytes differ at " + chunks[i].getPos());
                }
            }
            verifyIndependentBuffers(level, chunks[0], expected[0]);
        }
        for (int recipients : new int[] {1, 32, 128, 250}) {
            int repeats = Math.max(1, 1500 / recipients);
            for (int pair = -5; pair < 10; pair++) {
                for (boolean shared : new boolean[] {pair % 2 != 0, pair % 2 == 0}) {
                    long setupAllocation = bean.getCurrentThreadAllocatedBytes();
                    long setupWall = System.nanoTime();
                    try (var replay = shared ? new SectionReplay(chunks) : null) {
                        setupWall = System.nanoTime() - setupWall;
                        setupAllocation = bean.getCurrentThreadAllocatedBytes() - setupAllocation;
                        long allocated = bean.getCurrentThreadAllocatedBytes();
                        long cpu = bean.getCurrentThreadCpuTime();
                        long wall = System.nanoTime();
                        construct(level, chunks, recipients * repeats);
                        wall = System.nanoTime() - wall;
                        cpu = bean.getCurrentThreadCpuTime() - cpu;
                        allocated = bean.getCurrentThreadAllocatedBytes() - allocated;
                        int packets = chunks.length * recipients * repeats;
                        String counters = shared ? replay.counters() : "0,0,0,0";
                        if (pair >= 0) rows.add(recipients + "," + pair + "," + shared + "," + packets + ","
                            + wall + "," + cpu + "," + allocated + "," + setupWall + "," + setupAllocation + "," + counters);
                    }
                }
            }
        }
        sink = null;
        return rows;
    }

    private static byte[] sections(ServerLevel level, LevelChunk chunk) {
        var view = new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null)
            .chunkData().getReadBuffer();
        byte[] bytes = new byte[view.readableBytes()];
        try {
            view.readBytes(bytes);
            return bytes;
        } finally {
            view.release();
        }
    }

    private static void verifyIndependentBuffers(ServerLevel level, LevelChunk chunk, byte[] expected) {
        var first = new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null)
            .chunkData().getReadBuffer();
        try {
            first.setByte(0, first.getByte(0) ^ 1);
            if (!Arrays.equals(expected, sections(level, chunk))) {
                throw new IllegalStateException("Shared bytes escaped to a recipient's writable view");
            }
        } finally {
            first.release();
        }
    }

    static List<String> capture(ServerLevel level, List<ChunkPos> positions) {
        LevelChunk[] chunks = positions.stream().map(pos -> level.getChunk(pos.x(), pos.z())).toArray(LevelChunk[]::new);
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isCurrentThreadCpuTimeSupported() || !bean.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("Server thread CPU and allocation counters are required");
        }
        bean.setThreadCpuTimeEnabled(true);
        bean.setThreadAllocatedMemoryEnabled(true);
        boolean enabled = Boolean.getBoolean("fellesopt.bulkPaletteWrite");
        verifyMixin(enabled);
        try {
            var rows = new ArrayList<String>();
            rows.add("recipients,repeat,packets,encoded_bytes_per_recipient,packet_crc32c,bulk,wall_ns,cpu_ns,allocated_bytes");
            CRC32C crc = new CRC32C();
            int payloadBytes = 0;
            for (LevelChunk chunk : chunks) {
                var packet = new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
                var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
                try {
                    // Normalize only the outer coordinates, which are randomized by GameTest.
                    var normalized = new ClientboundLevelChunkWithLightPacket(0, 0, packet.chunkData(), packet.lightData());
                    ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buffer, normalized);
                    // The decoder rebuilds the heightmaps as an EnumMap. Normalize HashMap iteration order
                    // across JVMs while retaining every encoded heightmap, section, block entity and light value.
                    var canonical = ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buffer);
                    buffer.clear();
                    ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buffer, canonical);
                    payloadBytes += buffer.readableBytes();
                    crc.update(buffer.nioBuffer());
                } finally {
                    buffer.release();
                }
            }
            // Warm the same packet constructor independently of the size of the first measured wave.
            for (int warmup = 0; warmup < 5; warmup++) construct(level, chunks, 250);
            for (int recipients : new int[] {1, 32, 128, 250}) {
                // Long batches keep the Windows thread CPU clock's tick granularity below the sample budget.
                int waves = Math.max(1, 1500 / recipients);
                int packets = chunks.length * recipients * waves;
                for (int sample = 0; sample < 9; sample++) {
                    long allocated = bean.getCurrentThreadAllocatedBytes();
                    long cpu = bean.getCurrentThreadCpuTime();
                    long wall = System.nanoTime();
                    construct(level, chunks, recipients * waves);
                    wall = System.nanoTime() - wall;
                    cpu = bean.getCurrentThreadCpuTime() - cpu;
                    allocated = bean.getCurrentThreadAllocatedBytes() - allocated;
                    rows.add(recipients + "," + sample + "," + packets + "," + payloadBytes + ","
                        + Long.toHexString(crc.getValue()) + "," + enabled + "," + wall + "," + cpu + "," + allocated);
                }
            }
            return rows;
        } finally {
            sink = null;
        }
    }

    private static void construct(ServerLevel level, LevelChunk[] chunks, int recipients) {
        var light = level.getLightEngine();
        for (int player = 0; player < recipients; player++) {
            for (LevelChunk chunk : chunks) {
                sink = new ClientboundLevelChunkWithLightPacket(chunk, light, null, null);
            }
        }
    }

    private static void verifyMixin(boolean enabled) {
        try {
            Class<?> data = Class.forName("net.minecraft.world.level.chunk.PalettedContainer$Data");
            boolean present = Arrays.stream(data.getDeclaredMethods())
                .anyMatch(method -> method.getName().endsWith("$fellesopt$writePaletteStorage"));
            if (present != enabled) throw new IllegalStateException("Unexpected bulk palette mixin state: " + present);
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("Could not verify palette serializer", failure);
        }
    }
}
