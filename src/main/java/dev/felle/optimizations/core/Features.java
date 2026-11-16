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

    /** Particles inside blocks the camera cannot see are not extracted. */
    public static final Feature PARTICLE_CULLING = Feature.builder("particle_culling", Tier.SAFE)
        .description("Skips particles inside blocks that are hidden behind solid blocks.")
        .mixins("culling.particle")
        .requires(VISIBILITY)
        .runtimeSwitchable()
        .build();

    /** Sign text on the side of the board that faces away from the camera is not built. */
    public static final Feature SIGN_TEXT_CULLING = Feature.builder("sign_text_culling", Tier.SAFE)
        .description("Skips sign text on the side of the board facing away from you; the board hides it anyway.")
        .conflicts(MORE_CULLING)
        .mixins("culling.signtext")
        .runtimeSwitchable()
        .build();

    public static final Feature SIGN_TEXT_DISTANCE = Feature.builder("sign_text_distance", Tier.VISUAL)
        .description("Hides sign text further away than sign_text_distance blocks (default 32), where it is unreadable.")
        .conflicts(MORE_CULLING)
        .mixins("culling.signdistance")
        .runtimeSwitchable()
        .build();

    /** Invisible, empty armour stands with a visible name (holograms) submit only their name tag. */
    public static final Feature HOLOGRAM_FAST_PATH = Feature.builder("hologram_fast_path", Tier.SAFE)
        .description("Invisible, empty armour stands showing a name (holograms) draw only that name, skipping the model work.")
        .requires(ENTITY_CULLING)
        .runtimeSwitchable()
        .build();

    public static final Feature ENTITY_BUDGET = Feature.builder("entity_budget", Tier.VISUAL)
        .description("Draws only the nearest entity_budget entities in view (default 150). Players, bosses and glowing entities always draw.")
        .mixins("culling.budget")
        .runtimeSwitchable()
        .build();

    /** Mobs the server controls skip the client crowding scan when it cannot find the local player. */
    public static final Feature CLIENT_PUSH_SKIP = Feature.builder("client_push_skip", Tier.SAFE)
        .description("Skips the client-side crowding scan of server-controlled mobs that are not touching you; it could only ever find you.")
        .mixins("sim.push")
        .runtimeSwitchable()
        .build();

    public static final Feature HIDDEN_ENTITY_TICKS = Feature.builder("hidden_entity_ticks", Tier.VISUAL)
        .description("Mobs hidden behind walls and far away run their client tick less often; positions keep updating every tick.")
        .mixins("sim.hiddenticks")
        .requires(ENTITY_CULLING)
        .runtimeSwitchable()
        .build();

    /** Particles reuse their light value within one client tick. */
    public static final Feature PARTICLE_LIGHT_CACHE = Feature.builder("particle_light_cache", Tier.SAFE)
        .description("Particles look up their light once per tick instead of every frame.")
        .mixins("render.particlelight")
        .runtimeSwitchable()
        .build();

    public static final Feature DROPPED_ITEM_LOD = Feature.builder("dropped_item_lod", Tier.VISUAL)
        .description("Dropped stacks further away than dropped_item_lod_distance blocks (default 16) draw one item model instead of up to five.")
        .mixins("render.itemlod")
        .runtimeSwitchable()
        .build();

    /** Background world-generation workers run one step below the render thread. */
    public static final Feature WORKER_PRIORITY = Feature.builder("worker_priority", Tier.SAFE)
        .description("Runs Minecraft's background worker threads one priority step below the render and server threads.")
        .runtimeSwitchable()
        .build();

    public static final Feature SERVER_GOVERNOR = Feature.builder("server_governor", Tier.AGGRESSIVE)
        .description("Singleplayer: lowers the simulation distance while the world can't keep 20 ticks per second, and restores it afterwards.")
        .runtimeSwitchable()
        .build();

    public static final List<Feature> ALL = List.of(DIAGNOSTICS, VISIBILITY, ENTITY_CULLING, BLOCK_ENTITY_CULLING, PARTICLE_CULLING,
        SIGN_TEXT_CULLING, SIGN_TEXT_DISTANCE, HOLOGRAM_FAST_PATH, ENTITY_BUDGET, CLIENT_PUSH_SKIP, HIDDEN_ENTITY_TICKS,
        PARTICLE_LIGHT_CACHE, DROPPED_ITEM_LOD, WORKER_PRIORITY, SERVER_GOVERNOR);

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
