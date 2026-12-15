package dev.felle.optimizations.compat;

import static dev.felle.optimizations.diag.PerformancePreset.entry;

import dev.felle.optimizations.diag.PerformancePreset.Entry;
import java.io.IOException;
import java.util.List;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.gui.SodiumOptions;
import net.caffeinemc.mods.sodium.client.render.chunk.DeferMode;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.QuadSplittingMode;
import com.mojang.renderpearl.api.textures.FilterMode;

/** Loaded only with Sodium. Uses configuration objects, never renderer internals. */
public final class SodiumPerformanceSettings {
    private SodiumPerformanceSettings() {}

    public static List<Entry> entries() {
        var o = SodiumClientMod.options();
        if (o.isReadOnly()) return List.of();
        var p = o.performance;
        var q = o.quality;
        return List.of(
            entry("sodium.chunkBuilderThreads", 0, () -> p.chunkBuilderThreads, v -> p.chunkBuilderThreads = v, Integer::valueOf),
            entry("sodium.chunkBuildDeferMode", DeferMode.ALWAYS, () -> p.chunkBuildDeferMode, v -> p.chunkBuildDeferMode = v, DeferMode::valueOf),
            entry("sodium.animateOnlyVisibleTextures", true, () -> p.animateOnlyVisibleTextures, v -> p.animateOnlyVisibleTextures = v, Boolean::valueOf),
            entry("sodium.useEntityCulling", true, () -> p.useEntityCulling, v -> p.useEntityCulling = v, Boolean::valueOf),
            entry("sodium.useFogOcclusion", true, () -> p.useFogOcclusion, v -> p.useFogOcclusion = v, Boolean::valueOf),
            entry("sodium.useBlockFaceCulling", true, () -> p.useBlockFaceCulling, v -> p.useBlockFaceCulling = v, Boolean::valueOf),
            entry("sodium.quadSplittingMode", QuadSplittingMode.OFF, () -> p.quadSplittingMode, v -> p.quadSplittingMode = v, QuadSplittingMode::valueOf),
            entry("sodium.hiddenFluidCulling", true, () -> q.hiddenFluidCulling, v -> q.hiddenFluidCulling = v, Boolean::valueOf),
            entry("sodium.improvedFluidShaping", false, () -> q.improvedFluidShaping, v -> q.improvedFluidShaping = v, Boolean::valueOf),
            entry("sodium.useClosestPointEntitySort", false, () -> q.useClosestPointEntitySort, v -> q.useClosestPointEntitySort = v, Boolean::valueOf),
            entry("sodium.pixelFilteringMode", FilterMode.NEAREST, () -> q.pixelFilteringMode, v -> q.pixelFilteringMode = v, FilterMode::valueOf),
            entry("sodium.enableMemoryTracing", false, () -> o.advanced.enableMemoryTracing, v -> o.advanced.enableMemoryTracing = v, Boolean::valueOf)
        );
    }

    public static void save() throws IOException {
        if (!SodiumClientMod.options().isReadOnly()) SodiumOptions.writeToDisk(SodiumClientMod.options());
    }
}
