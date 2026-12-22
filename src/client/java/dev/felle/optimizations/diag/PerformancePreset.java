package dev.felle.optimizations.diag;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceType;
import com.sun.management.OperatingSystemMXBean;
import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.compat.SodiumPerformanceSettings;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.EffectSetting;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.FeatureConfig;
import dev.felle.optimizations.core.GraphicsTier;
import dev.felle.optimizations.core.Tier;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.core.SettingsFiles;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.server.level.ParticleStatus;

/** One-click hardware-based performance settings, with a durable snapshot saved before any changes. */
public final class PerformancePreset {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private PerformancePreset() {}

    public enum Profile { LOSSLESS, NEAR_IDENTICAL, COMPETITIVE, EMERGENCY }

    public record Entry(String key, String target, Supplier<String> current, Consumer<String> setter,
                        Consumer<String> validate) {
        public Entry(String key, String target, Supplier<String> current, Consumer<String> setter) {
            this(key, target, current, setter, value -> {});
        }
    }

    public static <T> Entry entry(String key, T target, Supplier<T> getter, Consumer<T> setter, Function<String, T> parse) {
        return new Entry(key, target.toString(), () -> getter.get().toString(), text -> setter.accept(parse.apply(text)), text -> {
            T value = parse.apply(text);
            if (value instanceof Boolean && !value.toString().equals(text)
                    || value instanceof Double number && !Double.isFinite(number))
                throw new IllegalArgumentException("Invalid snapshot field " + key);
        });
    }

    static <T> Entry option(String key, OptionInstance<T> option, T target, Function<String, T> parse) {
        Entry entry = entry(key, target, option::get, option::set, parse);
        return new Entry(entry.key(), entry.target(), entry.current(), entry.setter(), text -> {
            entry.validate().accept(text);
            T value = parse.apply(text);
            // OptionInstance.set can silently clamp or reset bad values. Reject them before any other setter runs.
            if (option.values().validateValue(value).filter(value::equals).isEmpty())
                throw new IllegalArgumentException("Invalid snapshot field " + key);
        });
    }

    public static OptimizationPolicy.Hardware hardware() {
        Runtime runtime = Runtime.getRuntime();
        long memory = 0;
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os) memory = os.getTotalMemorySize();
        } catch (Throwable ignored) { }
        boolean integrated = true, software = false;
        try {
            var info = RenderSystem.getDevice().getDeviceInfo();
            var type = info.type();
            software = type == DeviceType.CPU || OptimizationPolicy.softwareGpuName(info.name());
            integrated = type != DeviceType.DISCRETE
                && (type != DeviceType.OTHER || !OptimizationPolicy.dedicatedGpuName(info.name()));
        } catch (Throwable ignored) { }
        return new OptimizationPolicy.Hardware(runtime.availableProcessors(), runtime.maxMemory(), memory, integrated, software);
    }

    public static String profileDescription() {
        var h = hardware();
        var p = OptimizationPolicy.choose(h);
        return p.name() + ": " + h.threads() + " CPU threads, " + (h.heapBytes() / OptimizationPolicy.GIB)
            + " GiB heap, " + (h.memoryBytes() > 0 ? h.memoryBytes() / OptimizationPolicy.GIB + " GiB RAM" : "RAM unknown")
            + (h.integratedGpu() ? ", shared/unknown GPU" : ", dedicated GPU")
            + ". View distance capped at " + p.renderDistance() + " chunks.";
    }

    private static List<Entry> entries() {
        var o = Minecraft.getInstance().options;
        var p = OptimizationPolicy.choose(hardware());
        List<Entry> entries = new ArrayList<>(List.of(
            option("renderDistance", o.renderDistance(), Math.min(o.renderDistance().get(), p.renderDistance()), Integer::valueOf),
            option("simulationDistance", o.simulationDistance(), Math.min(o.simulationDistance().get(), p.simulationDistance()), Integer::valueOf),
            option("entityDistanceScaling", o.entityDistanceScaling(), Math.min(o.entityDistanceScaling().get(), p.entityDistance()), Double::valueOf),
            option("entityShadows", o.entityShadows(), false, Boolean::valueOf),
            option("biomeBlendRadius", o.biomeBlendRadius(), 0, Integer::valueOf),
            option("ambientOcclusion", o.ambientOcclusion(), false, Boolean::valueOf),
            option("cloudStatus", o.cloudStatus(), CloudStatus.OFF, CloudStatus::valueOf),
            option("cloudRange", o.cloudRange(), 2, Integer::valueOf),
            option("weatherRadius", o.weatherRadius(), 3, Integer::valueOf),
            option("cutoutLeaves", o.cutoutLeaves(), false, Boolean::valueOf),
            option("vignette", o.vignette(), false, Boolean::valueOf),
            option("improvedTransparency", o.improvedTransparency(), false, Boolean::valueOf),
            option("chunkSectionFadeInTime", o.chunkSectionFadeInTime(), 0.0, Double::valueOf),
            option("prioritizeChunkUpdates", o.prioritizeChunkUpdates(), PrioritizeChunkUpdates.NONE, PrioritizeChunkUpdates::valueOf),
            option("particles", o.particles(), ParticleStatus.MINIMAL, ParticleStatus::valueOf),
            // Mipmaps reduce texture bandwidth; zero is not universally faster.
            option("mipmapLevels", o.mipmapLevels(), 4, Integer::valueOf),
            option("textureFiltering", o.textureFiltering(), TextureFilteringMethod.NONE, TextureFilteringMethod::valueOf),
            option("maxAnisotropyBit", o.maxAnisotropyBit(), 1, Integer::valueOf),
            option("menuBackgroundBlurriness", o.menuBackgroundBlurriness(), 0, Integer::valueOf),
            option("enableVsync", o.enableVsync(), false, Boolean::valueOf),
            option("framerateLimit", o.framerateLimit(), 260, Integer::valueOf),
            option("inactivityFpsLimit", o.inactivityFpsLimit(), InactivityFpsLimit.AFK, InactivityFpsLimit::valueOf)
        ));
        for (var feature : Features.ALL) {
            if (feature.internal) continue;
            boolean available = feature.gateOpen() && feature.failure() == null
                && feature != Features.MAP_COLOR_UPDATES && feature != Features.IDLE_FURNACE;
            // Keep blocked features unchanged on Optimize, but still allow Undo to restore their saved configuration.
            entries.add(entry("feature." + feature.id, feature != Features.MODEL_BACKFACE_CULLING && (available || feature.runtimeEnabled()), () -> Boot.configured(feature), on -> {
                if (Boot.tryPersist(feature, on)) feature.setRuntimeEnabled(on);
            }, Boolean::valueOf));
        }
        for (var setting : Setting.ALL) entries.add(entry("setting." + setting.key, p.value(setting), setting::get,
            value -> Boot.persistSetting(setting, value), Integer::valueOf));
        for (var setting : EffectSetting.ALL) entries.add(entry("effect." + setting.key,
            Features.PARTICLE_SETTINGS.active() ? false : setting.get(), setting::get,
            on -> Boot.persistEffect(setting, on), Boolean::valueOf));
        if (FabricLoader.getInstance().isModLoaded("sodium")) {
            try {
                entries.addAll(SodiumPerformanceSettings.entries());
            } catch (LinkageError | RuntimeException error) {
                FellesOptimizationsClient.LOG.debug("Sodium options adapter unavailable", error);
            }
        }
        return entries;
    }

    private static List<Entry> profileEntries(Profile profile) {
        if (profile == Profile.EMERGENCY) return entries();
        List<Entry> result = new ArrayList<>();
        if (profile == Profile.COMPETITIVE) {
            var options = Minecraft.getInstance().options;
            result.add(option("particles", options.particles(), ParticleStatus.DECREASED, ParticleStatus::valueOf));
            result.add(option("cloudStatus", options.cloudStatus(), CloudStatus.OFF, CloudStatus::valueOf));
        }
        for (var feature : Features.ALL) {
            if (feature.internal || !feature.runtimeSwitchable) continue;
            boolean target = FeatureConfig.losslessDefault(feature);
            if (profile != Profile.LOSSLESS && isSampledOcclusion(feature.id)) target = true;
            if (profile == Profile.COMPETITIVE && feature.tier == Tier.VISUAL) {
                target = switch (feature.id) {
                    case "dropped_item_lod", "distant_item_detail" -> true;
                    default -> false;
                };
            }
            if (target && (!feature.gateOpen() || feature.failure() != null)) target = Boot.configured(feature);
            result.add(entry("feature." + feature.id, target, () -> Boot.configured(feature), on -> {
                if (Boot.tryPersist(feature, on)) feature.setRuntimeEnabled(on);
            }, Boolean::valueOf));
        }
        for (EffectSetting setting : EffectSetting.ALL) {
            result.add(entry("effect." + setting.key, true, setting::get,
                on -> Boot.persistEffect(setting, on), Boolean::valueOf));
        }
        result.add(disabledParticleEntry());
        return result;
    }

    private static boolean isSampledOcclusion(String id) {
        return switch (id) {
            case "entity_culling", "block_entity_culling", "particle_culling" -> true;
            default -> false;
        };
    }

    static Entry disabledParticleEntry() {
        return new Entry("disabledParticles", "[]",
            () -> GSON.toJson(Boot.disabledParticles().stream().sorted().toList()),
            text -> Boot.replaceDisabledParticles(particleIds(text)), PerformancePreset::particleIds);
    }

    private static java.util.Set<String> particleIds(String text) {
        var ids = new java.util.HashSet<String>();
        try {
            for (var id : SettingsFiles.readArray(text)) {
                if (!id.isJsonPrimitive() || !id.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("Invalid disabled particle");
                ids.add(id.getAsString());
            }
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("Invalid disabled particles", error);
        }
        return ids;
    }

    public static List<String> show() {
        List<String> out = new ArrayList<>();
        out.add("Lossless preserves vanilla graphics settings. Near-identical, Competitive and Emergency are explicit choices.");
        for (Entry entry : profileEntries(Profile.LOSSLESS)) {
            if (!entry.current().get().equals(entry.target())) out.add(entry.key() + ": " + entry.current().get() + " -> " + entry.target());
        }
        out.add("Apply with /fellesopt optimize; restore with /fellesopt preset undo.");
        return out;
    }

    public static List<String> apply() { return apply(Profile.LOSSLESS); }

    public static List<String> apply(Profile profile) {
        if (Bench.running() || GameplayRecorder.busy()) return List.of("Finish the benchmark or recording before optimizing settings.");
        return applyEntries(profile.toString(), profileEntries(profile), profile == Profile.EMERGENCY || profile == Profile.COMPETITIVE).messages();
    }

    /**
     * Sets every video option, Sodium option, feature switch and particle effect to one rung of the graphics ladder.
     * Your previous values are saved for Undo, the same way as for the other profiles.
     */
    public static List<String> applyTier(GraphicsTier tier) { return applyTier(tier, true); }

    /** {@code withVisuals}: also set FellesVisuals' matching rung when it is installed (it calls this with false). */
    public static List<String> applyTier(GraphicsTier tier, boolean withVisuals) {
        if (Bench.running() || GameplayRecorder.busy()) return List.of("Finish the benchmark or recording before changing graphics settings.");
        ApplyResult applied = applyEntries(tier.label + " graphics", tierEntries(tier), true);
        List<String> result = new ArrayList<>(applied.messages());
        if (withVisuals && applied.success()) {
            String visuals = dev.felle.optimizations.compat.VisualsBridge.apply(tier.label);
            if (visuals != null) result.add(visuals);
        }
        return result;
    }

    static List<Entry> tierEntries(GraphicsTier tier) {
        Map<String, String> table = tier.settings();
        List<Entry> result = new ArrayList<>();
        // Video and Sodium options: this rung's own values.
        for (Entry e : entries()) {
            if (e.key().startsWith("feature.") || e.key().startsWith("effect.") || e.key().startsWith("setting.")) continue;
            String target = table.get(e.key());
            if (target != null) result.add(new Entry(e.key(), target, e.current(), e.setter(), e.validate()));
        }
        // Feature switches and particle effects follow the profile that matches the rung.
        for (Entry e : profileEntries(Profile.valueOf(tier.featureProfile()))) {
            if (e.key().startsWith("feature.") || e.key().startsWith("effect.") || e.key().equals("disabledParticles")) result.add(e);
        }
        return result;
    }

    private record ApplyResult(boolean success, String message) {
        List<String> messages() { return List.of(message); }
    }

    private static ApplyResult applyEntries(String label, List<Entry> entries, boolean heavy) {
        if (!Boot.settingsWritable())
            return new ApplyResult(false, "Settings unchanged. Check safe mode and manual configuration edits, then restart.");
        if (entries.stream().noneMatch(e -> !e.current().get().equals(e.target())))
            return new ApplyResult(true, "Your settings already match " + label + ".");
        try {
            JsonObject undo = Files.isRegularFile(undoFile()) ? readUndo() : new JsonObject();
            validateKnown(undo, entries);
            // Keep the first snapshot across repeated clicks, including previously-unchanged settings.
            if (!undo.has("graphicsPreset")) undo.addProperty("graphicsPreset", Minecraft.getInstance().options.graphicsPreset().get().name());
            for (Entry e : entries) if (!undo.has(e.key())) undo.addProperty(e.key(), e.current().get());
            writeUndo(undo);
        } catch (Exception ex) {
            return new ApplyResult(false, "Could not save the undo snapshot (" + ex.getMessage() + "). Settings unchanged.");
        }
        int changes = 0;
        boolean particleSettingsChanged = false;
        int oldMipmaps = Minecraft.getInstance().options.mipmapLevels().get();
        try {
            for (Entry e : entries) {
                if (e.current().get().equals(e.target())) continue;
                e.setter().accept(e.target());
                particleSettingsChanged |= e.key().startsWith("effect.") || e.key().equals("disabledParticles");
                changes++;
            }
            if (!Boot.settingsWritable()) throw new java.io.IOException("Configuration write failed");
            if (heavy) flush(oldMipmaps);
            else if (particleSettingsChanged) {
                Minecraft.getInstance().particleEngine.clearParticles();
            }
        } catch (Throwable ex) {
            FellesOptimizationsClient.LOG.warn("FellesOptimizations: optimization interrupted; undo snapshot retained", ex);
            return new ApplyResult(false, "Optimization interrupted after " + changes + " changes. The undo snapshot is available.");
        }
        return new ApplyResult(true, "Applied " + label + " to " + changes + " settings. Undo with /fellesopt preset undo.");
    }

    public static boolean canUndo() { return Files.isRegularFile(undoFile()); }

    /** Values covered by Optimize, also used to verify complete restoration in the dev client. */
    public static Map<String, String> currentSettings() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Entry e : entries()) values.put(e.key(), e.current().get());
        return values;
    }

    public static List<String> undo() {
        List<String> result = new ArrayList<>(undoOwn());
        if (Bench.running() || GameplayRecorder.busy() || canUndo() || !Boot.settingsWritable()) return result;
        String visuals = dev.felle.optimizations.compat.VisualsBridge.undo();
        if (visuals != null) result.add(visuals);
        return result;
    }

    /** Restores Minecraft's, Sodium's and this mod's settings only. */
    public static List<String> undoOwn() {
        if (Bench.running() || GameplayRecorder.busy()) return List.of("Finish the benchmark or recording before restoring settings.");
        if (!canUndo()) return List.of("Nothing to undo.");
        if (!Boot.settingsWritable()) return List.of("Undo snapshot kept. Check safe mode and manual configuration edits, then restart.");
        int oldMipmaps = Minecraft.getInstance().options.mipmapLevels().get();
        try {
            JsonObject undo = readUndo();
            List<Entry> restored = new ArrayList<>(entries());
            restored.add(disabledParticleEntry());
            var available = new java.util.HashSet<String>();
            for (Entry e : restored) available.add(e.key());
            available.add("graphicsPreset");
            for (String key : undo.keySet()) {
                if (!available.contains(key)) throw new IllegalStateException("Setting unavailable " + key);
                if (!undo.get(key).isJsonPrimitive()) throw new IllegalArgumentException("Invalid snapshot field " + key);
            }
            validateKnown(undo, restored);
            if (undo.has("graphicsPreset")) Minecraft.getInstance().options.graphicsPreset().set(GraphicsPreset.valueOf(undo.get("graphicsPreset").getAsString()));
            for (Entry e : restored) {
                if (undo.has(e.key()) && !e.current().get().equals(restorable(undo, e.key()))) e.setter().accept(restorable(undo, e.key()));
            }
            flush(oldMipmaps);
            for (Entry e : restored) {
                if (undo.has(e.key()) && !e.current().get().equals(restorable(undo, e.key())))
                    throw new IllegalStateException("Could not verify " + e.key());
            }
            if (!Boot.settingsWritable() || !undo.equals(readUndo())) throw new java.io.IOException("Settings changed while restoring");
            Files.delete(undoFile());
            return List.of("Restored your previous Minecraft, Sodium and FellesOptimizations settings.");
        } catch (Throwable ex) {
            FellesOptimizationsClient.LOG.warn("FellesOptimizations: could not undo optimization", ex);
            return List.of("Could not fully restore settings; the undo snapshot has been kept: " + ex.getMessage());
        }
    }

    /** Model face culling stays off even when an old snapshot had it on; demanding it back would block Undo forever. */
    static String restorable(JsonObject undo, String key) {
        return key.equals("feature." + Features.MODEL_BACKFACE_CULLING.id) ? "false" : undo.get(key).getAsString();
    }

    /** Recover covered options from the old Optimize snapshot when the applied value is still identifiable. */
    public static void recoverLegacyOptions() throws Exception {
        int oldMipmaps = Minecraft.getInstance().options.mipmapLevels().get();
        recoverLegacyOptions(PerformancePreset::entries, () -> flush(oldMipmaps));
    }

    @FunctionalInterface
    interface SaveOptions { void save() throws Exception; }

    static void recoverLegacyOptions(Supplier<List<Entry>> options, SaveOptions save) throws Exception {
        Path dir = Boot.configDir();
        Path receipt = dir.resolve("fellesoptimizations-lossless-options-done");
        Path snapshot = dir.resolve("fellesoptimizations-before-lossless-options.json");
        if (Files.exists(receipt)) return;
        String identity = Boot.migrationIdentity();
        if (identity == null) return;
        if (!Files.isRegularFile(snapshot) && !canUndo()) {
            Files.createFile(receipt);
            return;
        }

        List<Entry> covered = options.get().stream().filter(e -> legacyOption(e.key())).toList();
        JsonObject original;
        if (Files.isRegularFile(snapshot)) {
            original = SettingsFiles.readObject(Files.readString(snapshot, StandardCharsets.UTF_8));
            if (!original.has("_source") || !identity.equals(original.get("_source").getAsString())) return;
        } else {
            JsonObject legacy = readUndo();
            requireLegacyOwners(legacy, covered);
            validateKnown(legacy, covered);
            original = new JsonObject();
            original.addProperty("_source", identity);
            JsonObject after = new JsonObject();
            for (Entry entry : covered) {
                if (!legacy.has(entry.key())) continue;
                String restore = legacy.get(entry.key()).getAsString();
                String current = entry.current().get();
                if (!current.equals(legacyAppliedValue(entry, restore)) || restore.equals(current)) continue;
                original.addProperty(entry.key(), current);
                after.addProperty(entry.key(), restore);
            }
            original.add("_after", after);
            writeSnapshot(snapshot, original);
        }
        if (applyLegacy(original, covered, false)) save.save();
        Files.createFile(receipt);
    }

    /** Never issue a permanent completion receipt while part of the original profile is unavailable. */
    private static void requireLegacyOwners(JsonObject snapshot, List<Entry> covered) {
        for (String key : snapshot.keySet()) {
            if (key.startsWith("sodium.") && covered.stream().noneMatch(entry -> key.equals(entry.key())))
                throw new IllegalStateException("Setting unavailable " + key + ". Restore the matching Sodium version and restart.");
        }
    }

    /** Validate every covered value before the first setter can edit game or mod settings. */
    static void validateKnown(JsonObject snapshot, List<Entry> options) {
        for (Entry entry : options) {
            var value = snapshot.get(entry.key());
            if (value == null) continue;
            if (!value.isJsonPrimitive()) throw new IllegalArgumentException("Invalid snapshot field " + entry.key());
            entry.validate().accept(value.getAsString());
        }
    }

    static boolean applyLegacy(JsonObject original, List<Entry> covered, boolean undo) {
        JsonObject after = original.getAsJsonObject("_after");
        if (after == null) throw new IllegalArgumentException("Missing legacy graphics changes");
        requireLegacyOwners(original, covered);
        requireLegacyOwners(after, covered);
        validateKnown(original, covered);
        validateKnown(after, covered);
        for (Entry entry : covered) {
            if (original.has(entry.key()) != after.has(entry.key()))
                throw new IllegalArgumentException("Incomplete legacy graphics change " + entry.key());
        }
        JsonObject expected = undo ? after : original;
        JsonObject wanted = undo ? original : after;
        boolean changed = false;
        for (Entry entry : covered) {
            if (!expected.has(entry.key())) continue;
            String current = entry.current().get();
            String next = wanted.get(entry.key()).getAsString();
            // A manual edit, or an option already restored by a previous interrupted launch.
            if (!current.equals(expected.get(entry.key()).getAsString()) || current.equals(next)) continue;
            entry.setter().accept(next);
            if (!next.equals(entry.current().get())) throw new IllegalStateException("Could not verify " + entry.key());
            changed = true;
        }
        return changed;
    }

    private static boolean legacyOption(String key) {
        return !key.startsWith("feature.") && !key.startsWith("effect.") && !key.startsWith("setting.");
    }

    private static String legacyAppliedValue(Entry entry, String original) {
        var policy = OptimizationPolicy.choose(hardware());
        return switch (entry.key()) {
            case "renderDistance" -> Integer.toString(Math.min(Integer.parseInt(original), policy.renderDistance()));
            case "simulationDistance" -> Integer.toString(Math.min(Integer.parseInt(original), policy.simulationDistance()));
            case "entityDistanceScaling" -> Double.toString(Math.min(Double.parseDouble(original), policy.entityDistance()));
            default -> entry.target();
        };
    }

    public static void restoreLegacyOptionSnapshot() throws Exception {
        int oldMipmaps = Minecraft.getInstance().options.mipmapLevels().get();
        restoreLegacyOptionSnapshot(PerformancePreset::entries, () -> flush(oldMipmaps));
    }

    static void restoreLegacyOptionSnapshot(Supplier<List<Entry>> options, SaveOptions save) throws Exception {
        String identity = Boot.migrationIdentity();
        if (identity == null) return;
        // The user explicitly reversed the migration. Never resume its forward pass on a subsequent restart.
        Path receipt = Boot.configDir().resolve("fellesoptimizations-lossless-options-done");
        if (Files.notExists(receipt)) Files.createFile(receipt);
        Path snapshot = Boot.configDir().resolve("fellesoptimizations-before-lossless-options.json");
        if (!Files.isRegularFile(snapshot)) return;
        JsonObject original = SettingsFiles.readObject(Files.readString(snapshot, StandardCharsets.UTF_8));
        if (!original.has("_source") || !identity.equals(original.get("_source").getAsString())) return;
        List<Entry> covered = options.get().stream().filter(e -> legacyOption(e.key())).toList();
        if (applyLegacy(original, covered, true)) save.save();
    }

    private static void flush(int oldMipmaps) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        mc.options.save();
        mc.particleEngine.clearParticles();
        if (FabricLoader.getInstance().isModLoaded("sodium")) {
            try {
                SodiumPerformanceSettings.save();
            } catch (LinkageError error) {
                FellesOptimizationsClient.LOG.debug("Sodium options adapter unavailable", error);
            }
        }
        if (mc.level != null) mc.levelExtractor.allChanged();
        if (oldMipmaps != mc.options.mipmapLevels().get()) {
            mc.updateMaxMipLevel(mc.options.mipmapLevels().get());
            mc.delayTextureReload();
        }
    }

    private static JsonObject readUndo() throws Exception {
        return SettingsFiles.readObject(Files.readString(undoFile(), StandardCharsets.UTF_8));
    }

    private static void writeUndo(JsonObject undo) throws Exception {
        writeSnapshot(undoFile(), undo);
    }

    private static void writeSnapshot(Path file, JsonObject undo) throws Exception {
        SettingsFiles.write(file, GSON.toJson(undo));
    }

    private static Path undoFile() {
        Path dir = Boot.configDir();
        if (dir == null) dir = Minecraft.getInstance().gameDirectory.toPath().resolve("config");
        return dir.resolve("fellesoptimizations-preset-undo.json");
    }
}
