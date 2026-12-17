package dev.felle.optimizations.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.CustomValue;

/** Loader identity selects a contract. Module state belongs to this frame, never to the class loader. */
public final class FakeHaxCompat {
    static final String KEY = "fellesoptimizations:occlusion";
    private static final String XRAY = "fakehax.systems.modules.render.Xray";
    private static final String MODULES = "fakehax.systems.modules.Modules";
    private static final class Holder {
        static final Probe PROBE = resolve();
    }
    private FakeHaxCompat() {}

    public static boolean cullingInhibited() { return Holder.PROBE.inhibited(); }
    public static String status() { return Holder.PROBE.status; }

    private static Probe resolve() {
        var loader = FabricLoader.getInstance();
        var provider = loader.getModContainer("fakehax");
        var addon = loader.getModContainer("fellesfakehax");
        if (provider.isEmpty()) return detect("", "", addon.isPresent(), FakeHaxCompat.class.getClassLoader());
        var meta = provider.get().getMetadata();
        var owner = meta.getId();
        var contract = addon.isPresent() ? addon.get().getMetadata().getCustomValue(KEY) : meta.getCustomValue(KEY);
        String value = contract == null ? "" : contract.getType() == CustomValue.CvType.STRING ? contract.getAsString() : "invalid";
        return detect(owner, value, addon.isPresent(), FakeHaxCompat.class.getClassLoader());
    }

    static Probe detect(String owner, String contract, boolean addon, ClassLoader loader) {
        if (owner.isEmpty()) return new Probe(addon, addon ? "missing host" : "absent");
        if (!owner.equals("fakehax") && !owner.equals("fclient")) return new Probe(true, "unknown provider");
        boolean opaque = !addon && contract.equals("opaque-v1");
        if (!opaque && !contract.isEmpty() && !contract.equals("fakehax-xray-v1"))
            return new Probe(true, "unsupported contract");
        // An older companion may add Xray even when the host only provides the shared module API.
        if (opaque && loader.getResource(XRAY.replace('.', '/') + ".class") == null)
            return new Probe(false, "opaque-v1");
        try {
            Class<?> type = Class.forName(MODULES, false, loader);
            Class<?> xray = Class.forName(XRAY, false, loader);
            Class<?> module = Class.forName("fakehax.systems.modules.Module", false, loader);
            if (!module.isAssignableFrom(xray)) return new Probe(true, "unexpected Xray type");
            var lookup = MethodHandles.publicLookup();
            var get = lookup.findStatic(type, "get", MethodType.methodType(type)).asType(MethodType.methodType(Object.class));
            var find = lookup.findVirtual(type, "get", MethodType.methodType(module, Class.class))
                .asType(MethodType.methodType(Object.class, Object.class, Class.class));
            var active = lookup.findVirtual(module, "isActive", MethodType.methodType(boolean.class))
                .asType(MethodType.methodType(boolean.class, Object.class));
            return new Probe(get, find, active, xray);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return new Probe(true, "unsupported API " + e.getClass().getSimpleName());
        }
    }

    static final class Probe {
        private final MethodHandle registry, find, active;
        private final Class<?> capability;
        private final boolean blocked;
        String status;

        Probe(boolean blocked, String status) {
            this.blocked = blocked;
            this.status = status;
            registry = find = active = null;
            capability = null;
        }

        Probe(MethodHandle registry, MethodHandle find, MethodHandle active, Class<?> capability) {
            this.registry = registry;
            this.find = find;
            this.active = active;
            this.capability = capability;
            blocked = true;
            status = "not queried";
        }

        boolean inhibited() {
            if (registry == null) return blocked;
            try {
                Object modules = registry.invokeExact();
                Object module = modules == null ? null : find.invokeExact(modules, capability);
                if (module == null) {
                    status = "awaiting Xray registration";
                    return true;
                }
                boolean on = (boolean) active.invokeExact(module);
                status = on ? "Xray active" : "Xray inactive";
                return on;
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                status = "Xray query failed";
                return true;
            }
        }
    }
}
