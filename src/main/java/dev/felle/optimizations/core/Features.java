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

    /** Hooks for user-selected effects; with default settings every particle passes through. */
    public static final Feature PARTICLE_SETTINGS = Feature.builder("particle_settings", Tier.SAFE)
        .description("User controls for particle types, block debris and pickup effects.")
        .mixins("render.particlesettings")
        .internal()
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
        .description("Mobs and players you cannot see (behind walls or outside the view) and far away run their client tick less often; positions keep updating every tick.")
        .mixins("sim.hiddenticks")
        .requires(ENTITY_CULLING)
        .runtimeSwitchable()
        .build();

    /** Particles reuse compatible base light values within one extraction. */
    public static final Feature PARTICLE_LIGHT_CACHE = Feature.builder("particle_light_cache", Tier.SAFE)
        .description("Shares base light lookups at the same block within a particle extraction.")
        // The cache already rejects these lighting owners. Avoid installing unreachable hot-loop wrappers.
        .conflicts("fellesvisuals", "lambdynlights")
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

    /** Remembers which model submission (render type, tint) is being turned into vertices; used by the cube features. */
    public static final Feature MODEL_CONTEXT = Feature.builder("model_context", Tier.SAFE)
        .description("Tracks the model being built so the cube features know its texture and tint.")
        .mixins("render.modelcontext")
        .internal()
        .build();

    /** Cube faces that face away from the camera, on cubes whose texture is fully opaque, are not built (Sodium). VISUAL: see the pixel test. */
    public static final Feature MODEL_BACKFACE_CULLING = Feature.builder("model_backface_culling", Tier.VISUAL)
        .description("Skips the far faces of fully opaque model cubes (player bodies, opaque armour). Measured: may change single pixels along model edges, where vanilla's far faces win depth ties.")
        .mixins("render.cubeface")
        .requires(MODEL_CONTEXT)
        .runtimeSwitchable()
        .build();

    /** Cubes whose texture is fully transparent (empty skin overlays) are not built at all. */
    public static final Feature EMPTY_CUBE_SKIP = Feature.builder("empty_cube_skip", Tier.SAFE)
        .description("Skips model cubes whose texture is completely transparent, such as empty hat, jacket and sleeve layers.")
        .mixins("render.emptycube")
        .requires(MODEL_CONTEXT)
        .runtimeSwitchable()
        .build();

    /** Item quads facing away from the camera are not built; the item pipelines cull them on the GPU anyway. */
    public static final Feature ITEM_BACKFACE_CULLING = Feature.builder("item_backface_culling", Tier.SAFE)
        .description("Skips the sides of held and dropped items that face away from you; the graphics card discards them anyway.")
        .mixins("render.itemface")
        .runtimeSwitchable()
        .build();

    /** Shared hook into the locator bar for the two features below. */
    public static final Feature LOCATOR_BAR = Feature.builder("locator_bar", Tier.SAFE)
        .description("Hook into the locator bar used by locator_bar_merge and locator_bar_limit.")
        .mixins("hud.locator")
        .internal()
        .build();

    public static final Feature LOCATOR_BAR_MERGE = Feature.builder("locator_bar_merge", Tier.SAFE)
        .description("Locator bar looks exactly like vanilla, but icons hidden under an identical icon are skipped and players are sorted without waste.")
        .requires(LOCATOR_BAR)
        .runtimeSwitchable()
        .build();

    public static final Feature LOCATOR_BAR_LIMIT = Feature.builder("locator_bar_limit", Tier.VISUAL)
        .description("Locator bar shows only the nearest locator_bar_max_icons players (default 32).")
        .requires(LOCATOR_BAR)
        .runtimeSwitchable()
        .build();

    public static final Feature DISTANT_ITEM_DETAIL = Feature.builder("distant_item_detail", Tier.VISUAL)
        .description("Flat items (swords, totems) further than distant_detail_distance blocks draw only their front and back, without the thin edges.")
        .mixins("render.faritem")
        .runtimeSwitchable()
        .build();

    public static final Feature DISTANT_ANIMATION = Feature.builder("distant_animation_half_rate", Tier.VISUAL)
        .description("Players and mobs further than distant_detail_distance blocks update their animation every other frame; their position stays smooth.")
        .mixins("render.faranim")
        .runtimeSwitchable()
        .build();

    public static final Feature NAME_TAG_DISTANCE = Feature.builder("name_tag_distance", Tier.VISUAL)
        .description("Hides name tags further away than name_tag_max_distance blocks (default 32; vanilla shows them to 64).")
        .mixins("render.nametag")
        .runtimeSwitchable()
        .build();

    public static final Feature MAP_COLOR_UPDATES = Feature.builder("map_color_updates", Tier.SAFE)
        .description("Experimental: skip unchanged map color conversions and uploads.")
        .conflicts(IMMEDIATELY_FAST)
        .mixins("render.maptexture")
        .runtimeSwitchable()
        .build();

    public static final Feature IDLE_FURNACE = Feature.builder("idle_furnace", Tier.SAFE)
        .description("Experimental: skips provably idle ordinary furnace ticks on the server.")
        .conflicts(LITHIUM, "servercore")
        .mixins("server.furnace")
        .runtimeSwitchable()
        .build();

    public static final List<Feature> ALL = List.of(DIAGNOSTICS, VISIBILITY, ENTITY_CULLING, BLOCK_ENTITY_CULLING, PARTICLE_CULLING,
        SIGN_TEXT_CULLING, SIGN_TEXT_DISTANCE, HOLOGRAM_FAST_PATH, ENTITY_BUDGET, CLIENT_PUSH_SKIP, HIDDEN_ENTITY_TICKS,
        PARTICLE_LIGHT_CACHE, DROPPED_ITEM_LOD, WORKER_PRIORITY, SERVER_GOVERNOR, MODEL_CONTEXT, MODEL_BACKFACE_CULLING,
        EMPTY_CUBE_SKIP, ITEM_BACKFACE_CULLING, LOCATOR_BAR, LOCATOR_BAR_MERGE, LOCATOR_BAR_LIMIT, DISTANT_ITEM_DETAIL,
        DISTANT_ANIMATION, NAME_TAG_DISTANCE, PARTICLE_SETTINGS, MAP_COLOR_UPDATES, IDLE_FURNACE);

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
