package dev.felle.optimizations.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code config/fellesoptimizations.json}: one on/off switch per feature. Read before any game class loads.
 *
 * <pre>{ "features": { "entity_culling": true } }</pre>
 *
 * Features missing from the file use their tier default. A broken file is kept as {@code .broken} and replaced.
 */
public final class FeatureConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Map<String, Boolean> values = new LinkedHashMap<>();
    private final Map<String, Integer> settings = new LinkedHashMap<>();
    private String loadProblem;

    public static FeatureConfig load(Path file) {
        FeatureConfig config = new FeatureConfig();
        if (!Files.isRegularFile(file)) return config;
        try {
            config.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (Exception e) {
            config.values.clear();
            config.settings.clear();
            config.loadProblem = e.toString();
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".broken"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // keep going with defaults
            }
        }
        return config;
    }

    public static FeatureConfig parse(String json, boolean lenient) {
        FeatureConfig config = new FeatureConfig();
        try {
            config.parse(json);
        } catch (RuntimeException e) {
            if (!lenient) throw e;
            config.values.clear();
            config.settings.clear();
            config.loadProblem = e.toString();
        }
        return config;
    }

    private void parse(String json) {
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) throw new IllegalArgumentException("config root is not an object");
        JsonElement features = root.getAsJsonObject().get("features");
        if (features != null) {
            if (!features.isJsonObject()) throw new IllegalArgumentException("\"features\" is not an object");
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
    }

    /** The configured number for {@code setting}, clamped to its range, or its default when the file has none. */
    public int setting(Setting setting) {
        Integer v = settings.get(setting.key);
        return v == null ? setting.defaultValue : setting.clamp(v);
    }

    public void setSetting(String key, int value) { settings.put(key, value); }

    /** The configured value, or the tier default when the file does not mention the feature. */
    public boolean enabled(Feature feature) {
        Boolean v = values.get(feature.id);
        return v != null ? v : feature.tier.defaultOn;
    }

    public boolean mentions(String id) { return values.containsKey(id); }

    public void set(String id, boolean on) { values.put(id, on); }

    public String loadProblem() { return loadProblem; }

    public String toJson(List<Feature> features) {
        JsonObject root = new JsonObject();
        root.addProperty("_comment", "FellesOptimizations features. SAFE features are on by default; VISUAL and AGGRESSIVE are off.");
        JsonObject f = new JsonObject();
        for (Feature feature : features) {
            if (feature.internal) continue;
            f.addProperty(feature.id, enabled(feature));
        }
        for (Map.Entry<String, Boolean> e : values.entrySet()) if (!f.has(e.getKey())) f.addProperty(e.getKey(), e.getValue());
        root.add("features", f);
        JsonObject s = new JsonObject();
        for (Setting setting : Setting.ALL) s.addProperty(setting.key, setting(setting));
        for (Map.Entry<String, Integer> e : settings.entrySet()) if (!s.has(e.getKey())) s.addProperty(e.getKey(), e.getValue());
        root.add("settings", s);
        return GSON.toJson(root);
    }

    public void save(Path file, List<Feature> features) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, toJson(features), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
