package dev.felle.optimizations.diag;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Boot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

/**
 * {@code /fellesopt preset}: a few vanilla video settings that cost frame time or tick time for little visible
 * difference. {@code preset} lists what would change, {@code preset apply} changes them and remembers the old values
 * in {@code config/fellesoptimizations-preset-undo.json}, and {@code preset undo} puts them back.
 */
public final class PerformancePreset {
    private static final Gson GSON = new Gson();

    private PerformancePreset() {}

    private interface Entry {
        String key();
        String describe(Options o);
        /** The recommended value as text, or null when the current one is already fine. */
        String recommended(Options o);
        String current(Options o);
        void apply(Options o);
        void restore(Options o, String value);
    }

    private static List<Entry> entries() {
        return List.of(
            new Entry() {
                public String key() { return "entityShadows"; }
                public String describe(Options o) { return "Entity shadows: drawn under every mob and item"; }
                public String current(Options o) { return Boolean.toString(o.entityShadows().get()); }
                public String recommended(Options o) { return o.entityShadows().get() ? "false" : null; }
                public void apply(Options o) { o.entityShadows().set(false); }
                public void restore(Options o, String v) { o.entityShadows().set(Boolean.parseBoolean(v)); }
            },
            new Entry() {
                public String key() { return "biomeBlendRadius"; }
                public String describe(Options o) { return "Biome blend: wider blending makes every chunk rebuild slower"; }
                public String current(Options o) { return Integer.toString(o.biomeBlendRadius().get()); }
                public String recommended(Options o) { return o.biomeBlendRadius().get() > 1 ? "1" : null; }
                public void apply(Options o) { o.biomeBlendRadius().set(1); }
                public void restore(Options o, String v) { o.biomeBlendRadius().set(Integer.parseInt(v)); }
            },
            new Entry() {
                public String key() { return "simulationDistance"; }
                public String describe(Options o) { return "Simulation distance (singleplayer): how far the world ticks"; }
                public String current(Options o) { return Integer.toString(o.simulationDistance().get()); }
                public String recommended(Options o) { return o.simulationDistance().get() > 8 ? "8" : null; }
                public void apply(Options o) { o.simulationDistance().set(8); }
                public void restore(Options o, String v) { o.simulationDistance().set(Integer.parseInt(v)); }
            },
            new Entry() {
                public String key() { return "inactivityFpsLimit"; }
                public String describe(Options o) { return "Reduce FPS when idle: vanilla can also cap frames after a minute without input"; }
                public String current(Options o) { return o.inactivityFpsLimit().get().name(); }
                public String recommended(Options o) { return o.inactivityFpsLimit().get() != InactivityFpsLimit.AFK ? InactivityFpsLimit.AFK.name() : null; }
                public void apply(Options o) { o.inactivityFpsLimit().set(InactivityFpsLimit.AFK); }
                public void restore(Options o, String v) { o.inactivityFpsLimit().set(InactivityFpsLimit.valueOf(v)); }
            });
    }

    public static List<String> show() {
        Options o = Minecraft.getInstance().options;
        List<String> out = new ArrayList<>();
        int changes = 0;
        for (Entry e : entries()) {
            String rec = e.recommended(o);
            if (rec == null) {
                out.add(String.format(Locale.ROOT, "  ok  %s (%s)", e.describe(o), e.current(o)));
            } else {
                changes++;
                out.add(String.format(Locale.ROOT, "  ->  %s: %s -> %s", e.describe(o), e.current(o), rec));
            }
        }
        out.add(0, changes == 0 ? "Your settings already match the performance preset."
            : changes + " setting(s) would change. Run /fellesopt preset apply (undo with /fellesopt preset undo).");
        return out;
    }

    public static List<String> apply() {
        Options o = Minecraft.getInstance().options;
        JsonObject undo = new JsonObject();
        List<String> out = new ArrayList<>();
        for (Entry e : entries()) {
            String rec = e.recommended(o);
            if (rec == null) continue;
            undo.addProperty(e.key(), e.current(o));
            String before = e.current(o);
            e.apply(o);
            out.add(String.format(Locale.ROOT, "%s: %s -> %s", e.describe(o), before, e.current(o)));
        }
        if (out.isEmpty()) return List.of("Nothing to change: your settings already match the preset.");
        try {
            Files.writeString(undoFile(), GSON.toJson(undo), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            out.add("Warning: could not save the undo file (" + ex + ")");
        }
        o.save();
        out.add(0, "Applied the performance preset:");
        return out;
    }

    public static List<String> undo() {
        Path file = undoFile();
        if (!Files.isRegularFile(file)) return List.of("Nothing to undo.");
        Options o = Minecraft.getInstance().options;
        List<String> out = new ArrayList<>();
        try {
            JsonObject saved = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Entry e : entries()) {
                if (!saved.has(e.key())) continue;
                e.restore(o, saved.get(e.key()).getAsString());
                out.add(String.format(Locale.ROOT, "%s: back to %s", e.describe(o), e.current(o)));
            }
            Files.delete(file);
        } catch (Exception ex) {
            FellesOptimizationsClient.LOG.warn("FellesOptimizations: could not undo the preset", ex);
            return List.of("Could not undo the preset: " + ex);
        }
        o.save();
        out.add(0, "Restored your previous settings:");
        return out;
    }

    private static Path undoFile() {
        Path dir = Boot.configDir();
        if (dir == null) dir = Minecraft.getInstance().gameDirectory.toPath().resolve("config");
        return dir.resolve("fellesoptimizations-preset-undo.json");
    }
}
