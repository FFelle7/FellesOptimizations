package dev.felle.optimizations.sim;

import io.netty.buffer.UnpooledHeapByteBuf;
import java.nio.ByteBuffer;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Opt-in bulk big-endian long-array read for {@code PalettedContainer.read(FriendlyByteBuf)} (CH1).
 *
 * <p>Replaces the element-by-element {@code ByteBuf.readLong()} loop in {@code FriendlyByteBuf.readFixedSizeLongArray}
 * with a single big-endian {@code ByteBuffer.asLongBuffer().get(long[])} transfer when backed by an exact vanilla
 * {@link UnpooledHeapByteBuf}. Falls back cleanly for direct/composite/custom buffers or short arrays.
 */
public final class BulkPaletteRead {
    public static final String PROPERTY = "fellesopt.bulkPaletteRead";
    private static final int MIN_LONGS = 64;

    private static long reads;
    private static long longsRead;
    private static long fallbacks;

    private BulkPaletteRead() {}

    public static long reads() { return reads; }
    public static long longsRead() { return longsRead; }
    public static long fallbacks() { return fallbacks; }
    public static void resetCounters() { reads = longsRead = fallbacks = 0L; }

    @SuppressWarnings("deprecation")
    public static boolean tryRead(FriendlyByteBuf buffer, long[] destination) {
        int length = destination.length;
        if (length < MIN_LONGS || buffer.getClass() != FriendlyByteBuf.class
            || buffer.unwrap().getClass() != UnpooledHeapByteBuf.class
            || length > buffer.readableBytes() / Long.BYTES) {
            fallbacks++;
            return false;
        }
        int index = buffer.readerIndex();
        int bytes = length * Long.BYTES;
        // Default ByteBuffer byte order is BIG_ENDIAN, matching Netty ByteBuf.readLong().
        ByteBuffer.wrap(buffer.array(), buffer.arrayOffset() + index, bytes).asLongBuffer().get(destination);
        buffer.readerIndex(index + bytes);
        reads++;
        longsRead += length;
        return true;
    }
}
