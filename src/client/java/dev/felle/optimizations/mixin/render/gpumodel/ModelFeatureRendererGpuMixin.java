package dev.felle.optimizations.mixin.render.gpumodel;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import dev.felle.optimizations.render.gpu.GpuItemPhaseContext;
import dev.felle.optimizations.render.gpu.GpuLane;
import dev.felle.optimizations.render.gpu.GpuModelPhaseContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Opt-in GPU-resident instanced entity/armor model handoff at the exact original {@link ModelFeatureRenderer} group
 * slot (XG-5 / H1).
 *
 * <p>Gated by {@code -Dfellesopt.gpuInstancedModels=true} in {@code MixinGate}. Keeps exact group indices, mixed-group
 * vanilla remainders (armor trims, enchantment glints, decals, unsupported pipelines), and fail-closed fallback.
 */
@Mixin(ModelFeatureRenderer.class)
public abstract class ModelFeatureRendererGpuMixin extends RenderTypeFeatureRenderer<ModelFeatureRenderer.Submit<?>> {
    @Unique
    private final List<GpuInstancedModelRenderer.PreparedBatch> fellesopt$gpuBatches = new ArrayList<>();

    /** The lane renderer that owns this dispatcher's current frame, or null when the frame takes the original path. */
    @Unique
    private GpuInstancedModelRenderer fellesopt$renderer;

    @Override
    public void beginPrepare(FeatureFrameContext ctx) {
        fellesopt$gpuBatches.clear();
        GpuLane lane = GpuDispatcherScope.activeLane();
        fellesopt$renderer = lane != null && !IrisCompat.instancingBlocked(lane)
            ? GpuInstancedModelRenderer.forLane(lane) : null;
        if (fellesopt$renderer != null) {
            fellesopt$renderer.beginFrame();
        }
    }

    @WrapMethod(method = "buildGroup")
    private void fellesopt$buildGroupGpu(FeatureFrameContext ctx, List<ModelFeatureRenderer.Submit<?>> submits,
                                         Operation<Void> original) {
        if (fellesopt$renderer == null) {
            fellesopt$gpuBatches.add(null);
            original.call(ctx, submits);
            return;
        }
        int groupIndex = fellesopt$gpuBatches.size();
        boolean isSolid = GpuModelPhaseContext.isSolidModelGroup(groupIndex);
        boolean isTranslucent = GpuModelPhaseContext.isTranslucentModelGroup(groupIndex);
        boolean strictlyOrdered = GpuItemPhaseContext.strictlyOrdered();

        GpuInstancedModelRenderer.GroupPlan plan =
            fellesopt$renderer.prepareModelGroup(submits, isSolid, isTranslucent, strictlyOrdered);
        if (plan == null) {
            fellesopt$gpuBatches.add(null);
            original.call(ctx, submits);
            return;
        }
        fellesopt$gpuBatches.add(plan.gpuBatch());
        if (plan.vanillaRemainder() != null && !plan.vanillaRemainder().isEmpty()) {
            original.call(ctx, plan.vanillaRemainder());
        }
    }

    @Override
    public void finishPrepare(FeatureFrameContext ctx) {
        if (fellesopt$renderer != null) {
            fellesopt$renderer.uploadFrame();
        }
    }

    @Override
    public void executeGroup(FeatureFrameContext ctx, OitStage oitStage, RenderPass pass,
                             int groupIndex, List<ModelFeatureRenderer.Submit<?>> submits, boolean strictlyOrdered) {
        GpuInstancedModelRenderer.PreparedBatch batch =
            fellesopt$renderer != null && groupIndex < fellesopt$gpuBatches.size()
                ? fellesopt$gpuBatches.get(groupIndex) : null;
        if (batch != null) {
            fellesopt$renderer.executeBatch(batch, oitStage, pass);
        }
        super.executeGroup(ctx, oitStage, pass, groupIndex, submits, strictlyOrdered);
    }

    @Override
    public void finishExecute(FeatureFrameContext ctx) {
        super.finishExecute(ctx);
        fellesopt$gpuBatches.clear();
        if (fellesopt$renderer != null) {
            fellesopt$renderer.finishFrame();
            fellesopt$renderer = null;
        }
    }
}
