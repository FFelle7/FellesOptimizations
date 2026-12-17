package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Separate JVM because the bootstrap is intentionally process-scoped. */
public final class RecoveryTests {
    public static void main(String[] args) throws Exception {
        TestSupport t = new TestSupport("Recovery");
        Path dir = Files.createTempDirectory("fo-recover");
        Path current = dir.resolve("fellesoptimizations.json");
        Path backup = dir.resolve("fellesoptimizations-before-lossless.json");
        String before = """
            {"features":{"entity_culling":true},"disabled_particles":["minecraft:smoke"],"future":{"seed":73}}
            """;
        Files.writeString(current, before);
        Files.writeString(backup, before);
        Boot.init(dir, ignored -> false);
        t.test("interrupted snapshot can resume with identical bytes", () -> {
            check(Files.readString(backup).equals(before), "unchanged backup");
            check(Boot.losslessMigrationApplied() && !Boot.configured(Features.ENTITY_CULLING), "migrated");
        });
        t.test("storage preference is explicit, reversible and independent of the live allocator", () -> {
            boolean requested = StorageCompatibility.requested();
            check(!Boot.storagePreference(), "storage default");
            check(Boot.tryPersistStorage(true) && Boot.storagePreference(), "enable for next launch");
            check(FeatureConfig.loadPreserving(current).storagePreference(), "reopened enabled preference");
            check(Boot.tryPersistStorage(false) && !Boot.storagePreference(), "opt out");
            check(!FeatureConfig.loadPreserving(current).storagePreference(), "reopened disabled preference");
            check(StorageCompatibility.requested() == requested, "allocator decision is immutable");
            FeatureConfig future = FeatureConfig.parse("{\"experimental\":{\"future\":true}}", false).copyForEdit();
            future.storagePreference(true);
            check(FeatureConfig.parse(future.toJson(Features.ALL), false).experimental().get("future"), "retain other flags");
        });
        t.test("a replaced snapshot cannot overwrite the migrated configuration", () -> {
            String migrated = Files.readString(current);
            Files.writeString(backup, "{}");
            try {
                check(!Boot.restoreBeforeLossless(), "replacement rejected");
                check(Files.readString(current).equals(migrated), "no write");
            } finally {
                Files.writeString(backup, before);
            }
        });
        t.test("an independent edit blocks migration undo without touching either file", () -> {
            String migrated = Files.readString(current);
            String edit = migrated.replace("73", "74");
            Files.writeString(current, edit);
            try {
                check(!Boot.restoreBeforeLossless(), "changed source rejected");
                check(Files.readString(current).equals(edit) && Files.readString(backup).equals(before), "both files intact");
            } finally {
                Files.writeString(current, migrated);
            }
        });
        t.test("old v1 preferences remain readable but anonymous snapshots cannot trigger graphics changes", () -> {
            var old = FeatureConfig.parse("{\"lossless_config_v1\":true,\"features\":{\"entity_culling\":true}}", false);
            check(old.hasLosslessMigration() && old.enabled(Features.ENTITY_CULLING), "existing preferences preserved");
            check(!old.matchesMigrationBackup("1".repeat(64)), "automatic association requires a digest");
        });
        t.test("confirmed legacy restore keeps only the current storage choice over the snapshot", () -> {
            String snapshot = """
                {"features":{"entity_culling":true},"experimental":{"other":true,"future":{"seed":73}}}
                """;
            Boolean[] choices = {null, false, true};
            for (Boolean preference : choices) {
                var active = FeatureConfig.parse("{\"lossless_config_v1\":true,\"experimental\":{\"newer\":true}}", false);
                var expected = FeatureConfig.parse(snapshot, false);
                if (preference != null) {
                    active.storagePreference(preference);
                    expected.storagePreference(preference);
                }
                for (Boolean old : choices) {
                    var original = FeatureConfig.parse(snapshot, false);
                    if (old != null) original.storagePreference(old);
                    var restored = active.undoMigration(original);
                    check(Objects.equals(restored.experimental().get(StorageCompatibility.CONFIG), preference), "live preference");
                    check(restored.toJson(Features.ALL).equals(expected.toJson(Features.ALL)), "saved preference and snapshot fields");
                    check(Objects.equals(original.experimental().get(StorageCompatibility.CONFIG), old), "snapshot untouched");
                }
            }
        });
        t.test("malformed metadata never bypasses migration and turns on work", () -> {
            for (String value : new String[]{"false", "null", "0", "[]", "\"true\""}) {
                Path path = dir.resolve("malformed.json");
                String raw = "{\"lossless_config_v1\":" + value + ",\"features\":{\"entity_culling\":true}}";
                Files.writeString(path, raw);
                var invalid = FeatureConfig.loadPreserving(path);
                check(invalid.loadProblem() != null && !invalid.enabled(Features.ENTITY_CULLING), value);
                check(Files.readString(path).equals(raw), "malformed file retained");
            }
        });
        t.test("a failed replacement keeps the old destination and cleans its staging file", () -> {
            Path folder = Files.createDirectory(dir.resolve("staging"));
            Path destination = Files.createDirectory(folder.resolve("settings.json"));
            Files.writeString(destination.resolve("previous"), "original");
            try {
                FeatureConfig.parse("{}", false).save(destination, Features.ALL);
                throw new AssertionError("replaced a nonempty directory");
            } catch (java.io.IOException expected) {}
            try (var files = Files.list(folder)) {
                check(files.count() == 1, "no leftover staging file");
            }
            check(Files.readString(destination.resolve("previous")).equals("original"), "destination preserved");
        });
        t.test("unrelated staging file survives a successful save", () -> {
            Path path = dir.resolve("other.json");
            Path previous = dir.resolve("other.json.tmp");
            Files.writeString(previous, "pending");
            FeatureConfig.parse("{}", false).save(path, Features.ALL);
            check(Files.readString(previous).equals("pending"), "retained interrupted previous write");
        });
        t.test("a saved request is independent of its live dependencies and renderer availability", () -> {
            Feature culling = Features.ENTITY_CULLING;
            Feature dependent = Features.HIDDEN_ENTITY_TICKS;
            check(!culling.active() && !dependent.canEnable(), "missing dependency");
            check(Boot.tryPersist(dependent, true), "store selection without changing runtime");
            check(Boot.configured(dependent) && !dependent.active(), "saved but inactive");
            check(dependent.setRuntimeEnabled(true) && !dependent.active(), "dependency still required");
            check(culling.setRuntimeEnabled(true) && dependent.canEnable() && dependent.active(), "dependency restored");
            check(culling.setRuntimeEnabled(false) && !dependent.active(), "dependency removed");
            check(Boot.tryPersist(dependent, false) && dependent.setRuntimeEnabled(false), "restore switches");
            Feature optional = Feature.builder("test_adapter", Tier.SAFE).runtimeSwitchable().build();
            optional.boot(false, null, false);
            optional.withCondition(() -> false);
            check(!optional.canEnable(), "missing adapter while switched off");
            optional.withCondition(() -> true);
            optional.expect("test.Target", "test.Adapter");
            check(!optional.canEnable(), "missing hook");
            optional.markApplied("test.Target", "test.Adapter");
            check(optional.canEnable() && !optional.active(), "eligible to enable");
        });
        t.test("checked saves update the file and live controls together", () -> {
            var setting = Setting.ENTITY_BUDGET;
            var effect = EffectSetting.PARTICLES;
            check(Boot.tryPersistSetting(setting, Integer.MAX_VALUE) && setting.get() == setting.max, "clamped");
            check(Boot.tryPersistEffect(effect, false) && !effect.get(), "effects");
            check(Boot.tryPersistParticle("minecraft:flame", false) && !Boot.particleEnabled("minecraft:flame"), "filtered");
            var stored = FeatureConfig.loadPreserving(current);
            check(stored.setting(setting) == setting.max && !stored.effect(effect)
                    && stored.disabledParticles().contains("minecraft:flame"), "persisted");
            check(Boot.tryPersistSetting(setting, setting.defaultValue) && Boot.tryPersistEffect(effect, true)
                    && Boot.tryPersistParticle("minecraft:flame", true), "restore controls");
        });
        t.test("undo restores the saved selection for subsequent startup", () -> {
            check(Boot.restoreBeforeLossless(), "undo");
            var recovered = FeatureConfig.loadPreserving(current);
            check(recovered.hasLosslessMigration(), "next launch cannot repeat the migration");
            check(recovered.enabled(Features.ENTITY_CULLING), "user switch");
            check(recovered.disabledParticles().contains("minecraft:smoke"), "particle selection");
            check(Files.readString(current).contains("\"seed\": 73"), "unknown member");
        });
        t.test("an external edit rejects the requested change and pauses later writes", () -> {
            String edit = Files.readString(current).replace("73", "74");
            Files.writeString(current, edit);
            check(!Boot.tryPersist(Features.ENTITY_CULLING, false) && Boot.configured(Features.ENTITY_CULLING),
                    "failed write cannot replace the last configured value");
            check(Boot.settingsProblem() != null && !Boot.settingsWritable(), "explain paused saves");
            int budget = Setting.ENTITY_BUDGET.get();
            check(!Boot.tryPersistSetting(Setting.ENTITY_BUDGET, budget + 1)
                    && Setting.ENTITY_BUDGET.get() == budget, "slider unchanged");
            check(!Boot.tryPersistEffect(EffectSetting.PARTICLES, false) && EffectSetting.PARTICLES.get(), "effect unchanged");
            check(!Boot.tryPersistParticle("minecraft:flame", false) && Boot.particleEnabled("minecraft:flame"), "filter unchanged");
            Boot.replaceDisabledParticles(java.util.Set.of("minecraft:flame"));
            check(Boot.particleEnabled("minecraft:flame") && Files.readString(current).equals(edit), "manual edit intact");
        });
        t.finish();
    }
}
