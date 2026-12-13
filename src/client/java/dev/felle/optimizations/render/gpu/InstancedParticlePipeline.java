package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * Defines and optionally registers the two-buffer GPU-expanded instanced particle pipelines
 * (opaque and classic non-OIT translucent).
 *
 * <p>Binding 0 holds 4 static unit-quad corners (16 B/vertex, stepRate 0). Binding 1 holds one 56-byte particle
 * instance (stepRate 1), matching {@code QuadParticleRenderState.Storage} and cutting dynamic vertex bandwidth by 50%.
 */
public final class InstancedParticlePipeline {
    public static final int STATIC_VERTEX_STRIDE = 16;
    public static final int INSTANCE_STRIDE = 56;

    public static final VertexFormat STATIC_QUAD_FORMAT = VertexFormat.builder(0)
        .addAttribute("CornerXY", GpuFormat.RG32_FLOAT)
        .addAttribute("UVSelect", GpuFormat.RG32_FLOAT)
        .build();

    public static final VertexFormat INSTANCE_FORMAT = VertexFormat.builder(1)
        .addAttribute("InstPos", GpuFormat.RGB32_FLOAT)
        .addAttribute("InstRot", GpuFormat.RGBA32_FLOAT)
        .addAttribute("InstScale", GpuFormat.R32_FLOAT)
        .addAttribute("InstUVBounds", GpuFormat.RGBA32_FLOAT)
        .addAttribute("InstColor", GpuFormat.RGBA8_UNORM)
        .addAttribute("InstUV2", GpuFormat.RG16_SINT)
        .build();

    private static volatile RenderPipeline opaqueInstanced;
    private static volatile RenderPipeline translucentInstanced;

    private InstancedParticlePipeline() {}

    public static void ensureRegistered() {
        if (opaqueInstanced != null && translucentInstanced != null) return;
        synchronized (InstancedParticlePipeline.class) {
            if (opaqueInstanced == null) {
                opaqueInstanced = RenderPipelines.registerOptional(
                    RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                        .withLocation(Identifier.fromNamespaceAndPath("fellesoptimizations", "pipeline/opaque_particle_instanced"))
                        .withVertexShader(Identifier.fromNamespaceAndPath("fellesoptimizations", "core/instanced_particle"))
                        .withFragmentShader("core/particle")
                        .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
                        .withVertexBinding(0, STATIC_QUAD_FORMAT)
                        .withVertexBinding(1, INSTANCE_FORMAT)
                        .withPrimitiveTopology(PrimitiveTopology.QUADS)
                        .withDepthStencilState(DepthStencilState.DEFAULT)
                        .withColorTargetState(ColorTargetState.DEFAULT)
                        .build());
            }
            if (translucentInstanced == null) {
                translucentInstanced = RenderPipelines.registerOptional(
                    RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                        .withLocation(Identifier.fromNamespaceAndPath("fellesoptimizations", "pipeline/translucent_particle_instanced"))
                        .withVertexShader(Identifier.fromNamespaceAndPath("fellesoptimizations", "core/instanced_particle"))
                        .withFragmentShader("core/particle")
                        .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
                        .withVertexBinding(0, STATIC_QUAD_FORMAT)
                        .withVertexBinding(1, INSTANCE_FORMAT)
                        .withPrimitiveTopology(PrimitiveTopology.QUADS)
                        .withDepthStencilState(DepthStencilState.DEFAULT)
                        .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                        .build());
            }
        }
    }

    public static CompiledRenderPipeline compiledOpaqueOrNull() {
        RenderPipeline p = opaqueInstanced;
        return p == null ? null : RenderSystem.getCompiledPipelineNullable(p);
    }

    public static CompiledRenderPipeline compiledTranslucentOrNull() {
        RenderPipeline p = translucentInstanced;
        return p == null ? null : RenderSystem.getCompiledPipelineNullable(p);
    }
}
