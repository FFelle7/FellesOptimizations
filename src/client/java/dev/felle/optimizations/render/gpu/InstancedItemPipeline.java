package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;

/**
 * Defines and optionally registers the two-buffer instanced item pipeline.
 *
 * <p>Binding 0 holds immutable local baked-quad vertices (24 B/vertex, stepRate 0). Binding 1 holds per-instance affine
 * pose, normal matrix, trusted-normal flag, color, overlay UV1 and light UV2 (100 B/instance, stepRate 1). The fragment
 * stage reuses vanilla {@code core/item} with identical {@code ALPHA_CUTOUT = 0.1f}, depth, color target and culling.
 */
public final class InstancedItemPipeline {
    public static final int STATIC_VERTEX_STRIDE = 24;
    public static final int INSTANCE_STRIDE = 100;

    public static final VertexFormat STATIC_MESH_FORMAT = VertexFormat.builder(0)
        .addAttribute("LocalPos", GpuFormat.RGB32_FLOAT)
        .addAttribute("UV0", GpuFormat.RG32_FLOAT)
        .addAttribute("LocalNormal", GpuFormat.RGBA8_SNORM)
        .build();

    public static final VertexFormat INSTANCE_FORMAT = VertexFormat.builder(1)
        .addAttribute("PoseRow0", GpuFormat.RGBA32_FLOAT)
        .addAttribute("PoseRow1", GpuFormat.RGBA32_FLOAT)
        .addAttribute("PoseRow2", GpuFormat.RGBA32_FLOAT)
        .addAttribute("NormRow0", GpuFormat.RGBA32_FLOAT)
        .addAttribute("NormRow1", GpuFormat.RGB32_FLOAT)
        .addAttribute("NormRow2", GpuFormat.RGB32_FLOAT)
        .addAttribute("InstColor", GpuFormat.RGBA8_UNORM)
        .addAttribute("InstUV1", GpuFormat.RG16_SINT)
        .addAttribute("InstUV2", GpuFormat.RG16_SINT)
        .build();

    private static volatile RenderPipeline itemCutoutInstanced;
    private static volatile RenderPipeline itemCutoutGlintInstanced;

    private InstancedItemPipeline() {}

    public static RenderPipeline ensureRegistered() {
        RenderPipeline existing = itemCutoutInstanced;
        if (existing != null) return existing;
        synchronized (InstancedItemPipeline.class) {
            if (itemCutoutInstanced != null) return itemCutoutInstanced;
            itemCutoutInstanced = registerClone(RenderPipelines.ITEM_CUTOUT, "pipeline/item_cutout_instanced");
            itemCutoutGlintInstanced = registerClone(RenderPipelines.ITEM_CUTOUT_GLINT, "pipeline/item_cutout_glint_instanced");
            return itemCutoutInstanced;
        }
    }

    private static RenderPipeline registerClone(RenderPipeline base, String path) {
        RenderPipeline.Builder b = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("fellesoptimizations", path))
            .withVertexShader(Identifier.fromNamespaceAndPath("fellesoptimizations", "core/instanced_item"))
            .withFragmentShader(base.getShaders().get(ShaderType.FRAGMENT))
            .withVertexBinding(0, STATIC_MESH_FORMAT)
            .withVertexBinding(1, INSTANCE_FORMAT)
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
        return RenderPipelines.registerOptional(b.build());
    }

    public static CompiledRenderPipeline compiledOrNull() {
        RenderPipeline pipeline = itemCutoutInstanced;
        if (pipeline == null) return null;
        return RenderSystem.getCompiledPipelineNullable(pipeline);
    }

    public static CompiledRenderPipeline compiledGlintOrNull() {
        RenderPipeline pipeline = itemCutoutGlintInstanced;
        if (pipeline == null) return null;
        return RenderSystem.getCompiledPipelineNullable(pipeline);
    }
}
