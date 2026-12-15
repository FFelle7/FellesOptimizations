package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.felle.optimizations.core.MixinGate;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL;

/** MAIN-lane experiment. Reuse Java views, retaining all original draw calls and GPU ownership. */
final class ModelBaseInstance {
    private long checkedGeneration;
    private GpuDevice device;
    private Object capabilities;
    private String reason = "waiting for device";
    private long checks, frames, batches, draws, offsets, rejected, failures, meshViews;

    private static boolean matches(InputStream in, String expected) throws Exception {
        try (in) {
            if (in == null) return false;
            byte[] data = in.readNBytes(262145);
            return data.length < 262145 && expected.equals(HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(data)));
        }
    }

    private static boolean backend(String path, String hash) throws Exception {
        return matches(ModelBaseInstance.class.getResourceAsStream("/com/mojang/renderpearl/"+path+".class"), hash);
    }

    private static boolean shader(ResourceManager rm, String namespace, String name, String hash) throws Exception {
        var id = Identifier.fromNamespaceAndPath(namespace, "shaders/" + name);
        return matches(rm.getResourceOrThrow(id).open(), hash);
    }

    // The pinned vertex stage and all includes use only the divisor-1 attributes.
    // No shader-visible base-instance value changes the positions or outputs.
    private static boolean reviewedShaders(ResourceManager rm) throws Exception {
        return shader(rm, "fellesoptimizations", "core/instanced_entity.vsh",
                    "04d6ac2aea8c2047139d4af12917cc70aa5da805cb22215a60f9a3890bc878e3")
                && shader(rm, "minecraft", "include/light.glsl",
                    "57364b31f9a361aba051e38a9a36e87890ab39798d88aadad0620d6768bc0401")
                && shader(rm, "minecraft", "include/fog.glsl",
                    "c96edf62b3dca66b2dc314516b0cd74f2e12fbe7514342e28a5440ad8dfc49be")
                && shader(rm, "minecraft", "include/dynamictransforms.glsl",
                    "13db01aebd7ceeabf7769b1d60d0d5691f88072f302350ca2499f5d962237c7a")
                && shader(rm, "minecraft", "include/projection.glsl",
                    "54ad58fcd6b3811992a9432628dba49900b2d9d33e075424224b0e7f0603818e")
                && shader(rm, "minecraft", "include/sample_lightmap.glsl",
                    "a9304edbf7f4cae659177dc47b813a5b8a715c9cb3e4a16214273a871eb508e9");
    }

    private String check() throws Exception {
        // Capability-based gating: decouple from RTX-5070-only storage pin so AMD, Intel and NVIDIA GPUs
        // supporting ARB_base_instance + ARB_vertex_attrib_binding can participate safely.
        var hw = HardwareProbe.captureIfAbsent();
        if (hw != null && hw.decision("model_base_instance").tier()
                == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK) {
            return hw.decision("model_base_instance").reason();
        }
        var current = RenderSystem.getDevice();
        var info = current.getDeviceInfo();
        if (!"OpenGL".equals(info.backendName()) || !info.features().nonZeroFirstInstance()
                || !info.underlyingExtensions().contains("GL_ARB_base_instance")
                || !info.underlyingExtensions().contains("GL_ARB_vertex_attrib_binding"))
            return "device did not enable base instance and separate bindings";
        var caps = GL.getCapabilities();
        if (!caps.GL_ARB_base_instance || caps.glDrawElementsInstancedBaseVertexBaseInstance == 0L
                || !caps.GL_ARB_vertex_attrib_binding || caps.glVertexBindingDivisor == 0L)
            return "missing OpenGL functions";
        if (!backend("frontend/FrontendRenderPass","4aaf68fd74dfc666e50592b31debdbe3f91546bd6efd7043cdc46489e8fb91f9")
                || !backend("backend/opengl/GlRenderPass","4b19cf6da39bc0e2c217959778c01950552d1e28497e44b036adc92ca9c1e9a7")
                || !backend("backend/opengl/VertexArray$Separate","63488916cb2bda88dcbc0c105d74d56e48858370773129a1407cddf338e7d1b2"))
            return "unexpected pass or VAO";
        if (!"applied".equals(MixinGate.decisions().get(
                "dev.felle.optimizations.mixin.render.modelcontext.OpacityReloadMixin@net.minecraft.client.Minecraft")))
            return "missing resource reload guard";
        if (!InstancedEntityPipeline.verifiedInstanceLayout()) return "unexpected vertex format";
        if (!reviewedShaders(Minecraft.getInstance().getResourceManager())) return "unreviewed model shader";
        device = current;
        capabilities = caps;
        return "";
    }

    boolean ready(long generation) {
        try {
            if (checkedGeneration != generation) {
                checkedGeneration = generation;
                checks++;
                device = null;
                capabilities = null;
                reason = check();
            }
            if (device != null && !current()) invalidate("storage, device or context changed");
        } catch (Exception | LinkageError failure) {
            invalidate("preflight failed (" + failure.getClass().getSimpleName() + ")");
        }
        return device != null;
    }

    private boolean current() {
        return device == RenderSystem.getDevice() && capabilities == GL.getCapabilities();
    }

    void invalidate(String why) {
        device = null;
        capabilities = null;
        reason = why;
    }

    boolean live(long generation) {
        return checkedGeneration == generation && device != null && current();
    }

    static boolean supports(RenderPass pass) {
        return pass.getClass().getName().equals("com.mojang.renderpearl.frontend.FrontendRenderPass");
    }

    boolean admit(GpuModelPartMeshCache.MeshEntry mesh, int start, int count, int limit, GpuBuffer indices) {
        if (mesh.generation != checkedGeneration || mesh.quadCount <= 0
                || mesh.quadCount > GpuModelPartMeshCache.MAX_QUADS_PER_PART
                || mesh.indexCount != mesh.quadCount * 6 || indices == null || indices.isClosed()
                || indices.size() < mesh.indexCount * 2L || mesh.vertexBuffer.isClosed()
                || mesh.vertexBuffer.size() != mesh.gpuBytes || mesh.gpuBytes != mesh.quadCount * 4L * 36
                || !validRange(start, count, limit)) return false;
        if (mesh.staticSlice == null) {
            mesh.staticSlice = mesh.vertexBuffer.slice();
            meshViews++;
        }
        return true;
    }

    static boolean validRange(int start, int count, int limit) {
        int stride = InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
        return start >= 0 && start % stride == 0 && count > 0 && limit > 0
                && limit <= GpuInstancedModelRenderer.MAX_BYTES_PER_SLOT && limit % stride == 0
                && start + (long)count * stride <= limit;
    }

    void frameView() { frames++; }
    void rejected() { rejected++; }
    void failed() { failures++; invalidate("draw failed"); }
    void completed(int size, boolean firstAtZero) {
        batches++;
        draws += size;
        offsets += size - (firstAtZero ? 1 : 0);
    }

    Map<String, Object> health() {
        boolean revoked = device != null && !DeviceStorage.rendererLive();
        return Map.ofEntries(Map.entry("requested", true), Map.entry("eligible", device != null && !revoked),
                Map.entry("reason", revoked ? "storage no longer active" : reason),
                Map.entry("checks", checks), Map.entry("frameViews", frames),
                Map.entry("meshViews", meshViews), Map.entry("batches", batches), Map.entry("draws", draws),
                Map.entry("nonzeroFirstInstance", offsets), Map.entry("savedPassBindings", draws - batches),
                Map.entry("rejectedBatches", rejected), Map.entry("failures", failures));
    }
}
