package dev.felle.optimizations.mixin.render.packedparticle;

import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import dev.felle.optimizations.render.particle.PackedCombatParticles;
import dev.felle.optimizations.render.particle.PackedTownParticles;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.CritParticle;
import net.minecraft.client.particle.ExplodeParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.SuspendedTownParticle;
import net.minecraft.client.particle.TotemParticle;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticleGroupRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Integrates {@link PackedTownParticles} and {@link PackedCombatParticles} (Crit, Totem, Explode) into
 * {@link QuadParticleGroup} for {@code ParticleRenderType.SINGLE_QUADS} (P1, gated by
 * {@code -Dfellesopt.packedParticles=true}), with zero-copy direct streaming into
 * {@link GpuInstancedParticleRenderer} when {@code -Dfellesopt.gpuInstancedParticles=true} is also active.
 */
@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupPackedMixin extends ParticleGroup<SingleQuadParticle> {
    @Shadow @Final private ParticleRenderType particleType;
    @Shadow @Final private QuadParticleRenderState particleTypeRenderState;

    @Unique private PackedTownParticles fellesopt$packed;
    @Unique private PackedCombatParticles fellesopt$combat;
    @Unique private ClientLevel fellesopt$lastLevel;

    protected QuadParticleGroupPackedMixin(ParticleEngine engine) {
        super(engine);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void fellesopt$initPacked(ParticleEngine engine, ParticleRenderType type, CallbackInfo ci) {
        if (type == ParticleRenderType.SINGLE_QUADS) {
            this.fellesopt$packed = new PackedTownParticles();
            this.fellesopt$combat = new PackedCombatParticles();
        }
    }

    @Override
    public boolean isEmpty() {
        return super.isEmpty()
            && (fellesopt$packed == null || fellesopt$packed.isEmpty())
            && (fellesopt$combat == null || fellesopt$combat.isEmpty());
    }

    @Override
    public int size() {
        return super.size()
            + (fellesopt$packed != null ? fellesopt$packed.size() : 0)
            + (fellesopt$combat != null ? fellesopt$combat.size() : 0);
    }

    @Override
    public boolean add(Particle particle) {
        if (fellesopt$packed == null) {
            return super.add(particle);
        }
        int totalSize = size();
        if (!PackedTownParticles.shouldAdmit(totalSize, this.engine.getRandom())) {
            return false;
        }
        if (particle != null && particle.isAlive()
            && particle.getParticleLimit().isEmpty()
            && particle instanceof PackedTownParticles.NonEscapingTag tag && tag.fellesopt$isNonEscaping()) {
            Class<?> cls = particle.getClass();
            ParticleFieldsAccessor pAcc = (ParticleFieldsAccessor) particle;
            SingleQuadParticleFieldsAccessor qAcc = (SingleQuadParticleFieldsAccessor) particle;
            if (qAcc.fellesopt$roll() == 0.0f && qAcc.fellesopt$oRoll() == 0.0f && qAcc.fellesopt$sprite() != null) {
                AABB bb = pAcc.fellesopt$bb();
                if (bb != null) {
                    if (cls == SuspendedTownParticle.class && ExperimentalFlags.packedTownParticles()) {
                        if (fellesopt$packed.append(
                            pAcc.fellesopt$x(), pAcc.fellesopt$y(), pAcc.fellesopt$z(),
                            pAcc.fellesopt$xo(), pAcc.fellesopt$yo(), pAcc.fellesopt$zo(),
                            bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
                            pAcc.fellesopt$xd(), pAcc.fellesopt$yd(), pAcc.fellesopt$zd(),
                            pAcc.fellesopt$lifetime(), qAcc.fellesopt$quadSize(),
                            qAcc.fellesopt$alpha(), qAcc.fellesopt$rCol(), qAcc.fellesopt$gCol(), qAcc.fellesopt$bCol(),
                            qAcc.fellesopt$sprite())) {
                            fellesopt$lastLevel = pAcc.fellesopt$level();
                            DirectPackedParticleBridge.admittedTown++;
                            return true;
                        }
                    } else if (!pAcc.fellesopt$speedUpWhenYMotionIsBlocked()) {
                        byte kind = 0;
                        SpriteSet set = null;
                        if (cls == CritParticle.class && ExperimentalFlags.packedCritParticles()) {
                            kind = PackedCombatParticles.KIND_CRIT;
                        } else if (cls == TotemParticle.class && ExperimentalFlags.packedTotemParticles()) {
                            SimpleAnimatedParticleFieldsAccessor sa = (SimpleAnimatedParticleFieldsAccessor) particle;
                            if (!sa.fellesopt$hasFade()) {
                                kind = PackedCombatParticles.KIND_TOTEM;
                                set = sa.fellesopt$sprites();
                            }
                        } else if (cls == ExplodeParticle.class && ExperimentalFlags.packedExplodeParticles()) {
                            kind = PackedCombatParticles.KIND_EXPLODE;
                            set = ((ExplodeParticleFieldsAccessor) particle).fellesopt$sprites();
                        }
                        if (kind != 0 && fellesopt$combat.append(
                            kind, pAcc.fellesopt$hasPhysics(), pAcc.fellesopt$onGround(), pAcc.fellesopt$stoppedByCollision(),
                            pAcc.fellesopt$x(), pAcc.fellesopt$y(), pAcc.fellesopt$z(),
                            pAcc.fellesopt$xo(), pAcc.fellesopt$yo(), pAcc.fellesopt$zo(),
                            bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ,
                            pAcc.fellesopt$xd(), pAcc.fellesopt$yd(), pAcc.fellesopt$zd(),
                            pAcc.fellesopt$gravity(), pAcc.fellesopt$friction(), qAcc.fellesopt$quadSize(),
                            qAcc.fellesopt$rCol(), qAcc.fellesopt$gCol(), qAcc.fellesopt$bCol(), qAcc.fellesopt$alpha(),
                            pAcc.fellesopt$age(), pAcc.fellesopt$lifetime(),
                            qAcc.fellesopt$sprite(), set)) {
                            fellesopt$lastLevel = pAcc.fellesopt$level();
                            if (kind == PackedCombatParticles.KIND_CRIT) DirectPackedParticleBridge.admittedCrit++;
                            else if (kind == PackedCombatParticles.KIND_TOTEM) DirectPackedParticleBridge.admittedTotem++;
                            else DirectPackedParticleBridge.admittedExplode++;
                            return true;
                        }
                    }
                }
            }
        }
        // Admission already passed against the shared totalSize; append directly to vanilla object queue.
        this.particles.add((SingleQuadParticle) particle);
        return true;
    }

    @Override
    public void tickParticles() {
        super.tickParticles();
        if (fellesopt$packed != null && !fellesopt$packed.isEmpty()) {
            fellesopt$packed.tick();
        }
        if (fellesopt$combat != null && !fellesopt$combat.isEmpty()) {
            fellesopt$combat.tick(fellesopt$lastLevel);
        }
    }

    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void fellesopt$extractPacked(Frustum frustum, Camera camera, float partialTick,
                                         CallbackInfoReturnable<ParticleGroupRenderState> cir) {
        boolean hasTown = fellesopt$packed != null && !fellesopt$packed.isEmpty();
        boolean hasCombat = fellesopt$combat != null && !fellesopt$combat.isEmpty();
        if ((!hasTown && !hasCombat) || fellesopt$lastLevel == null) return;

        if (GpuInstancedParticleRenderer.instance().canAcceptDirectPacked()) {
            DirectPackedParticleBridge.register(
                this.particleTypeRenderState,
                hasTown ? fellesopt$packed : null,
                hasCombat ? fellesopt$combat : null,
                fellesopt$lastLevel, frustum, camera, partialTick);
            return;
        }
        if (hasTown) {
            fellesopt$packed.extract(this.particleTypeRenderState, fellesopt$lastLevel, frustum, camera, partialTick);
        }
        if (hasCombat) {
            fellesopt$combat.extract(this.particleTypeRenderState, fellesopt$lastLevel, frustum, camera, partialTick, true, true);
        }
    }
}
