package dev.felle.optimizations.render.gpu;

import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.ExperimentalFlags;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;

/**
 * Says which {@link GpuLane}, if any, the currently executing {@link FeatureRenderDispatcher#prepareFrame} call
 * belongs to: the game renderer's own dispatcher, or one of FellesVisuals' non-nested sibling passes, the sun shadows
 * or the mirrored reflections (whose mirrored pose and flipped projection keep the usual winding, as in vanilla's path).
 *
 * <p>Any other auxiliary dispatcher gets no lane, so it never touches instanced frame state.
 */
public final class GpuDispatcherScope {
    private static final int MAX_DEPTH = 16;
    private static final GpuLane[] LANES = new GpuLane[MAX_DEPTH];
    private static final MethodHandle ENTITY_SUN_SHADOWS_RENDERING = resolveProbe("dev.felle.visuals.lighting.EntitySunShadows", "rendering");
    private static final MethodHandle ENTITY_REFLECTIONS_DRAWING = resolveProbe("dev.felle.visuals.pvp.EntityReflections", "drawing");
    private static int depth;
    private static long mainPrepares;
    private static long shadowPrepares;
    private static long reflectionPrepares;
    private static long auxiliaryPrepares;

    private GpuDispatcherScope() {}

    private static MethodHandle resolveProbe(String type, String method) {
        try {
            Class<?> cls = Class.forName(type);
            return MethodHandles.publicLookup().findStatic(cls, method, MethodType.methodType(boolean.class));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean probe(MethodHandle handle) {
        if (handle == null) return false;
        try {
            return (boolean) handle.invokeExact();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static long mainPrepares() { return mainPrepares; }
    public static long shadowPrepares() { return shadowPrepares; }
    public static long reflectionPrepares() { return reflectionPrepares; }
    public static long auxiliaryPrepares() { return auxiliaryPrepares; }

    /** The admission rule on its own, so it can be tested without a client. */
    public static GpuLane selectLane(boolean mainDispatcher, int nesting, GpuLane siblingPass, boolean siblingAllowed) {
        if (mainDispatcher) return GpuLane.MAIN;
        return nesting == 0 && siblingAllowed ? siblingPass : null;
    }

    public static void enterPrepare(FeatureRenderDispatcher dispatcher) {
        Minecraft mc = Minecraft.getInstance();
        boolean isMain = mc != null && mc.gameRenderer != null && dispatcher == mc.gameRenderer.featureRenderDispatcher();
        GpuLane sibling = null;
        if (!isMain && depth == 0) {
            if (probe(ENTITY_SUN_SHADOWS_RENDERING)) sibling = GpuLane.SUN_SHADOW;
            else if (probe(ENTITY_REFLECTIONS_DRAWING)) sibling = GpuLane.REFLECTION;
        }
        boolean allowed = sibling != null
            && (sibling == GpuLane.SUN_SHADOW ? ExperimentalFlags.gpuInstancedShadows() : ExperimentalFlags.gpuInstancedReflections())
            && !IrisCompat.instancingBlocked(sibling);
        GpuLane lane = selectLane(isMain, depth, sibling, allowed);
        if (lane == GpuLane.MAIN) mainPrepares++;
        else if (lane == GpuLane.SUN_SHADOW) shadowPrepares++;
        else if (lane == GpuLane.REFLECTION) reflectionPrepares++;
        else auxiliaryPrepares++;
        if (depth < MAX_DEPTH) {
            LANES[depth] = lane;
        }
        depth++;
    }

    public static void exitPrepare() {
        if (depth > 0) {
            depth--;
        }
    }

    /** The lane of the innermost prepare in progress, or {@code null} outside one and for unadmitted dispatchers. */
    public static GpuLane activeLane() {
        return depth > 0 && depth <= MAX_DEPTH ? LANES[depth - 1] : null;
    }
}
