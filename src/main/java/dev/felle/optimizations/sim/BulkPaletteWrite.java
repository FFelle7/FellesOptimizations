package dev.felle.optimizations.sim;

import io.netty.buffer.UnpooledHeapByteBuf;
import java.nio.ByteBuffer;
import net.minecraft.network.FriendlyByteBuf;

/** Bulk write for the exact vanilla heap buffer used by the chunk palette path. */
public final class BulkPaletteWrite {
    public static final String PROPERTY = "fellesopt.bulkPaletteWrite";
    public static final String AUDIT_PROPERTY = "fellesopt.bulkPaletteWrite.audit";
    private static final boolean AUDIT = Boolean.getBoolean(AUDIT_PROPERTY);
    private static final ThreadLocal<long[]> WRITES = AUDIT ? ThreadLocal.withInitial(() -> new long[1]) : null;
    private static final java.util.concurrent.atomic.LongAdder TOTAL = new java.util.concurrent.atomic.LongAdder();
    public static long auditedWrites() { return AUDIT ? TOTAL.sum() : -1L; }
    private static final int MIN_LONGS = 64;

    private BulkPaletteWrite() {}

    public static long writes() { return AUDIT ? WRITES.get()[0] : 0L; }

    @SuppressWarnings("deprecation") // Verify the exact backing buffer before bypassing its element-wise writes.
    public static boolean tryWrite(FriendlyByteBuf buffer, long[] values) {
        int length = values.length;
        if (length < MIN_LONGS || buffer.getClass() != FriendlyByteBuf.class
            || buffer.unwrap().getClass() != UnpooledHeapByteBuf.class
            || length > buffer.writableBytes() / Long.BYTES) return false;

        int index = buffer.writerIndex();
        int bytes = length * Long.BYTES;
        // The exact heap buffer writes longs in big-endian order, the default for this view.
        ByteBuffer.wrap(buffer.array(), buffer.arrayOffset() + index, bytes).asLongBuffer().put(values);
        buffer.writerIndex(index + bytes);
        if (AUDIT) { WRITES.get()[0]++; TOTAL.increment(); }
        return true;
    }
}
