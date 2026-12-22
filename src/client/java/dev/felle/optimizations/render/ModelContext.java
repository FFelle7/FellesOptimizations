package dev.felle.optimizations.render;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.Features;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;

/**
 * The model submission currently being turned into vertices ({@code ModelFeatureRenderer.prepareModel}). Render
 * thread only. When nothing qualifies, {@link #skipEmpty} and {@link #cullBackFaces} are both false and the cube
 * hooks do nothing.
 */
public final class ModelContext {
    /** Cubes fully transparent in this texture may be skipped. */
    static boolean skipEmpty;
    /** Far faces of cubes fully opaque in this texture may be skipped. */
    static boolean cullBackFaces;
    static TextureOpacity.AlphaMap map = TextureOpacity.UNKNOWN;

    private ModelContext() {}

    public static void begin(ModelFeatureRenderer.Submit<?> submit) {
        skipEmpty = cullBackFaces = false;
        boolean empty = Features.EMPTY_CUBE_SKIP.active(), backFaces = false;
        if (!empty && !backFaces) return;
        try {
            if (submit.uvMapping() != null || submit.sheetedDecalPose() != null) return;
            RenderTypeInfo info = RenderTypeInfo.of(submit.renderType());
            if (info.texture == null || info.outline) return;
            // With improved transparency, blended entity layers use order-independent transparency, where hidden
            // fragments still contribute. Stay out of blended layers then.
            if (info.blending && Minecraft.getInstance().options.improvedTransparency().get()) return;
            if (IrisCompat.alternateEntityPass()) return;
            map = TextureOpacity.mapFor(info.texture);
            if (map == TextureOpacity.UNKNOWN) return;
            skipEmpty = empty && info.alphaCutout;
            // Back faces: only in the world pass, where the camera sits at the origin of the pose, with an opaque tint.
            cullBackFaces = backFaces && RenderSystem.isRenderingLevel && (submit.tintedColor() >>> 24) == 0xFF;
        } catch (Throwable t) {
            skipEmpty = cullBackFaces = false;
            Features.MODEL_CONTEXT.fail("model context", t);
        }
    }

    public static void end() {
        CubeCulling.faceMask = CubeCulling.ALL_FACES;
        skipEmpty = cullBackFaces = false;
        map = TextureOpacity.UNKNOWN;
    }
}
