package dev.felle.optimizations.core;

import java.util.Locale;

/** Detects Lunar Client. Same probe as FellesVisuals' {@code MenuSettings.detectLunar()}. */
public final class LunarEnv {
    private static Boolean lunar;

    private LunarEnv() {}

    public static boolean onLunar() {
        if (lunar == null) lunar = detect();
        return lunar;
    }

    private static boolean detect() {
        if (Boolean.getBoolean("fellesoptimizations.pretendLunar")) return true;
        ClassLoader loader = LunarEnv.class.getClassLoader();
        for (String probe : new String[] {"com.moonsworth.lunar.genesis.Genesis", "com.moonsworth.lunar.genesis.ClientGameBootstrap"}) {
            try {
                Class.forName(probe, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // not this one
            }
        }
        String launch = (System.getProperty("sun.java.command", "") + " " + System.getProperty("java.class.path", "")).toLowerCase(Locale.ROOT);
        return launch.contains("lunarclient") || launch.contains("ichor") || launch.contains("com.moonsworth");
    }
}
