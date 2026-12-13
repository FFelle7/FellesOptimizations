package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.nio.file.Files;
import java.nio.file.Path;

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
        t.test("undo restores the saved selection for subsequent startup", () -> {
            check(Boot.restoreBeforeLossless(), "undo");
            var recovered = FeatureConfig.loadPreserving(current);
            check(recovered.hasLosslessMigration(), "next launch cannot repeat the migration");
            check(recovered.enabled(Features.ENTITY_CULLING), "user switch");
            check(recovered.disabledParticles().contains("minecraft:smoke"), "particle selection");
            check(Files.readString(current).contains("\"seed\": 73"), "unknown member");
        });
        t.finish();
    }
}
