package dev.felle.optimizations.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Unchanged quad diagonals, winding, draw order and base-vertex arithmetic. */
public final class ShortIndexLayout {
    public static final int ELEMENTS = 16384 * 6;
    public static final int BYTES = ELEMENTS * Short.BYTES;

    public interface Source {
        ShortIndexLayout fellesopt$indexLayout();
    }

    /** One pending draw per outer pass. Positive values are short index counts,
     * -1 is an INT fallback and zero means no submission is being observed. */
    public static final class Pending {
        private long value;
        public void arm(long elements) { value=elements; }
        public long finish(boolean interrupted) {
            long result=value;
            value=0;
            return interrupted ? 0 : result;
        }
        public boolean abort() {
            boolean attempted=value>0;
            value=0;
            return attempted;
        }
    }

    private int slots, max;
    private long indices;
    private boolean invalid;

    // Called on the host's cache fill, never as a per-frame scan.
    public void put(int slot, int count, int base, long firstIndex) {
        if (slot==0) {
            slots=max=0;
            indices=0;
            invalid=false;
        }
        if (slot!=slots || count<=0 || count>ELEMENTS || count%6!=0 || firstIndex!=0 ||
                base<0 || (long)base + count/6*4-1 > Integer.MAX_VALUE) invalid=true;
        slots++;
        max=Math.max(max,count);
        indices+=count;
    }

    public boolean covers(int size, int hostMax) {
        return !invalid && size>0 && slots==size && max==hostMax;
    }
    public long indices() { return indices; }
    /** Both pinned Sodium releases provide Indium. Only that specific self-alias is safe.
     * A separate real mod or a different provider is still an external renderer.
     */
    public static boolean external(String capability, String owner) {
        return !("indium".equals(capability) && "sodium".equals(owner));
    }

    public static boolean allowed(int maxCount, boolean programmableRestart, boolean fixedRestart) {
        return !programmableRestart && maxCount>0 && maxCount%6==0
            && maxCount<=(fixedRestart ? ELEMENTS-6 : ELEMENTS);
    }
    public static void encode(ByteBuffer bytes) {
        if (bytes.remaining()!=BYTES || bytes.order()!=ByteOrder.nativeOrder() || bytes.isReadOnly())
            throw new IllegalArgumentException("Invalid short terrain staging buffer");
        var out=bytes.asShortBuffer();
        for (int i=0; i<65536; i+=4) {
            out.put((short)i).put((short)(i+1)).put((short)(i+2));
            out.put((short)(i+2)).put((short)(i+3)).put((short)i);
        }
    }
}
