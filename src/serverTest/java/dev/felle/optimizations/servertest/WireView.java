package dev.felle.optimizations.servertest;

import io.netty.buffer.ByteBuf;
import java.nio.ByteBuffer;
import java.util.zip.Deflater;
import net.minecraft.network.VarInt;

/** Synchronous, one channel-owned deflater. Borrowed input is released by reset before returning. */
public final class WireView {
    private WireView() {}

    public static boolean tryEncode(ByteBuf in, ByteBuf out, int threshold, Deflater zip, byte[] scratch) {
        int n = in.readableBytes();
        if (n < Math.max(threshold,256) || n > 8388608 || in == out || in.nioBufferCount()!=1 ||
            (!in.isDirect() && !in.hasArray()) || in.isReadOnly()) return false;
        int offset = in.readerIndex();
        ByteBuffer data = in.nioBuffer(offset,n);
        if (data.remaining()!=n || (!data.isDirect() && !data.hasArray())) return false;
        in.skipBytes(n);
        VarInt.write(out,n);
        try {
            zip.setInput(data);
            zip.finish();
            while (!zip.finished()) {
                int count = zip.deflate(scratch);
                if (count==0 && !zip.finished()) throw new IllegalStateException("Deflater stalled");
                out.writeBytes(scratch,0,count);
            }
        } finally {
            zip.reset();
        }
        return true;
    }
}
