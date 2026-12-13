package dev.felle.optimizations.render;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;

/**
 * Item quads in the world pass. Render thread only.
 *
 * <p>{@code item_backface_culling}: the item pipelines keep back-face culling on, so the GPU discards every quad that
 * faces away from the camera. Those are skipped before their vertices are built. A quad is skipped only when the
 * camera (the pose origin) is more than {@link CubeCulling#MARGIN} blocks behind its plane, and only when its winding
 * agrees with its stated face direction.
 *
 * <p>{@code distant_item_detail}: flat "generated" item models (a front, a back and one thin edge quad per pixel step)
 * further than {@code distant_detail_distance} blocks keep only their front and back.
 */
public final class ItemFaces {
    public static long quadsCulled, quadsSimplified;
    private record Detail(List<BakedQuad> source, List<BakedQuad> retained) {}
    private static final Detail[] DETAIL = new Detail[256];
    // ItemQuads.split freezes vanilla baked lists using List.copyOf. Custom mutable lists are evaluated afresh.
    private static final Class<?> BAKED_LIST = List.of(1, 2, 3).getClass();

    private ItemFaces() {}

    public static ItemFacePlanes prepare(ItemFeatureRenderer.Submit submit) {
        if (!Features.ITEM_BACKFACE_CULLING.active() || !RenderSystem.isRenderingLevel) return null;
        try {
            if (submit.displayContext() == ItemDisplayContext.GUI || IrisCompat.alternateEntityPass()) return null;
            Matrix4f pose = submit.pose().pose();
            if (!pose.isAffine() || !pose.isFinite() || submit.quads().isEmpty()) return null;
            return new ItemFacePlanes(pose);
        } catch (Throwable t) {
            Features.ITEM_BACKFACE_CULLING.fail("item pose", t);
            return null;
        }
    }

    public static boolean draw(ItemFacePlanes planes, BakedQuad quad, RenderType type) {
        if (planes == null) return true;
        try {
            if (!type.pipeline().isCull() || !planes.hides(quad)) return true;
            quadsCulled++;
            return false;
        } catch (Throwable t) {
            Features.ITEM_BACKFACE_CULLING.fail("item faces", t);
            return true;
        }
    }

    /** Filter before vanilla resolves material, tint and vertex builder for each omitted edge. */
    public static List<BakedQuad> distantQuads(ItemFeatureRenderer.Submit submit, List<BakedQuad> quads) {
        if (!Features.DISTANT_ITEM_DETAIL.active()) return quads;
        try {
            if (submit.displayContext() == ItemDisplayContext.GUI || submit.displayContext().firstPerson()) return quads;
            Matrix4f m = submit.pose().pose();
            double limit = Setting.DISTANT_DETAIL_DISTANCE.get();
            if (m.m30() * m.m30() + m.m31() * m.m31() + m.m32() * m.m32() <= limit * limit) return quads;
            // Another mixin may supply a transformed list. Only simplify a model whose complete input is known.
            if (quads != submit.quads()) return quads;
            List<BakedQuad> result = frontAndBack(quads);
            quadsSimplified += quads.size() - result.size();
            return result;
        } catch (Throwable t) {
            Features.DISTANT_ITEM_DETAIL.fail("distant items", t);
            return quads;
        }
    }

    static List<BakedQuad> frontAndBack(List<BakedQuad> quads) {
        if (quads.size() < 3) return quads;
        boolean cacheable = quads.getClass() == BAKED_LIST;
        int hash = System.identityHashCode(quads);
        int slot = (hash ^ (hash >>> 16)) & (DETAIL.length - 1);
        Detail entry = DETAIL[slot];
        if (cacheable && entry != null && entry.source == quads) return entry.retained;
        List<BakedQuad> result = quads;
        if (computeFlat(quads)) {
            List<BakedQuad> kept = new ArrayList<>(2);
            for (BakedQuad quad : quads) {
                if (quad.direction() == Direction.NORTH || quad.direction() == Direction.SOUTH) kept.add(quad);
            }
            if (kept.size() != quads.size()) result = List.copyOf(kept);
        }
        if (cacheable) DETAIL[slot] = new Detail(quads, result);
        return result;
    }

    static boolean computeFlat(List<BakedQuad> quads) {
        if (quads.size() < 3) return false;
        final float lo = 7.5f / 16f - 1.0e-4f, hi = 8.5f / 16f + 1.0e-4f;
        int faces = 0;
        for (BakedQuad q : quads) {
            for (int i = 0; i < 4; i++) {
                float z = q.position(i).z();
                if (z < lo || z > hi) return false;
            }
            if (q.direction() == Direction.NORTH || q.direction() == Direction.SOUTH) faces++;
        }
        return faces >= 2;
    }

    public static void clear() { Arrays.fill(DETAIL, null); }
}
