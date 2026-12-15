package dev.felle.optimizations.core;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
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
    private static volatile boolean configWritable;
    private static Path configFile;
    private static volatile FeatureConfig config;
    private static CrashGuard crashGuard;
    private static volatile Set<String> disabledParticles = Set.of();

    private Boot() {}

    /** Result of the boot decision for one feature. */
    public record Decision(boolean enabled, String conflictMod, boolean safeModeBlocked) {}

    /** Pure decision logic, shared by the game and the tests. */
    public static Decision decide(Feature feature, FeatureConfig config, Predicate<String> modLoaded, boolean safeMode) {
        String conflict = null;
        for (String mod : feature.conflicts) {
            if (modLoaded.test(mod)) { conflict = mod; break; }
        }
        boolean blocked = safeMode && feature != Features.DIAGNOSTICS;
        return new Decision(config.enabled(feature), conflict, blocked);
    }

    /** Runs the boot sequence once. Safe to call from several mixin configs. */
    public static synchronized void init(Path configDir, Predicate<String> modLoaded) {
        init(configDir, modLoaded, false);
    }

    public static synchronized void init(Path configDir, Predicate<String> modLoaded, boolean dedicated) {
        if (done) return;
        done = true;
        configFile = configDir.resolve(dedicated ? "fellesoptimizations-server.json" : "fellesoptimizations.json");
        config = FeatureConfig.loadPreserving(configFile);
        configWritable = config.loadProblem() == null && SettingsFiles.writable(configFile);
        if (config.loadProblem() != null) {
            LOG.warn("FellesOptimizations: {} was unreadable ({}). Using defaults for this launch and preserving the original file", configFile, config.loadProblem());
        }
        crashGuard = new CrashGuard(configDir.resolve(dedicated ? "fellesoptimizations-server.boot" : "fellesoptimizations.boot"));
        boolean previousFailed = crashGuard.begin();
        safeMode = previousFailed || Boolean.getBoolean("fellesoptimizations.safe");
        if (previousFailed) {
            LOG.warn("FellesOptimizations: the previous launch (started {}) did not complete startup. Optional hooks disabled for this launch.",
                crashGuard.previousStartedAt());
        } else if (safeMode) {
            LOG.warn("FellesOptimizations: safe mode requested with -Dfellesoptimizations.safe=true. Optional hooks disabled for this launch.");
        }
        if (!safeMode && !dedicated && config.loadProblem() == null && !config.hasLosslessMigration()) {
            try {
                if (!configWritable) throw new IOException("Migration source is read-only");
                if (Files.isRegularFile(configFile)) {
                    snapshotBeforeMigration();
                    if (!config.currentOnDisk(migrationSnapshot())) throw new IOException("Migration source changed during snapshot");
                    config.bindMigrationBackup(SettingsFiles.digest(Files.readAllBytes(migrationSnapshot())));
                } else {
                    config.bindMigrationBackup("none");
                }
                config.selectLossless();
                config.saveReplacing(configFile, config);
            } catch (IOException | RuntimeException error) {
                LOG.warn("Could not save the lossless migration. Using lossless defaults for this launch.", error);
                config = FeatureConfig.parse("{}", false);
                configWritable = false;
            }
        }
        for (Feature f : Features.ALL) {
            Decision d = decide(f, config, modLoaded, safeMode);
            f.boot(d.enabled(), d.conflictMod(), d.safeModeBlocked());
            if (d.conflictMod() != null) LOG.info("FellesOptimizations: {} stands down because {} is installed", f.id, d.conflictMod());
        }
        for (Setting s : Setting.ALL) s.set(config.setting(s));
        for (EffectSetting s : EffectSetting.ALL) s.set(safeMode || config.effect(s));
        disabledParticles = safeMode ? Set.of() : config.disabledParticles();
        ExperimentalFlags.loadFromConfig(config.experimental());
        if (ExperimentalFlags.anyEnabled()) {
            LOG.info("FellesOptimizations experimental client flags enabled: {}", ExperimentalFlags.summary());
        }
        if (ExperimentalFlags.anyServerEnabled()) {
            LOG.info("FellesOptimizations experimental server flags enabled: {}", ExperimentalFlags.serverSummary());
        }
        try {
            if (configWritable && !safeMode && dedicated && !Files.exists(configFile)) config.saveReplacing(configFile, config);
        } catch (IOException e) {
            configWritable = false;
            LOG.warn("FellesOptimizations: could not write {}", configFile, e);
        }
    }

    private static Path migrationSnapshot() {
        return configFile.resolveSibling("fellesoptimizations-before-lossless.json");
    }

    private static void snapshotBeforeMigration() throws IOException {
        Path backup = migrationSnapshot();
        if (Files.exists(backup)) {
            // A previous launch may have stopped between the snapshot and the migration write.
            if (!Files.isRegularFile(backup) || Files.mismatch(configFile, backup) != -1) {
                throw new IOException("Migration snapshot differs from the current file. Both files preserved.");
            }
            return;
        }
        SettingsFiles.publish(backup, Files.readString(configFile), true, null);
    }

    /** A preset must not consume its undo file after a refused or failed configuration write. */
    public static synchronized boolean settingsWritable() {
        if (!configWritable || safeMode || configFile == null) return false;
        try {
            return SettingsFiles.writable(configFile) && config.currentOnDisk(configFile);
        } catch (IOException ignored) {
            return false;
        }
    }

    public static synchronized boolean hasAssociatedBackup() throws IOException {
        return migrationIdentity() != null;
    }

    public static synchronized String migrationIdentity() throws IOException {
        if (!settingsWritable() || !losslessMigrationApplied() || !Files.isRegularFile(migrationSnapshot())) return null;
        String identity = SettingsFiles.digest(Files.readAllBytes(migrationSnapshot()));
        return config.matchesMigrationBackup(identity) ? identity : null;
    }

    public static synchronized boolean restoreBeforeLossless() throws IOException {
        return restoreBeforeLossless(false);
    }

    public static synchronized boolean hasUnboundBackup() {
        return settingsWritable() && config.legacyUnbound() && Files.isRegularFile(migrationSnapshot());
    }

    public static synchronized boolean restoreBeforeLossless(boolean confirmLegacy) throws IOException {
        if (!settingsWritable() || !losslessMigrationApplied() || !Files.isRegularFile(migrationSnapshot())) return false;
        byte[] bytes = Files.readAllBytes(migrationSnapshot());
        String identity = SettingsFiles.digest(bytes);
        boolean legacy = config.legacyUnbound();
        if (!config.matchesMigrationBackup(identity) && !(confirmLegacy && legacy)) return false;
        FeatureConfig saved = FeatureConfig.parseSnapshot(bytes);
        if (saved.hasLosslessMigration()) return false;
        saved = config.undoMigration(saved);
        // Confirming anonymous FO preferences must never authorize an unrelated graphics snapshot on restart.
        saved.bindMigrationBackup(legacy ? "none" : identity);
        saved.markLosslessMigration();
        saved.saveReplacing(configFile, config);
        config = saved;
        configWritable = true;
        return true;
    }

    public static synchronized boolean losslessMigrationApplied() {
        return config != null && config.hasLosslessMigration();
    }

    public static boolean safeMode() { return safeMode; }

    public static CrashGuard crashGuard() { return crashGuard; }

    /** For live controls. Never read or hash files during rendering. */
    public static String settingsProblem() {
        if (safeMode) return "Safe mode is active. Restart normally to change performance settings.";
        if (config == null || !configWritable)
            return "Saving is paused. Check fellesoptimizations.json for edits or write restrictions, then restart.";
        return null;
    }

    /** Call under the boot lock. A rejected write must not become the next displayed or saved value. */
    private static boolean commit(java.util.function.Consumer<FeatureConfig> edit) {
        if (settingsProblem() != null) return false;
        FeatureConfig next = config.copyForEdit();
        edit.accept(next);
        try {
            next.saveReplacing(configFile, config);
            config = next;
            return true;
        } catch (IOException | RuntimeException e) {
            configWritable = false;
            LOG.warn("FellesOptimizations: could not save {}. Further writes paused until restart.", configFile, e);
            return false;
        }
    }

    public static void persist(Feature feature, boolean on) { tryPersist(feature, on); }

    public static synchronized boolean tryPersist(Feature feature, boolean on) {
        return commit(next -> next.set(feature.id, on));
    }

    public static boolean storagePreference() {
        FeatureConfig saved = config;
        return saved != null && saved.storagePreference();
    }

    /** Never mutate the allocator on a live device. Startup gates still own the next decision. */
    public static synchronized boolean tryPersistStorage(boolean enabled) {
        return commit(next -> next.storagePreference(enabled));
    }

    public static boolean configured(Feature feature) { return config == null ? FeatureConfig.losslessDefault(feature) : config.enabled(feature); }

    /** Retain the original signatures for existing callers. Checked callers can report rejected saves. */
    public static synchronized int persistSetting(Setting setting, int value) {
        tryPersistSetting(setting, value);
        return setting.get();
    }

    public static synchronized boolean tryPersistSetting(Setting setting, int value) {
        int stored = setting.clamp(value);
        if (!commit(next -> next.setSetting(setting.key, stored))) return false;
        setting.set(stored);
        return true;
    }

    /** The directory holding {@code fellesoptimizations.json}, or null before boot. */
    public static Path configDir() { return configFile == null ? null : configFile.getParent(); }

    public static List<Feature> features() { return Features.ALL; }

    public static Set<String> disabledParticles() { return disabledParticles; }

    public static synchronized void replaceDisabledParticles(Set<String> ids) {
        Set<String> selected = Set.copyOf(ids);
        if (commit(next -> {
            for (String id : next.disabledParticles()) next.setParticle(id, true);
            for (String id : selected) next.setParticle(id, false);
        })) disabledParticles = selected;
    }

    public static boolean particleEnabled(String id) { return !disabledParticles.contains(id); }
    public static boolean hasDisabledParticles() { return !disabledParticles.isEmpty(); }

    public static void persistParticle(String id, boolean on) { tryPersistParticle(id, on); }

    public static synchronized boolean tryPersistParticle(String id, boolean on) {
        Set<String> selected = new HashSet<>(disabledParticles);
        if (on) selected.remove(id); else selected.add(id);
        if (!commit(next -> next.setParticle(id, on))) return false;
        disabledParticles = Set.copyOf(selected);
        return true;
    }

    public static void persistEffect(EffectSetting setting, boolean on) { tryPersistEffect(setting, on); }

    public static synchronized boolean tryPersistEffect(EffectSetting setting, boolean on) {
        if (!commit(next -> next.setEffect(setting, on))) return false;
        setting.set(on);
        return true;
    }
}
