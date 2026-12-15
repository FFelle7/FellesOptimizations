package dev.felle.optimizations.compat;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Sets FellesVisuals' matching graphics rung when it is installed, by name, so neither mod needs the other. Every call
 * answers null when FellesVisuals is absent or does not have the call.
 */
public final class VisualsBridge {
    private VisualsBridge() {}

    public static String apply(String tierName) { return call("visualsOnly", tierName); }

    public static String undo() { return call("undoVisualsOnly", null); }

    private static String call(String method, String argument) {
        if (!FabricLoader.getInstance().isModLoaded("fellesvisuals")) return null;
        try {
            Class<?> tiers = Class.forName("dev.felle.visuals.GraphicsTiers");
            Object result = argument == null ? tiers.getMethod(method).invoke(null) : tiers.getMethod(method, String.class).invoke(null, argument);
            return result instanceof String text ? text : null;
        } catch (ReflectiveOperationException | LinkageError error) {
            return null;
        }
    }
}
