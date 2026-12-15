package dev.felle.optimizations.compat;

import dev.felle.optimizations.render.gpu.GpuLane;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Optional Iris check through its public API ({@code net.irisshaders.iris.api.v0.IrisApi}), by reflection so Iris is
 * never required. The CPU face-skipping features assume the camera sits at the origin of the world pass; a shader pack
 * (shadow pass, custom passes) breaks that assumption, so they stand down whenever a pack is active.
 */
public final class IrisCompat {
    private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("iris");
    private static Object api;
    private static MethodHandle shaderPackInUse, shadowPass;
    private static boolean broken;

    private IrisCompat() {}

    /** True when Iris may be rendering with a shader pack, or when we cannot tell. */
    public static boolean shadersMayBeActive() {
        if (!PRESENT) return false;
        if (broken) return true;
        try {
            if (api == null) init();
            return (boolean) shaderPackInUse.invoke(api) || (boolean) shadowPass.invoke(api);
        } catch (Throwable t) {
            broken = true;
            return true;
        }
    }

    /** Sibling shadow or reflection passes change the view even when Iris has no shader pack. */
    public static boolean alternateEntityPass() {
        if (shadersMayBeActive()) return true;
        if (!SiblingAlternatePass.PRESENT) return false;
        if (SiblingAlternatePass.BROKEN) return true;
        try {
            MethodHandle sun = SiblingAlternatePass.SUN_SHADOWS;
            if (sun != null && (boolean) sun.invokeExact()) return true;
            MethodHandle refl = SiblingAlternatePass.ENTITY_REFLECTIONS;
            if (refl != null && (boolean) refl.invokeExact()) return true;
            // The mirrored frame is also drawn outside the submit phase the probe above covers.
            MethodHandle mirrored = SiblingAlternatePass.REFLECTION_DRAWING;
            if (mirrored != null && (boolean) mirrored.invokeExact()) return true;
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Whether GPU instancing must stand down for a lane. A sibling lane expects its own pass to be running, so only a
     * shader pack or the other sibling pass blocks it.
     */
    public static boolean instancingBlocked(GpuLane lane) {
        if (lane == GpuLane.MAIN) return alternateEntityPass();
        if (shadersMayBeActive()) return true;
        if (!SiblingAlternatePass.PRESENT) return false;
        if (SiblingAlternatePass.BROKEN) return true;
        try {
            MethodHandle other = lane == GpuLane.SUN_SHADOW
                ? SiblingAlternatePass.ENTITY_REFLECTIONS : SiblingAlternatePass.SUN_SHADOWS;
            return other != null && (boolean) other.invokeExact();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static final class SiblingAlternatePass {
        static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("fellesvisuals");
        static final boolean BROKEN;
        static final MethodHandle SUN_SHADOWS;
        static final MethodHandle ENTITY_REFLECTIONS;
        static final MethodHandle REFLECTION_DRAWING;

        static {
            MethodHandle sun = null;
            MethodHandle refl = null;
            MethodHandle mirrored = null;
            boolean broken = false;
            if (PRESENT) {
                ProbeResult r1 = findOptionalProbe("dev.felle.visuals.lighting.SunShadows", "castingEntities");
                ProbeResult r2 = findOptionalProbe("dev.felle.visuals.pvp.EntityReflections", "rendering");
                sun = r1.handle;
                refl = r2.handle;
                // Absent in older FellesVisuals; that only means no reflection lane and no extra stand-down.
                mirrored = findOptionalProbe("dev.felle.visuals.pvp.EntityReflections", "drawing").handle;
                broken = r1.broken || r2.broken;
            }
            SUN_SHADOWS = sun;
            ENTITY_REFLECTIONS = refl;
            REFLECTION_DRAWING = mirrored;
            BROKEN = broken;
        }

        private record ProbeResult(MethodHandle handle, boolean broken) {}

        private static ProbeResult findOptionalProbe(String className, String methodName) {
            Class<?> type;
            try {
                type = Class.forName(className, false, IrisCompat.class.getClassLoader());
            } catch (ClassNotFoundException absent) {
                return new ProbeResult(null, false);
            } catch (LinkageError error) {
                return new ProbeResult(null, true);
            }
            try {
                MethodHandle h = MethodHandles.publicLookup()
                    .findStatic(type, methodName, MethodType.methodType(boolean.class));
                return new ProbeResult(h, false);
            } catch (ReflectiveOperationException | LinkageError error) {
                return new ProbeResult(null, true);
            }
        }
    }

    private static void init() throws Throwable {
        Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        api = lookup.findStatic(type, "getInstance", MethodType.methodType(type)).invoke();
        shaderPackInUse = lookup.findVirtual(type, "isShaderPackInUse", MethodType.methodType(boolean.class));
        shadowPass = lookup.findVirtual(type, "isRenderingShadowPass", MethodType.methodType(boolean.class));
    }
}
