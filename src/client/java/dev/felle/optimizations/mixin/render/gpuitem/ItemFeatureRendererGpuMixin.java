package dev.felle.optimizations.mixin.render.gpuitem;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuItemPhaseContext;
import dev.felle.optimizations.render.gpu.GpuLane;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Opt-in GPU-resident instanced item handoff at the exact original {@link ItemFeatureRenderer} group slot.
 *
 * <p>Gated by {@code -Dfellesopt.gpuInstancedItems=true} in {@code MixinGate}. Preserves group indices, phase
 * ordering, mixed-group vanilla remainders, Sodium sprite activity and fail-closed original-once fallback.
 */
@Mixin(ItemFeatureRenderer.class)
public abstract class ItemFeatureRendererGpuMixin extends RenderTypeFeatureRenderer<ItemFeatureRenderer.Submit> {
    @Unique
    private final List<GpuInstancedItemRenderer.PreparedBatch> fellesopt$gpuBatches = new ArrayList<>();

    /** The lane renderer that owns this dispatcher's current frame, or null when the frame takes the original path. */
    @Unique
    private GpuInstancedItemRenderer fellesopt$renderer;

    @Override
    public void beginPrepare(FeatureFrameContext ctx) {
        fellesopt$gpuBatches.clear();
        GpuLane lane = GpuDispatcherScope.activeLane();
        fellesopt$renderer = lane != null && !IrisCompat.instancingBlocked(lane)
            ? GpuInstancedItemRenderer.forLane(lane) : null;
        if (fellesopt$renderer != null) {
            fellesopt$renderer.beginFrame();
        }
    }

    @WrapMethod(method = "buildGroup")
    private void fellesopt$buildGroupGpu(FeatureFrameContext ctx, List<ItemFeatureRenderer.Submit> submits,
                                         Operation<Void> original) {
        if (fellesopt$renderer == null) {
            fellesopt$gpuBatches.add(null);
            original.call(ctx, submits);
            return;
        }
        int groupIndex = fellesopt$gpuBatches.size();
        boolean isSolid = GpuItemPhaseContext.isSolidItemGroup(groupIndex);
        boolean strictlyOrdered = GpuItemPhaseContext.strictlyOrdered();

        GpuInstancedItemRenderer.GroupPlan plan =
            fellesopt$renderer.prepareItemGroup(submits, isSolid, strictlyOrdered);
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
                             int groupIndex, List<ItemFeatureRenderer.Submit> submits, boolean strictlyOrdered) {
        GpuInstancedItemRenderer.PreparedBatch batch =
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
            GpuItemPhaseContext.endFrame();
        }
    }
}
