package dev.felle.optimizations.mixin.render.transientmem;

import dev.felle.optimizations.render.BoundedAreaList;
import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import java.util.List;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Eliminates iterator allocation and O(N^2) disjoint-list scans in {@link GuiRenderState#hasIntersection}
 * via per-list {@link BoundedAreaList} 4-int union bounding boxes and reverse indexed traversal.
 */
@Mixin(GuiRenderState.class)
public abstract class GuiRenderStateMixin {
    /**
     * @author FellesOptimizations
     * @reason O(1) union-box rejection and zero-allocation indexed scan for HUD overlap queries.
     */
    @Overwrite
    private boolean hasIntersection(ScreenRectangle bounds, List<? extends ScreenArea> areas) {
        if (areas == null || areas.isEmpty()) {
            return false;
        }
        int qL = bounds.left();
        int qT = bounds.top();
        int qR = bounds.right();
        int qB = bounds.bottom();
        if (areas instanceof BoundedAreaList<?> bounded) {
            if (!bounded.mightIntersect(qL, qT, qR, qB)) {
                TransientMemoryPool.recordGuiLayerPruned();
                return false;
            }
        }
        for (int i = areas.size() - 1; i >= 0; i--) {
            ScreenRectangle b = areas.get(i).bounds();
            if (b != null && b.left() < qR && b.right() > qL && b.top() < qB && b.bottom() > qT) {
                return true;
            }
        }
        return false;
    }
}
