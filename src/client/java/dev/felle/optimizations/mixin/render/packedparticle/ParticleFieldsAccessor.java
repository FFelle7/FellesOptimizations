package dev.felle.optimizations.mixin.render.packedparticle;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Particle.class)
public interface ParticleFieldsAccessor {
    @Accessor("level") ClientLevel fellesopt$level();
    @Accessor("x") double fellesopt$x();
    @Accessor("y") double fellesopt$y();
    @Accessor("z") double fellesopt$z();
    @Accessor("xo") double fellesopt$xo();
    @Accessor("yo") double fellesopt$yo();
    @Accessor("zo") double fellesopt$zo();
    @Accessor("xd") double fellesopt$xd();
    @Accessor("yd") double fellesopt$yd();
    @Accessor("zd") double fellesopt$zd();
    @Accessor("lifetime") int fellesopt$lifetime();
    @Accessor("age") int fellesopt$age();
    @Accessor("gravity") float fellesopt$gravity();
    @Accessor("friction") float fellesopt$friction();
    @Accessor("hasPhysics") boolean fellesopt$hasPhysics();
    @Accessor("onGround") boolean fellesopt$onGround();
    @Accessor("stoppedByCollision") boolean fellesopt$stoppedByCollision();
    @Accessor("speedUpWhenYMotionIsBlocked") boolean fellesopt$speedUpWhenYMotionIsBlocked();
    @Accessor("bb") AABB fellesopt$bb();
}
