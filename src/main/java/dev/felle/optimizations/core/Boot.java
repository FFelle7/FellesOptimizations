package dev.felle.optimizations.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Startup decisions, taken once by the mixin gate before any game class loads: read the config, check the
 * crash guard and find conflicting mods. Must not reference Minecraft classes.
 */
public final class Boot {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");

    private static boolean done;
    private static boolean safeMode;
    private static Path configFile;
    private static FeatureConfig config;
    private static CrashGuard crashGuard;

    private Boot() {}

    /** Result of the boot decision for one feature. */
    public record Decision(boolean enabled, String conflictMod, boolean safeModeBlocked) {}

    /** Pure decision logic, shared by the game and the tests. */
    public static Decision decide(Feature feature, FeatureConfig config, Predicate<String> modLoaded, boolean safeMode) {
        String conflict = null;
        for (String mod : feature.conflicts) {
            if (modLoaded.test(mod)) { conflict = mod; break; }
        }
        boolean blocked = safeMode && feature.tier != Tier.SAFE;
        return new Decision(config.enabled(feature), conflict, blocked);
    }

    /** Runs the boot sequence once. Safe to call from several mixin configs. */
    public static synchronized void init(Path configDir, Predicate<String> modLoaded) {
        if (done) return;
        done = true;
        configFile = configDir.resolve("fellesoptimizations.json");
        config = FeatureConfig.load(configFile);
        if (config.loadProblem() != null) {
            LOG.warn("FellesOptimizations: {} was unreadable ({}); using defaults and keeping the old file as .broken", configFile, config.loadProblem());
        }
        crashGuard = new CrashGuard(configDir.resolve("fellesoptimizations.boot"));
        boolean previousFailed = crashGuard.begin();
        safeMode = previousFailed || Boolean.getBoolean("fellesoptimizations.safe");
        if (previousFailed) {
            LOG.warn("FellesOptimizations: the previous launch (started {}) did not reach the menu. Starting with SAFE features only.",
                crashGuard.previousStartedAt());
        } else if (safeMode) {
            LOG.warn("FellesOptimizations: safe mode requested with -Dfellesoptimizations.safe=true. Starting with SAFE features only.");
        }
        for (Feature f : Features.ALL) {
            Decision d = decide(f, config, modLoaded, safeMode);
            f.boot(d.enabled(), d.conflictMod(), d.safeModeBlocked());
            if (d.conflictMod() != null) LOG.info("FellesOptimizations: {} stands down because {} is installed", f.id, d.conflictMod());
        }
        for (Setting s : Setting.ALL) s.set(config.setting(s));
        try {
            config.save(configFile, Features.ALL);
        } catch (IOException e) {
            LOG.warn("FellesOptimizations: could not write {}", configFile, e);
        }
    }

    public static boolean safeMode() { return safeMode; }

    public static CrashGuard crashGuard() { return crashGuard; }

    /** Stores a user change from the options page or a command, then saves the file. */
    public static synchronized void persist(Feature feature, boolean on) {
        if (config == null) return;
        config.set(feature.id, on);
        try {
            config.save(configFile, Features.ALL);
        } catch (IOException e) {
            LOG.warn("FellesOptimizations: could not save {}", configFile, e);
        }
    }

    public static boolean configured(Feature feature) { return config == null ? feature.tier.defaultOn : config.enabled(feature); }

    /** Changes a number setting now and saves it. Returns the stored (clamped) value. */
    public static synchronized int persistSetting(Setting setting, int value) {
        int stored = setting.set(value);
        if (config == null) return stored;
        config.setSetting(setting.key, stored);
        try {
            config.save(configFile, Features.ALL);
        } catch (IOException e) {
            LOG.warn("FellesOptimizations: could not save {}", configFile, e);
        }
        return stored;
    }

    /** The directory holding {@code fellesoptimizations.json}, or null before boot. */
    public static Path configDir() { return configFile == null ? null : configFile.getParent(); }

    public static List<Feature> features() { return Features.ALL; }
}
