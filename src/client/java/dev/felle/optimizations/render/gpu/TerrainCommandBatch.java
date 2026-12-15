package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.felle.optimizations.core.IndirectSupport;
import dev.felle.optimizations.core.TerrainCommands;
import java.nio.IntBuffer;
import java.util.Map;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;

/** One immutable command buffer per stable Sodium GL batch. Only command addresses are
 * retained, never vertices, visibility, camera, textures, uniforms or a framebuffer.
 * Rebuilding a region starts a new epoch. A submitted buffer is never written again.
 */
public final class TerrainCommandBatch {
    private static final int MIN_DRAWS=32, MAX_DRAWS=2048, MAX_BYTES=16*1024*1024, MAX_BUFFERS=2048;
    private static int bytes,peak,resident;
    private static long hits,misses,commands,created,evictions,uploaded,cold,limited,invalid,unsupported,failed;
    private static String failure="";
    private static boolean disabled;

    private GpuBuffer gpu;
    private com.mojang.renderpearl.api.device.GpuDevice owner;
    private GpuBufferSlice args;
    private int draws,uses;
    private boolean changed;

    public void invalidate() { changed=true; }

    public void close() {
        if (gpu==null) return;
        RenderSystem.assertOnRenderThread();
        // Do not issue GL operations against a replacement device.
        if (!gpu.isClosed() && owner==RenderSystem.tryGetDevice()) gpu.close();
        owner=null;
        bytes-=draws*TerrainCommands.STRIDE;
        resident--;
        evictions++;
        gpu=null;
        args=null;
    }

    /** True means the host must perform its original direct submission exactly once. */
    public boolean direct(RenderPass pass, PointerBuffer offsets, IntBuffer counts, IntBuffer bases, int n) {
        if (!RenderSystem.isOnRenderThread()) return true;
        if (changed || n!=draws || (gpu!=null && (gpu.isClosed() || owner!=RenderSystem.tryGetDevice()))) {
            close();
            draws=n;
            uses=0;
            changed=false;
        }
        if (disabled || n<MIN_DRAWS || n>MAX_DRAWS) { limited++; return true; }
        if (gpu==null) {
            misses++;
            if (++uses<4) { cold++; return true; }
            int size=n*TerrainCommands.STRIDE;
            if (bytes>MAX_BYTES-size || resident>=MAX_BUFFERS) { limited++; return true; }
            var device=RenderSystem.getDevice();
            var features=device.getDeviceInfo().features();
            if (!features.multiDrawIndirect() || !features.drawIndirect()
                    || RenderPass.INDIRECT_INDEXED_DRAW_SIZE!=TerrainCommands.STRIDE) {
                unsupported++;
                return true;
            }
            if (offsets.remaining()!=n || counts.remaining()!=n || bases.remaining()!=n) {
                invalid++;
                return true;
            }
            var packed=MemoryUtil.memAlloc(size);
            try {
                for (int i=0;i<n;i++) {
                    if (!TerrainCommands.append(packed,offsets.get(offsets.position()+i),counts.get(counts.position()+i),
                            bases.get(bases.position()+i))) { invalid++; return true; }
                }
                packed.flip();
                gpu=device.createBuffer(()->"Felles terrain commands",GpuBuffer.USAGE_INDIRECT_PARAMETERS,packed);
                owner=device;
                resident++;
                bytes+=size;
                peak=Math.max(peak,bytes);
                created++;
                uploaded+=size;
                args=gpu.slice();
            } catch (RuntimeException error) {
                disabled=true;
                failure=error.getClass().getName();
                failed++;
                close();
                return true;
            } finally {
                MemoryUtil.memFree(packed);
            }
        }
        // Never retry a draw after entering the driver's submission path.
        try {
            pass.drawIndexedIndirect(args,n);
        } catch (RuntimeException error) {
            disabled=true;
            failure=error.getClass().getName();
            failed++;
            throw error;
        }
        hits++;
        commands+=n;
        return false;
    }

    public static Map<String,Object> health() {
        return Map.ofEntries(Map.entry("contract",IndirectSupport.STATUS),Map.entry("batches",hits),Map.entry("commands",commands),
            Map.entry("viewsRequested",IndirectSupport.VIEWS),Map.entry("indirectRequested",IndirectSupport.INDIRECT),
            Map.entry("viewHits",IndirectSupport.viewHits),Map.entry("viewMisses",IndirectSupport.viewMisses),
            Map.entry("cold",cold),Map.entry("misses",misses),Map.entry("limited",limited),Map.entry("invalid",invalid),
            Map.entry("unsupported",unsupported),Map.entry("failures",failed),Map.entry("failure",failure),
            Map.entry("created",created),Map.entry("resident",resident),Map.entry("evictions",evictions),
            Map.entry("bytes",bytes),Map.entry("peakBytes",peak),Map.entry("uploadBytes",uploaded));
    }
}
