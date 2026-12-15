package dev.felle.optimizations.render.gpu;

import dev.felle.optimizations.core.HardwareCapabilityProfile;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.slf4j.LoggerFactory;

/**
 * Probes the active OpenGL context once on the render thread and publishes the immutable
 * {@link HardwareCapabilityProfile}. Fails closed if no GL context is current.
 */
public final class HardwareProbe {
    private static final int GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX = 0x9047;

    private HardwareProbe() {}

    public static HardwareCapabilityProfile captureIfAbsent() {
        HardwareCapabilityProfile existing = HardwareCapabilityProfile.current();
        if (existing != null) return existing;
        try {
            var caps = GL.getCapabilities();
            if (caps == null) return null;
            String vendor = GL33C.glGetString(GL33C.GL_VENDOR);
            String renderer = GL33C.glGetString(GL33C.GL_RENDERER);
            String version = GL33C.glGetString(GL33C.GL_VERSION);
            int vramMiB = -1;
            if (caps.GL_NVX_gpu_memory_info) {
                int kb = GL33C.glGetInteger(GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX);
                if (kb > 0) vramMiB = kb / 1024;
            }
            var glCaps = new HardwareCapabilityProfile.GlCaps(
                caps.GL_ARB_buffer_storage,
                caps.GL_ARB_direct_state_access,
                caps.GL_ARB_sync,
                caps.GL_ARB_base_instance && caps.glDrawElementsInstancedBaseVertexBaseInstance != 0L,
                caps.GL_ARB_vertex_attrib_binding && caps.glVertexBindingDivisor != 0L,
                caps.GL_ARB_multi_draw_indirect && caps.glMultiDrawElementsIndirect != 0L,
                vramMiB
            );
            var profile = HardwareCapabilityProfile.evaluate(
                vendor, renderer, version, glCaps, HardwareCapabilityProfile.SystemSpec.current());
            HardwareCapabilityProfile.publish(profile);
            LoggerFactory.getLogger("FellesOptimizations").info(
                "Hardware capability profile: {} {} (driver {}, VRAM {} MiB, {} cores, {} MiB heap, ringSlots={})",
                profile.vendor(), profile.gpuClass(),
                profile.driver().known() ? profile.driver().raw() : "unknown",
                vramMiB > 0 ? vramMiB : "n/a",
                profile.system().cpuCores(),
                profile.system().maxHeapBytes() >> 20,
                profile.recommendedRingSlots(6));
            return profile;
        } catch (Throwable error) {
            return null;
        }
    }
}
