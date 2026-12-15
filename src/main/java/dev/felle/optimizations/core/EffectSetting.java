package dev.felle.optimizations.core;

import java.util.List;

/** Extra visual switches. Defaults preserve vanilla; safe to load before Minecraft. */
public enum EffectSetting {
    PARTICLES("particles", "Particles", "Enable particle effects. Turning this off skips particle spawning, ticking and rendering."),
    BLOCK_PARTICLES("block_particles", "Block debris", "Show block breaking and block hit debris, including particles created directly by mods."),
    ITEM_PICKUP("item_pickup_particles", "Item pickup animation", "Show items flying towards players when picked up.");

    public static final List<EffectSetting> ALL = List.of(values());
    public final String key, title, description;
    private volatile boolean enabled = true;

    EffectSetting(String key, String title, String description) {
        this.key = key;
        this.title = title;
        this.description = description;
    }

    public boolean get() { return enabled; }
    public void set(boolean enabled) { this.enabled = enabled; }
}
