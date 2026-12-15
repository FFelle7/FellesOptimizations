package dev.felle.optimizations.core;

import java.util.function.Predicate;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import static dev.felle.optimizations.core.ExperimentalFlags.*;

/** One compatibility decision for both the mixin gate and on-demand health snapshots. */
public final class ExperimentalOwnership {
    private ExperimentalOwnership() {}
    public static String blocked(String key) {
        var loader = FabricLoader.getInstance();
        return blocked(key, loader::isModLoaded, PARALLEL_WORLDGEN.equals(key) && loader.getEnvironmentType() == EnvType.SERVER,
            Runtime.getRuntime().availableProcessors());
    }
    static String blocked(String key, Predicate<String> loaded, boolean dedicated) {
        return blocked(key, loaded, dedicated, Runtime.getRuntime().availableProcessors());
    }
    static String blocked(String key, Predicate<String> loaded, boolean dedicated, int cpuCores) {
        if (PARALLEL_WORLDGEN.equals(key) && !dedicated && cpuCores <= 3) return "low core count";
        String[] conflicts = switch (key) {
            case BULK_PALETTE_WRITE, SHARED_CHUNK_SECTIONS -> new String[]{"vmp","c2me"};
            case SHARED_CHUNK_LIGHT -> new String[]{"vmp","c2me","scalablelux","starlight"};
            case COW_LIGHT_STORAGE -> new String[]{"scalablelux","starlight","phosphor","moonrise"};
            case FAST_ENCHANTMENT_ITER, EMPTY_SECTION_COLLISION -> new String[]{"lithium"};
            case FAST_WORLDGEN, PARALLEL_WORLDGEN -> new String[]{"c2me"};
            case SMOOTH_AUTOSAVE -> new String[]{"servercore"};
            case DIRECTIONAL_CHUNK_SEND -> new String[]{"vmp"};
            default -> null;
        };
        if (conflicts != null) for (String id : conflicts) if (loaded.test(id)) return "compatibility: " + id;
        return null;
    }
}
