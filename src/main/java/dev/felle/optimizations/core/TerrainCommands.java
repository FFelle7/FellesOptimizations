package dev.felle.optimizations.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** OpenGL's DrawElementsIndirectCommand. Sodium's index buffer is UINT32, offsets are bytes. */
public final class TerrainCommands {
    public static final int STRIDE = 20;
    private TerrainCommands() {}
    public static boolean append(ByteBuffer dst, long byteOffset, int count, int base) {
        if (count<0 || (byteOffset&3L)!=0 || byteOffset<0 || (byteOffset>>>2)>0xffffffffL
                || dst.remaining()<STRIDE || dst.order()!=ByteOrder.nativeOrder()) return false;
        dst.putInt(count).putInt(1).putInt((int)(byteOffset>>>2)).putInt(base).putInt(0);
        return true;
    }
}
