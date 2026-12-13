package dev.felle.optimizations.servertest;

import io.netty.buffer.Unpooled;
import java.util.IdentityHashMap;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Fixture-only reuse. The caller freezes the generated chunks for the duration of a synchronous replay. */
public final class SectionReplay implements AutoCloseable {
    private static final ThreadLocal<SectionReplay> ACTIVE = new ThreadLocal<>();
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private final IdentityHashMap<LevelChunkSection, byte[]> payloads = new IdentityHashMap<>();
    private int bytes;
    private long writesAvoided, bytesCopied;

    SectionReplay(LevelChunk[] chunks) {
        if (ACTIVE.get() != null) throw new IllegalStateException("Nested packet replay");
        for (LevelChunk chunk : chunks) {
            if (!chunk.getBlockEntities().isEmpty()) throw new IllegalArgumentException("Replay requires a callback-free fixture");
            for (LevelChunkSection section : chunk.getSections()) {
                if (payloads.containsKey(section)) continue;
                int size = section.getSerializedSize();
                if (payloads.size() == MAX_ENTRIES || size > MAX_BYTES - bytes) continue;
                byte[] encoded = new byte[size];
                var buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(encoded).clear());
                try {
                    section.write(buffer);
                    if (buffer.writerIndex() != size) throw new IllegalStateException("Section size mismatch");
                } finally {
                    buffer.release();
                }
                payloads.put(section, encoded);
                bytes += size;
            }
        }
        ACTIVE.set(this);
    }

    public static boolean tryCopy(LevelChunkSection section, FriendlyByteBuf destination) {
        SectionReplay replay = ACTIVE.get();
        if (replay == null || destination.getClass() != FriendlyByteBuf.class) return false;
        byte[] source = replay.payloads.get(section);
        if (source == null || destination.writableBytes() < source.length) return false;
        destination.writeBytes(source);
        replay.writesAvoided++;
        replay.bytesCopied += source.length;
        return true;
    }

    String counters() {
        if (writesAvoided == 0) throw new IllegalStateException("Section replay did not reach the copy path");
        return payloads.size() + "," + bytes + "," + writesAvoided + "," + bytesCopied;
    }

    @Override
    public void close() {
        if (ACTIVE.get() != this) throw new IllegalStateException("Wrong packet replay owner");
        ACTIVE.remove();
        payloads.clear();
    }
}
