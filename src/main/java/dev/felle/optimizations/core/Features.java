package dev.felle.optimizations.core;

import java.util.List;

/**
 * The feature registry. Must not reference Minecraft classes: the mixin gate reads it before the game loads.
 *
 * <p>Later phases add their features here; each one names the mods it stands down for.
 */
public final class Features {
    private Features() {}

    /** Mod ids of the optimization mods this mod replaces. A feature stands down when its original is installed. */
    public static final String LITHIUM = "lithium";
    public static final String ENTITY_CULLING_MOD = "entityculling";
    public static final String MORE_CULLING = "moreculling";
    public static final String DYNAMIC_FPS = "dynamic_fps";
    public static final String FERRITECORE = "ferritecore";
    public static final String BAD_OPTIMIZATIONS = "badoptimizations";
    public static final String IMMEDIATELY_FAST = "immediatelyfast";
    public static final String KRYPTON = "krypton";
    public static final String ENHANCED_BLOCK_ENTITIES = "enhancedblockentities";

    public static final List<String> KNOWN_MODS = List.of(LITHIUM, ENTITY_CULLING_MOD, MORE_CULLING, DYNAMIC_FPS, FERRITECORE,
        BAD_OPTIMIZATIONS, IMMEDIATELY_FAST, KRYPTON, ENHANCED_BLOCK_ENTITIES);

    /** Frame timing for /fellesopt stats, bench and stutter attribution. */
    public static final Feature DIAGNOSTICS = Feature.builder("diagnostics", Tier.SAFE)
        .description("Frame timing for /fellesopt stats, bench and stutter attribution.")
        .mixins("core.diag")
        .internal()
        .build();

    /** Shared occlusion volume and ray-casting worker used by every culling feature. */
    public static final Feature VISIBILITY = Feature.builder("visibility", Tier.SAFE)
        .description("Shared occlusion volume and background ray casting used by the culling features.")
        .mixins("culling.visibility")
        .internal()
        .build();

    /** Skips entities hidden behind solid blocks. */
    public static final Feature ENTITY_CULLING = Feature.builder("entity_culling", Tier.SAFE)
        .description("Skips entities that are hidden behind solid blocks.")
        .conflicts(ENTITY_CULLING_MOD)
        .mixins("culling.entity")
        .requires(VISIBILITY)
        .runtimeSwitchable()
        .build();

    public static final Feature BLOCK_ENTITY_CULLING = Feature.builder("block_entity_culling", Tier.SAFE)
        .description("Skips bounded block-entity renderers hidden behind solid blocks; preserves global and breaking objects.")
        .conflicts(ENTITY_CULLING_MOD)
        .mixins("culling.blockentity")
        .requires(VISIBILITY)
        .runtimeSwitchable()
        .build();

    public static final List<Feature> ALL = List.of(DIAGNOSTICS, VISIBILITY, ENTITY_CULLING, BLOCK_ENTITY_CULLING);

    public static Feature byId(String id) {
        for (Feature f : ALL) if (f.id.equals(id)) return f;
        return null;
    }

    private static final String MIXIN_ROOT = "dev.felle.optimizations.mixin.";

    /** The feature that owns a mixin class, by package; null when the mixin belongs to no feature. */
    public static Feature forMixin(String mixinClassName) {
        if (!mixinClassName.startsWith(MIXIN_ROOT)) return null;
        String rel = mixinClassName.substring(MIXIN_ROOT.length());
        Feature best = null;
        for (Feature f : ALL) {
            if (f.mixinPackage == null) continue;
            if (rel.startsWith(f.mixinPackage + ".") && (best == null || f.mixinPackage.length() > best.mixinPackage.length())) best = f;
        }
        return best;
    }
}
