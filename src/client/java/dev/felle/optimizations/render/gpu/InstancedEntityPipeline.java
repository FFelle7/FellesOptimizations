package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;

/**
 * Optional RenderPearl two-buffer instanced pipelines for ordinary entity and armor models (XG-5 / H1).
 *
 * <p>Clones the exact vanilla {@link RenderPipeline} definitions (preserving all fragment defines, blend functions,
 * depth bias, cull modes, and bind-group layouts) while swapping only the vertex shader to
 * {@code fellesoptimizations:core/instanced_entity} and binding 0/1 vertex formats. Registered only when
 * {@code -Dfellesopt.gpuInstancedModels=true}.
 */
public final class InstancedEntityPipeline {
    public static final int STATIC_ENTITY_VERTEX_STRIDE = 36;
    public static final int ENTITY_INSTANCE_STRIDE = 116;

    public static final VertexFormat STATIC_ENTITY_FORMAT = VertexFormat.builder(0)
        .addAttribute("CubeOrigin", GpuFormat.RGB32_FLOAT)
        .addAttribute("CubeDelta", GpuFormat.RGB32_FLOAT)
        .addAttribute("UV0", GpuFormat.RG32_FLOAT)
        .addAttribute("LocalNormal", GpuFormat.RGBA8_SNORM)
        .build();

    public static final VertexFormat ENTITY_INSTANCE_FORMAT = VertexFormat.builder(1)
        .addAttribute("PoseRow0", GpuFormat.RGBA32_FLOAT)
        .addAttribute("PoseRow1", GpuFormat.RGBA32_FLOAT)
        .addAttribute("PoseRow2", GpuFormat.RGBA32_FLOAT)
        .addAttribute("NormRow0", GpuFormat.RGBA32_FLOAT)
        .addAttribute("NormRow1", GpuFormat.RGB32_FLOAT)
        .addAttribute("NormRow2", GpuFormat.RGB32_FLOAT)
        .addAttribute("InstColor", GpuFormat.RGBA8_UNORM)
        .addAttribute("InstUV1", GpuFormat.RG16_SINT)
        .addAttribute("InstUV2", GpuFormat.RG16_SINT)
        .addAttribute("InstUvRemap", GpuFormat.RGBA32_FLOAT)
        .build();

    private static final Identifier VERTEX_SHADER =
        Identifier.fromNamespaceAndPath("fellesoptimizations", "core/instanced_entity");

    private static final IdentityHashMap<RenderPipeline, RenderPipeline> INSTANCED_BY_BASE = new IdentityHashMap<>();
    private static boolean registered;

    private InstancedEntityPipeline() {}

    public static void registerIfEnabled() {
        if (registered) return;
        if (!dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedModels() && !Boolean.getBoolean("fellesopt.xg5")) {
            return;
        }
        registered = true;
        registerClone(RenderPipelines.ARMOR_CUTOUT_NO_CULL, "pipeline/armor_cutout_no_cull_instanced");
        registerClone(RenderPipelines.ARMOR_CUTOUT_NO_CULL_GLINT, "pipeline/armor_cutout_no_cull_glint_instanced");
        registerClone(RenderPipelines.ARMOR_DECAL_CUTOUT_NO_CULL, "pipeline/armor_decal_cutout_no_cull_instanced");
        registerClone(RenderPipelines.ENTITY_SOLID, "pipeline/entity_solid_instanced");
        registerClone(RenderPipelines.ENTITY_SOLID_GLINT, "pipeline/entity_solid_glint_instanced");
        registerClone(RenderPipelines.ENTITY_CUTOUT, "pipeline/entity_cutout_instanced");
        registerClone(RenderPipelines.ENTITY_CUTOUT_CULL, "pipeline/entity_cutout_cull_instanced");
        registerClone(RenderPipelines.ENTITY_TRANSLUCENT, "pipeline/entity_translucent_instanced");
    }

    private static void registerClone(RenderPipeline base, String path) {
        RenderPipeline.Builder b = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("fellesoptimizations", path))
            .withVertexShader(VERTEX_SHADER)
            .withFragmentShader(base.getShaders().get(ShaderType.FRAGMENT))
            .withVertexBinding(0, STATIC_ENTITY_FORMAT)
            .withVertexBinding(1, ENTITY_INSTANCE_FORMAT)
            .withPrimitiveTopology(base.getPrimitiveTopology())
            .withPolygonMode(base.getPolygonMode())
            .withCull(base.isCull());
        if (base.getDepthStencilState() != null) {
            b.withDepthStencilState(base.getDepthStencilState());
        }
        List<ColorTargetState> targets = base.getColorTargetStates();
        for (int i = 0; i < targets.size(); i++) {
            ColorTargetState ct = targets.get(i);
            if (ct != null) b.withColorTargetState(i, ct);
        }
        for (BindGroupLayout layout : base.getBindGroupLayouts()) {
            b.withBindGroupLayout(layout);
        }
        ShaderDefines defines = base.getShaderDefines();
        for (String flag : defines.flags()) {
            b.withShaderDefine(flag);
        }
        for (Map.Entry<String, String> entry : defines.values().entrySet()) {
            String v = entry.getValue();
            try {
                if (v.contains(".") || v.contains("e") || v.contains("E")) {
                    b.withShaderDefine(entry.getKey(), Float.parseFloat(v));
                } else {
                    b.withShaderDefine(entry.getKey(), Integer.parseInt(v));
                }
            } catch (NumberFormatException ignored) {
                b.withShaderDefine(entry.getKey());
            }
        }
        RenderPipeline instanced = b.build();
        RenderPipelines.registerOptional(instanced);
        INSTANCED_BY_BASE.put(base, instanced);
    }

    /** Returns the instanced {@link CompiledRenderPipeline} matching {@code base}, or {@code null} if unsupported. */
    public static CompiledRenderPipeline compiledFor(RenderPipeline base) {
        RenderPipeline inst = INSTANCED_BY_BASE.get(base);
        if (inst == null) return null;
        return RenderSystem.getCompiledPipelineNullable(inst);
    }

    static boolean verifiedInstanceLayout() {
        if (!registered || INSTANCED_BY_BASE.isEmpty()
                || STATIC_ENTITY_FORMAT.getStepRate() != 0 || STATIC_ENTITY_FORMAT.getVertexSize() != 36
                || ENTITY_INSTANCE_FORMAT.getStepRate() != 1 || ENTITY_INSTANCE_FORMAT.getVertexSize() != 116
                || STATIC_ENTITY_VERTEX_STRIDE != 36 || ENTITY_INSTANCE_STRIDE != 116) return false;
        for (RenderPipeline pipeline : INSTANCED_BY_BASE.values()) {
            if (pipeline.getVertexFormatBinding(0) != STATIC_ENTITY_FORMAT
                    || pipeline.getVertexFormatBinding(1) != ENTITY_INSTANCE_FORMAT
                    || !VERTEX_SHADER.equals(pipeline.getShaders().get(ShaderType.VERTEX))) return false;
        }
        return true;
    }

    public static boolean supports(RenderPipeline base) {
        return INSTANCED_BY_BASE.containsKey(base);
    }
}
