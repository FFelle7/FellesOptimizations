package dev.felle.optimizations.core;

import java.util.List;

/**
 * A whole-number tuning value stored in {@code config/fellesoptimizations.json} under {@code "settings"}.
 * Must not reference Minecraft classes: the config is read before the game loads.
 */
public final class Setting {
    public final String key;
    public final String description;
    public final int defaultValue, min, max;
    private volatile int value;

    private Setting(String key, int defaultValue, int min, int max, String description) {
        this.key = key;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        this.description = description;
        this.value = defaultValue;
    }

    /** The current value; read on hot paths. */
    public int get() { return value; }

    /** Sets the value, clamped to its range. Returns the value actually stored. */
    public int set(int v) {
        value = clamp(v);
        return value;
    }

    public int clamp(int v) { return Math.max(min, Math.min(max, v)); }

    public static final Setting ENTITY_BUDGET = new Setting("entity_budget", 150, 1, 4096,
        "entity_budget: how many of the nearest non-player entities in view are drawn.");
    public static final Setting SIGN_TEXT_DISTANCE = new Setting("sign_text_distance", 32, 4, 256,
        "sign_text_distance: sign text further away than this many blocks is not drawn.");
    public static final Setting ITEM_LOD_DISTANCE = new Setting("dropped_item_lod_distance", 16, 2, 256,
        "dropped_item_lod_distance: dropped stacks further away than this many blocks draw one item model.");
    public static final Setting HIDDEN_TICK_INTERVAL = new Setting("hidden_entity_tick_interval", 4, 2, 20,
        "hidden_entity_tick_interval: hidden distant mobs run their client tick once every this many ticks.");
    public static final Setting HIDDEN_TICK_DISTANCE = new Setting("hidden_entity_tick_distance", 16, 0, 512,
        "hidden_entity_tick_distance: only mobs at least this many blocks from the camera are slowed down.");
    public static final Setting GOVERNOR_MIN_DISTANCE = new Setting("server_governor_min_distance", 5, 2, 32,
        "server_governor_min_distance: the governor never lowers the simulation distance below this.");
    public static final Setting PREGEN_PARALLEL = new Setting("pregen_parallel", 8, 1, 64,
        "pregen_parallel: chunks /fellesopt pregen generates at the same time.");

    public static final List<Setting> ALL = List.of(ENTITY_BUDGET, SIGN_TEXT_DISTANCE, ITEM_LOD_DISTANCE, HIDDEN_TICK_INTERVAL,
        HIDDEN_TICK_DISTANCE, GOVERNOR_MIN_DISTANCE, PREGEN_PARALLEL);

    public static Setting byKey(String key) {
        for (Setting s : ALL) if (s.key.equals(key)) return s;
        return null;
    }
}
