package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import dev.felle.optimizations.core.ShortIndexLayout;
import dev.felle.optimizations.core.ShortIndexSupport;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryUtil;

/** Owns exactly one immutable short-index buffer per compatible renderer.
 * The existing INT index buffer and every original draw command remain intact.
 */
public final class ShortIndexScope {
    private GpuDevice owner;
    private GpuBuffer compact, original;
    private RenderPass pass;
    private boolean usingShort, programmable, checkedFixed, fixed, interrupted;
    private final ShortIndexLayout.Pending pending=new ShortIndexLayout.Pending();

    public void begin(RenderPass target, GpuBuffer shared) {
        if (ShortIndexSupport.disabled || shared==null || shared.isClosed() ||
                !RenderSystem.isOnRenderThread()) return;
        try {
            if (!GL.getCapabilities().OpenGL33) return;
            if (compact!=null && (owner!=RenderSystem.tryGetDevice() || compact.isClosed())) close();
            // In these two verified pipelines restart state stays constant for one pass.
            programmable=GL11C.glIsEnabled(GL31C.GL_PRIMITIVE_RESTART);
            ShortIndexSupport.restartChecks++;
            checkedFixed=fixed=usingShort=interrupted=false;
            original=shared;
            pass=target;
            ShortIndexSupport.passes++;
        } catch (RuntimeException ex) {
            ShortIndexSupport.fail(ex);
        }
    }
    private boolean fixedRestart(int max) {
        if (!checkedFixed && max==ShortIndexLayout.ELEMENTS && !programmable) {
            var caps=GL.getCapabilities();
            if (caps.OpenGL43 || caps.GL_ARB_ES3_compatibility) {
                fixed=GL11C.glIsEnabled(GL43C.GL_PRIMITIVE_RESTART_FIXED_INDEX);
                ShortIndexSupport.restartChecks++;
            }
            checkedFixed=true;
        }
        return fixed;
    }
    private GpuBuffer create() {
        var staging=MemoryUtil.memAlloc(ShortIndexLayout.BYTES);
        try {
            ShortIndexLayout.encode(staging);
            owner=RenderSystem.getDevice();
            compact=owner.createBuffer(()->"Felles shared quad indices",GpuBuffer.USAGE_INDEX,staging);
            ShortIndexSupport.created++;
            ShortIndexSupport.active++;
            ShortIndexSupport.peak=Math.max(ShortIndexSupport.peak,ShortIndexSupport.active);
            if (compact.isClosed() || compact.size()<ShortIndexLayout.BYTES)
                throw new IllegalStateException("Missing short terrain index storage");
            return compact;
        } finally {
            MemoryUtil.memFree(staging);
        }
    }
    // Reentrant renders use the host index path. Retain the outer host binding
    // to restore it even if a different renderer has drawn on the same pass.
    public void interrupt() {
        interrupted=true;
        if (usingShort) restore();
    }
    public void afterNested() {
        if (pass!=null && interrupted) restore();
    }
    public void before(RenderPass actual,ShortIndexLayout layout,int size,int maxCount) {
        if (pass==null || interrupted) return;
        if (pass!=actual) {
            ShortIndexSupport.passMismatch++;
            interrupt();
            return;
        }
        boolean eligible=false;
        try {
            if (layout==null || !layout.covers(size,maxCount)) ShortIndexSupport.badLayout++;
            else if (!ShortIndexLayout.allowed(maxCount,programmable,fixedRestart(maxCount)))
                ShortIndexSupport.restartBatches++;
            else eligible=true;
            if (eligible && !usingShort) {
                GpuBuffer selected=compact==null ? create() : compact;
                if (interrupted) return;
                pass.setIndexBuffer(selected,IndexType.SHORT);
                usingShort=true;
                ShortIndexSupport.widthChanges++;
            }
        } catch (RuntimeException ex) {
            // Only a failed setup is recoverable. Restore the host binding before
            // its single draw. A failed restoration must never draw with stale state.
            ShortIndexSupport.fail(ex);
            usingShort=true;
            end();
            return;
        }
        if (interrupted) {
            if (usingShort) restore();
            return;
        }
        if (!eligible && usingShort) restore();
        pending.arm(eligible ? layout.indices() : -1);
    }
    public void submitted() {
        long elements=pending.finish(interrupted);
        if (elements>0) {
            ShortIndexSupport.shortBatches++;
            ShortIndexSupport.elements+=elements;
        } else if (elements<0) ShortIndexSupport.intBatches++;
    }
    public void aborted(Throwable error) {
        if (pending.abort()) ShortIndexSupport.fail(error);
    }
    private void restore() {
        try {
            pass.setIndexBuffer(original,IndexType.INT);
            usingShort=false;
            ShortIndexSupport.widthChanges++;
        } catch (RuntimeException ex) {
            ShortIndexSupport.fail(ex);
            throw ex;
        }
    }
    public void end() {
        try {
            if (usingShort) restore();
        } finally {
            pending.abort();
            original=null;
            pass=null;
            usingShort=false;
        }
    }
    public void close() {
        if (compact==null) return;
        try {
            if (RenderSystem.isOnRenderThread() && owner==RenderSystem.tryGetDevice() && !compact.isClosed()) {
                compact.close();
                ShortIndexSupport.retired++;
            } else ShortIndexSupport.lost++;
        } catch (RuntimeException ex) {
            ShortIndexSupport.lost++;
            ShortIndexSupport.fail(ex);
        } finally {
            ShortIndexSupport.active--;
            owner=null;
            compact=null;
        }
    }
}
