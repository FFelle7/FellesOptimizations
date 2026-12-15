package dev.felle.optimizations.mixin.render.gpuparticle;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuLane;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Opt-in GPU billboard particle expansion at the exact original {@link QuadParticleFeatureRenderer} group slot.
 *
 * <p>Gated by {@code -Dfellesopt.gpuInstancedParticles=true} in {@code MixinGate}. Keeps original group indices,
 * bindings, dynamic transforms, Sodium/Iris phase order and fail-closed fallback.
 */
@Mixin(QuadParticleFeatureRenderer.class)
public abstract class QuadParticleFeatureRendererGpuMixin
    implements FeatureRenderer<QuadParticleFeatureRenderer.Submit> {

    @Shadow @Final private List<Object> groups;
    @Shadow private GpuBufferSlice dynamicTransforms;

    @Unique
    private final List<GpuInstancedParticleRenderer.PreparedParticleBatch> fellesopt$gpuBatches = new ArrayList<>();

    @Unique
    private boolean fellesopt$ownedFrame;

    @Override
    public void beginPrepare(FeatureFrameContext ctx) {
        fellesopt$gpuBatches.clear();
        fellesopt$ownedFrame = GpuDispatcherScope.activeLane() == GpuLane.MAIN && !IrisCompat.alternateEntityPass();
        if (fellesopt$ownedFrame) {
            GpuInstancedParticleRenderer.instance().beginFrame();
        }
    }

    @WrapMethod(method = "prepareGroup")
    private void fellesopt$prepareGroupGpu(FeatureFrameContext ctx, List<QuadParticleFeatureRenderer.Submit> submits,
                                           boolean strictlyOrdered, Operation<Void> original) {
        if (submits.isEmpty()) {
            original.call(ctx, submits, strictlyOrdered);
            return;
        }
        if (!fellesopt$ownedFrame) {
            // Vanilla checks isEmpty() before calling layers(), which otherwise drains the bridge.
            GpuInstancedParticleRenderer.drainDirectPending(submits);
            fellesopt$gpuBatches.add(null);
            original.call(ctx, submits, strictlyOrdered);
            return;
        }
        GpuInstancedParticleRenderer.PreparedParticleBatch batch =
            GpuInstancedParticleRenderer.instance().prepareGroup(ctx, submits, strictlyOrdered);
        if (batch == null) {
            fellesopt$gpuBatches.add(null);
            original.call(ctx, submits, strictlyOrdered);
            return;
        }
        fellesopt$gpuBatches.add(batch);
        // Keep this.groups index aligned with groupIndex without allocating or staging any CPU vertices!
        this.groups.add(null);
    }

    @Inject(method = "finishPrepare", at = @At("TAIL"))
    private void fellesopt$uploadParticles(FeatureFrameContext ctx, CallbackInfo ci) {
        if (fellesopt$ownedFrame) {
            GpuInstancedParticleRenderer.instance().uploadFrame();
        }
    }

    @WrapMethod(method = "executeGroup")
    private void fellesopt$executeGroupGpu(FeatureFrameContext ctx, OitStage oitStage, RenderPass pass,
                                           int groupIndex, List<QuadParticleFeatureRenderer.Submit> submits,
                                           boolean strictlyOrdered, Operation<Void> original) {
        GpuInstancedParticleRenderer.PreparedParticleBatch batch =
            fellesopt$ownedFrame && groupIndex < fellesopt$gpuBatches.size() ? fellesopt$gpuBatches.get(groupIndex) : null;
        if (batch != null) {
            GpuInstancedParticleRenderer.instance().executeBatch(ctx, batch, this.dynamicTransforms, oitStage, pass);
            return;
        }
        original.call(ctx, oitStage, pass, groupIndex, submits, strictlyOrdered);
    }

    @Inject(method = "finishExecute", at = @At("TAIL"))
    private void fellesopt$finishParticles(FeatureFrameContext ctx, CallbackInfo ci) {
        fellesopt$gpuBatches.clear();
        if (fellesopt$ownedFrame) {
            fellesopt$ownedFrame = false;
            GpuInstancedParticleRenderer.instance().finishFrame();
        }
    }
}
