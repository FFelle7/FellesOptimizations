package dev.felle.optimizations.compat;

import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;

/** Optional public-method reflection only; no FakeHax classes are bundled or required. */
public final class FakeHaxCompat {
    private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("fakehax");
    private static Method getModules, isActive;
    private static Class<?> xrayClass;

    private FakeHaxCompat() {}

    /** Opaque block data cannot describe the scene while Xray makes those blocks transparent. Render thread. */
    public static boolean cullingInhibited() throws ReflectiveOperationException {
        if (!PRESENT) return false;
        if (getModules == null) {
            Class<?> modules = Class.forName("fakehax.systems.modules.Modules");
            xrayClass = Class.forName("fakehax.systems.modules.render.Xray");
            isActive = modules.getMethod("isActive", Class.class);
            getModules = modules.getMethod("get");
        }
        Object modules = getModules.invoke(null);
        return modules == null || (Boolean) isActive.invoke(modules, xrayClass);
    }
}
