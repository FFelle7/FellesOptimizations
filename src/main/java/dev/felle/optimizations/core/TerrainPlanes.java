package dev.felle.optimizations.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Worker-local bounded scatter for parallel, depth-writing quads. Never cross a material pass,
 * a face segment, a nonintegral/unaligned quad or the scratch limit. No native references retained.
 */
public final class TerrainPlanes {
    private static final int Q = 80, MAX = 1024;
    private final byte[] scratch = new byte[Q * MAX];
    private final byte[] rank = new byte[MAX];
    private final int[] bins = new int[17];

    private static int position(ByteBuffer data, int index, int shift) {
        return ((data.getInt(index) >>> shift & 1023) << 10) | (data.getInt(index+4) >>> shift & 1023);
    }

    private static int plane(ByteBuffer data, int index, int facing) {
        int shift = (facing % 3) * 10;
        int q = position(data,index,shift);
        if ((q & 32767) != 0 || q < 8 * 32768 || q > 24 * 32768) return -1;
        if (position(data,index+20,shift) != q || position(data,index+40,shift) != q
            || position(data,index+60,shift) != q) return -1;
        int plane = (q >>> 15) - 8;
        return facing < 3 ? 16 - plane : plane;
    }

    /** Returns the number of quads in reordered runs or -1 on unsupported layout. */
    public int order(ByteBuffer data, int[] segments) {
        if (segments == null || segments.length != 14 || data == null || data.position()!=0 ||
                data.order()!=ByteOrder.LITTLE_ENDIAN || data.isReadOnly()) return -1;
        long bytes=0;
        for (int i=0; i<14; i+=2) {
            int n=segments[i], face=segments[i+1];
            if (n<0 || (n&3)!=0 || face<0 || face>6) return -1;
            bytes+=20L*n;
        }
        if (bytes!=data.limit()) return -1;
        int base=0, sorted=0;
        for (int i=0; i<14; i+=2) {
            int face=segments[i+1], end=base+20*segments[i];
            if (face<6 && end-base>=Q*2) {
                int count=0, previous=-1;
                boolean dirty=false;
                for (int p=base; p<end; p+=Q) {
                    int key=plane(data,p,face);
                    if (key<0 || count==MAX) {
                        if (dirty) sorted+=scatter(data,p-Q*count,count);
                        count=0; previous=-1; dirty=false;
                        if (key<0) continue;
                    }
                    dirty |= key < previous;
                    rank[count++]=(byte)key;
                    previous=key;
                }
                if (dirty) sorted+=scatter(data,end-Q*count,count);
            }
            base=end;
        }
        return sorted;
    }

    private int scatter(ByteBuffer data, int start, int count) {
        Arrays.fill(bins,0);
        for (int i=0; i<count; i++) bins[rank[i]]+=Q;
        int offset=0;
        for (int b=0; b<bins.length; b++) {
            int size=bins[b];
            bins[b]=offset;
            offset+=size;
        }
        for (int i=0; i<count; i++) {
            int r=rank[i];
            data.get(start+i*Q,scratch,bins[r],Q);
            bins[r]+=Q;
        }
        data.put(start,scratch,0,count*Q);
        return count;
    }
}
