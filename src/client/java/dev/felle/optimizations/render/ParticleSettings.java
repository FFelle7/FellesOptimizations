package dev.felle.optimizations.render;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.EffectSetting;
import dev.felle.optimizations.core.Features;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.particle.ItemPickupParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;

public final class ParticleSettings {
    public static final AtomicLong BLOCKED = new AtomicLong();

    private ParticleSettings() {}

    public static boolean blockType(ParticleOptions options) {
        if (!Features.PARTICLE_SETTINGS.active()) return false;
        try {
            boolean block = !EffectSetting.PARTICLES.get()
                || (Boot.hasDisabledParticles() && !Boot.particleEnabled(BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType()).toString()));
            if (block) BLOCKED.incrementAndGet();
            return block;
        } catch (Throwable t) {
            Features.PARTICLE_SETTINGS.fail("particle type", t);
            return false;
        }
    }

    /** Also covers directly-created particles which bypass registered particle providers. */
    public static boolean blockDirect(Particle particle) {
        if (!Features.PARTICLE_SETTINGS.active()) return false;
        try {
            boolean block = !EffectSetting.PARTICLES.get()
                || (!EffectSetting.BLOCK_PARTICLES.get() && particle instanceof TerrainParticle)
                || (!EffectSetting.ITEM_PICKUP.get() && particle instanceof ItemPickupParticle);
            if (block) BLOCKED.incrementAndGet();
            return block;
        } catch (Throwable t) {
            Features.PARTICLE_SETTINGS.fail("direct particle", t);
            return false;
        }
    }
}
