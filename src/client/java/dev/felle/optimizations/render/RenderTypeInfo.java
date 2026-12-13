package dev.felle.optimizations.render;

import dev.felle.optimizations.mixin.render.modelcontext.RenderSetupAccessor;
import dev.felle.optimizations.mixin.render.modelcontext.RenderTypeAccessor;
import dev.felle.optimizations.mixin.render.modelcontext.TextureBindingAccessor;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

/**
 * What the cube features need to know about a render type: its main texture ({@code Sampler0}), whether its pipeline
 * discards transparent texels ({@code ALPHA_CUTOUT}) and whether it culls back faces. Cached per render type
 * (render types are memoized by vanilla). Render thread only.
 */
public final class RenderTypeInfo {
    public final Identifier texture;
    public final boolean alphaCutout;
    public final boolean cull;
    public final boolean blending;
    /** Glowing-outline layers: drawn into the outline target with their own rules; the cube features stay out. */
    public final boolean outline;
    private static final Map<RenderType, RenderTypeInfo> CACHE = new IdentityHashMap<>();
    private static final RenderTypeInfo NONE = new RenderTypeInfo(null, false, false, true, true);

    private RenderTypeInfo(Identifier texture, boolean alphaCutout, boolean cull, boolean blending, boolean outline) {
        this.texture = texture;
        this.alphaCutout = alphaCutout;
        this.cull = cull;
        this.blending = blending;
        this.outline = outline;
    }

    public static RenderTypeInfo of(RenderType type) {
        RenderTypeInfo info = CACHE.get(type);
        if (info == null) {
            info = compute(type);
            if (CACHE.size() >= 1024) CACHE.clear();
            CACHE.put(type, info);
        }
        return info;
    }

    private static RenderTypeInfo compute(RenderType type) {
        try {
            var pipeline = type.pipeline();
            boolean cutout = pipeline.getShaderDefines().values().containsKey("ALPHA_CUTOUT");
            Object setup = ((RenderTypeAccessor) (Object) type).fellesopt$state();
            Map<String, ?> textures = ((RenderSetupAccessor) setup).fellesopt$textures();
            Object binding = textures == null ? null : textures.get("Sampler0");
            Identifier texture = binding == null ? null : ((TextureBindingAccessor) binding).fellesopt$location();
            return new RenderTypeInfo(texture, cutout, pipeline.isCull(), type.hasBlending(), type.isOutline());
        } catch (Throwable t) {
            return NONE;
        }
    }

    public static void clear() { CACHE.clear(); }
}
