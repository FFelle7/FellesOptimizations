package dev.felle.optimizations.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;

/**
 * {@code config/fellesoptimizations.json}: one on/off switch per feature. Read before any game class loads.
 *
 * <pre>{ "features": { "entity_culling": true } }</pre>
 *
 * Features missing from the file use the reviewed default. Boot preserves unreadable user files in place.
 */
public final class FeatureConfig {
    private static final Gson GSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();

    private final Map<String, Boolean> values = new LinkedHashMap<>();
    private final Map<String, Integer> settings = new LinkedHashMap<>();
    private final Map<String, Boolean> effects = new LinkedHashMap<>();
    private final Map<String, Boolean> experimental = new LinkedHashMap<>();
    private final Set<String> disabledParticles = new LinkedHashSet<>();
    private String loadProblem;
    private String sourceDigest;
    private JsonObject document = new JsonObject();

    /** A staged edit preserves unknown keys and the identity of the last successful read or save. */
    FeatureConfig copyForEdit() {
        FeatureConfig next = new FeatureConfig();
        next.values.putAll(values);
        next.settings.putAll(settings);
        next.effects.putAll(effects);
        next.experimental.putAll(experimental);
        next.disabledParticles.addAll(disabledParticles);
        next.sourceDigest = sourceDigest;
        next.document = document.deepCopy();
        return next;
    }

    public static FeatureConfig load(Path file) { return load(file, true); }

    static FeatureConfig loadPreserving(Path file) { return load(file, false); }

    private static FeatureConfig load(Path file, boolean quarantine) {
        FeatureConfig config = new FeatureConfig();
        if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return config;
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            config.loadProblem = "Expected a regular settings file";
            return config;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            config.sourceDigest = SettingsFiles.digest(bytes);
            config.parse(SettingsFiles.readObject(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()), true);
        } catch (Exception e) {
            config.values.clear();
            config.settings.clear();
            config.effects.clear();
            config.experimental.clear();
            config.disabledParticles.clear();
            config.loadProblem = e.toString();
            if (!quarantine) return config;
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".broken"));
            } catch (IOException ignored) {
                // keep going with defaults
            }
        }
        return config;
    }

    public static FeatureConfig parse(String json, boolean lenient) {
        FeatureConfig config = new FeatureConfig();
        try {
            config.parse(JsonParser.parseString(json), false);
        } catch (RuntimeException e) {
            if (!lenient) throw e;
            config.values.clear();
            config.settings.clear();
            config.effects.clear();
            config.experimental.clear();
            config.disabledParticles.clear();
            config.loadProblem = e.toString();
        }
        return config;
    }

    static FeatureConfig parseSnapshot(byte[] bytes) throws IOException {
        FeatureConfig saved = new FeatureConfig();
        saved.parse(SettingsFiles.readObject(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()), true);
        return saved;
    }

    private void parse(JsonElement root, boolean validateFile) {
        if (!root.isJsonObject()) throw new IllegalArgumentException("config root is not an object");
        JsonObject parsed = root.getAsJsonObject();
        JsonElement migrated = parsed.get("lossless_config_v1");
        if (migrated != null && (!migrated.isJsonPrimitive() || !migrated.getAsJsonPrimitive().isBoolean() || !migrated.getAsBoolean())) {
            throw new IllegalArgumentException("Invalid lossless_config_v1 marker");
        }
        for (String section : List.of("features", "effects", "settings", "experimental")) {
            if (parsed.has(section) && !parsed.get(section).isJsonObject())
                throw new IllegalArgumentException("Invalid configuration group " + section);
        }
        if (parsed.has("disabled_particles") && !parsed.get("disabled_particles").isJsonArray())
            throw new IllegalArgumentException("Invalid disabled_particles");
        if (validateFile) validateFields(parsed);
        document = parsed;
        JsonElement features = document.get("features");
        if (features != null) {
            for (Map.Entry<String, JsonElement> e : features.getAsJsonObject().entrySet()) {
                JsonElement v = e.getValue();
                if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) values.put(e.getKey(), v.getAsBoolean());
            }
        }
        JsonElement numbers = root.getAsJsonObject().get("settings");
        if (numbers != null && numbers.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : numbers.getAsJsonObject().entrySet()) {
                JsonElement v = e.getValue();
                if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) settings.put(e.getKey(), (int) Math.round(v.getAsDouble()));
            }
        }
        JsonElement switches = root.getAsJsonObject().get("effects");
        if (switches != null && switches.isJsonObject()) {
            for (var e : switches.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isBoolean())
                    effects.put(e.getKey(), e.getValue().getAsBoolean());
            }
        }
        JsonElement particles = root.getAsJsonObject().get("disabled_particles");
        if (particles != null && particles.isJsonArray()) {
            for (JsonElement id : particles.getAsJsonArray()) {
                if (id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) disabledParticles.add(id.getAsString());
            }
        }
        JsonElement exp = root.getAsJsonObject().get("experimental");
        if (exp != null && exp.isJsonObject()) {
            for (var e : exp.getAsJsonObject().entrySet()) {
                if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isBoolean()) {
                    experimental.put(e.getKey(), e.getValue().getAsBoolean());
                }
            }
        }
    }

    private static void validateFields(JsonObject root) {
        JsonElement hash = root.get("lossless_backup_sha256");
        if (hash != null && (!root.has("lossless_config_v1") || !hash.isJsonPrimitive()
                || !hash.getAsJsonPrimitive().isString() || !hash.getAsString().matches("none|[0-9a-f]{64}")))
            throw new IllegalArgumentException("Invalid migration backup identity");
        if (root.has("features")) {
            for (Feature feature : Features.ALL) validateBoolean(root.getAsJsonObject("features"), feature.id);
        }
        if (root.has("effects")) {
            for (EffectSetting setting : EffectSetting.ALL) validateBoolean(root.getAsJsonObject("effects"), setting.key);
        }
        if (root.has("experimental")) {
            // Validate our switches only. Other versions may own non-boolean extension fields.
            for (String flag : List.of(
                    ExperimentalFlags.GPU_INSTANCED_ITEMS, ExperimentalFlags.GPU_INSTANCED_MODELS,
                    ExperimentalFlags.GPU_INSTANCED_PARTICLES, ExperimentalFlags.GPU_INSTANCED_SHADOWS,
                    ExperimentalFlags.GPU_INSTANCED_REFLECTIONS, ExperimentalFlags.PACKED_TOWN_PARTICLES,
                    ExperimentalFlags.PACKED_CRIT_PARTICLES, ExperimentalFlags.PACKED_TOTEM_PARTICLES,
                    ExperimentalFlags.PACKED_EXPLODE_PARTICLES, ExperimentalFlags.DIRECT_PACKED_PARTICLE_BRIDGE,
                    ExperimentalFlags.SMOOTH_LIGHT_UPDATES, ExperimentalFlags.FAST_WORLDGEN,
                    ExperimentalFlags.PARALLEL_WORLDGEN, ExperimentalFlags.SHARED_CHUNK_SECTIONS,
                    ExperimentalFlags.SHARED_CHUNK_LIGHT, ExperimentalFlags.EMPTY_SECTION_COLLISION,
                    ExperimentalFlags.BULK_PALETTE_WRITE, ExperimentalFlags.BULK_PALETTE_READ,
                    ExperimentalFlags.SMOOTH_AUTOSAVE, ExperimentalFlags.DIRECTIONAL_CHUNK_SEND,
                    ExperimentalFlags.TRACE_CHUNK_PIPELINE, ExperimentalFlags.COW_LIGHT_STORAGE,
                    ExperimentalFlags.FAST_ENCHANTMENT_ITER, StorageCompatibility.CONFIG)) {
                validateBoolean(root.getAsJsonObject("experimental"), flag);
            }
        }
        if (root.has("settings")) {
            for (Setting setting : Setting.ALL) {
                JsonElement value = root.getAsJsonObject("settings").get(setting.key);
                if (value == null) continue;
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                    throw new IllegalArgumentException("Invalid number for " + setting.key);
                value.getAsBigDecimal().intValueExact();
            }
        }
        if (root.has("disabled_particles")) {
            for (JsonElement value : root.getAsJsonArray("disabled_particles")) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Expected a particle name");
            }
        }
    }

    private static void validateBoolean(JsonObject group, String name) {
        JsonElement value = group.get(name);
        if (value != null && (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()))
            throw new IllegalArgumentException("Expected a switch for " + name);
    }

    boolean storagePreference() { return Boolean.TRUE.equals(experimental.get(StorageCompatibility.CONFIG)); }

    /** Persist only this reviewed switch. Leave unrelated and future experiments as supplied. */
    void storagePreference(boolean enabled) {
        JsonObject saved = section("experimental");
        saved.addProperty(StorageCompatibility.CONFIG, enabled);
        document.add("experimental", saved);
        experimental.put(StorageCompatibility.CONFIG, enabled);
    }

    public Map<String, Boolean> experimental() { return Map.copyOf(experimental); }

    public boolean effect(EffectSetting setting) { return effects.getOrDefault(setting.key, true); }
    public void setEffect(EffectSetting setting, boolean on) { effects.put(setting.key, on); }
    public Set<String> disabledParticles() { return Set.copyOf(disabledParticles); }
    public void setParticle(String id, boolean on) {
        if (on) disabledParticles.remove(id); else disabledParticles.add(id);
    }

    /** The configured number for {@code setting}, clamped to its range, or its default when the file has none. */
    public int setting(Setting setting) {
        Integer v = settings.get(setting.key);
        return v == null ? setting.defaultValue : setting.clamp(v);
    }

    public void setSetting(String key, int value) { settings.put(key, value); }

    /** The configured value, or the reviewed default when the file does not mention the feature. */
    public boolean enabled(Feature feature) {
        // Quarantine legacy true values until both renderers pass camera parity.
        if (feature == Features.MODEL_BACKFACE_CULLING) return false;
        Boolean v = values.get(feature.id);
        return v != null ? v : losslessDefault(feature);
    }

    public static boolean losslessDefault(Feature feature) {
        // A tier describes intent. Only verified lossless shortcuts default on.
        return feature == Features.DIAGNOSTICS || feature == Features.VISIBILITY
            || feature == Features.PARTICLE_SETTINGS || feature == Features.MODEL_CONTEXT
            || feature == Features.LOCATOR_BAR
            || feature == Features.CLIENT_PUSH_SKIP || feature == Features.SIGN_TEXT_CULLING
            || feature == Features.HOLOGRAM_FAST_PATH || feature == Features.IDLE_FURNACE;
    }

    boolean hasLosslessMigration() {
        return document.has("lossless_config_v1");
    }

    void bindMigrationBackup(String digest) {
        document.addProperty("lossless_backup_sha256", digest);
    }

    boolean matchesMigrationBackup(String digest) {
        JsonElement expected = document.get("lossless_backup_sha256");
        return expected != null && expected.isJsonPrimitive() && digest.equals(expected.getAsString());
    }

    boolean legacyUnbound() {
        return hasLosslessMigration() && !document.has("lossless_backup_sha256");
    }

    boolean currentOnDisk(Path file) throws IOException { return SettingsFiles.matches(file, sourceDigest); }

    void selectLossless() {
        for (Feature feature : Features.ALL) {
            if (!feature.internal) set(feature.id, losslessDefault(feature));
        }
        for (EffectSetting setting : EffectSetting.ALL) setEffect(setting, true);
        disabledParticles.clear();
        markLosslessMigration();
    }

    void markLosslessMigration() {
        document.addProperty("lossless_config_v1", true);
    }

    /** Boot first verifies the backup identity or obtains explicit confirmation for a legacy restore. */
    FeatureConfig undoMigration(FeatureConfig original) {
        if (legacyUnbound()) {
            // Restore the legacy snapshot without letting it change the current startup storage preference.
            FeatureConfig restored = original.copyForEdit();
            Boolean preference = experimental.get(StorageCompatibility.CONFIG);
            if (preference != null) {
                restored.storagePreference(preference);
            } else if (restored.experimental.remove(StorageCompatibility.CONFIG) != null) {
                restored.document.getAsJsonObject("experimental").remove(StorageCompatibility.CONFIG);
            }
            return restored;
        }
        // For a verified snapshot, restore only switches still matching the migration's output.
        FeatureConfig result = parse(toJson(Features.ALL), false);
        for (Feature feature : Features.ALL) {
            if (!feature.internal && mentions(feature.id) && enabled(feature) == losslessDefault(feature))
                result.set(feature.id, original.enabled(feature));
        }
        for (EffectSetting effect : EffectSetting.ALL) {
            if (effects.containsKey(effect.key) && effect(effect)) result.setEffect(effect, original.effect(effect));
        }
        if (disabledParticles.isEmpty() && document.has("disabled_particles"))
            result.disabledParticles.addAll(original.disabledParticles);
        return result;
    }

    private JsonObject section(String name) {
        JsonElement value = document.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject().deepCopy() : new JsonObject();
    }

    public boolean mentions(String id) { return values.containsKey(id); }

    public void set(String id, boolean on) { values.put(id, on); }

    public String loadProblem() { return loadProblem; }

    public String toJson(List<Feature> features) {
        JsonObject root = document.deepCopy();
        root.addProperty("_comment", "FellesOptimizations feature, tuning and effect settings.");
        JsonObject f = section("features");
        for (Feature feature : features) {
            if (feature.internal) continue;
            f.addProperty(feature.id, enabled(feature));
        }
        for (Map.Entry<String, Boolean> e : values.entrySet()) if (features.stream().noneMatch(feature -> feature.id.equals(e.getKey()) && !feature.internal)) f.addProperty(e.getKey(), e.getValue());
        root.add("features", f);
        JsonObject s = section("settings");
        for (Setting setting : Setting.ALL) s.addProperty(setting.key, setting(setting));
        root.add("settings", s);
        JsonObject e = section("effects");
        for (EffectSetting setting : EffectSetting.ALL) e.addProperty(setting.key, effect(setting));
        for (var entry : effects.entrySet()) if (EffectSetting.ALL.stream().noneMatch(setting -> setting.key.equals(entry.getKey()))) e.addProperty(entry.getKey(), entry.getValue());
        root.add("effects", e);
        JsonArray particles = new JsonArray();
        disabledParticles.stream().sorted().forEach(particles::add);
        root.add("disabled_particles", particles);
        return GSON.toJson(root);
    }

    public void save(Path file, List<Feature> features) throws IOException {
        sourceDigest = SettingsFiles.publish(file, toJson(features), false, null);
    }

    void saveReplacing(Path file, FeatureConfig expected) throws IOException {
        sourceDigest = SettingsFiles.publish(file, toJson(Features.ALL), true, expected.sourceDigest);
    }
}
