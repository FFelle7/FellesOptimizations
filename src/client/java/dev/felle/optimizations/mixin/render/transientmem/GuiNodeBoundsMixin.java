package dev.felle.optimizations.mixin.render.transientmem;

import dev.felle.optimizations.render.BoundedAreaList;
import java.util.ArrayList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Replaces {@code GuiRenderState$Node}'s lazy {@link ArrayList} allocations for the four
 * overlap-tested categories with {@link BoundedAreaList} so {@link GuiRenderStateMixin} can
 * fast-reject disjoint lists in 4 integer comparisons.
 */
@Mixin(targets = "net.minecraft.client.renderer.state.gui.GuiRenderState$Node")
public abstract class GuiNodeBoundsMixin {
    @Redirect(
            method = {"addGuiElement", "addItem", "addText", "addPicturesInPictureState"},
            at = @At(value = "NEW", target = "()Ljava/util/ArrayList;"))
    private ArrayList<?> fellesopt$newBoundedAreaList() {
        return new BoundedAreaList<>();
    }
}
