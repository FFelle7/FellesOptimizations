package dev.felle.optimizations.mixin.hud.locator;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.hud.LocatorBarOptimizer;
import java.util.function.Consumer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.contextualbar.LocatorBar;
import net.minecraft.client.waypoints.ClientWaypointManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.waypoints.TrackedWaypoint;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Routes the locator bar's waypoint walk through {@link LocatorBarOptimizer} while one of its features is on. */
@Mixin(LocatorBar.class)
public abstract class LocatorBarMixin {
    @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/waypoints/ClientWaypointManager;forEachWaypoint(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Consumer;)V"))
    private void fellesopt$walkWaypoints(ClientWaypointManager manager, Entity fromEntity, Consumer<TrackedWaypoint> consumer,
                                         Operation<Void> original, @Local(argsOnly = true) GuiGraphicsExtractor graphics,
                                         @Local(argsOnly = true) DeltaTracker deltaTracker) {
        if (!LocatorBarOptimizer.handles()) {
            original.call(manager, fromEntity, consumer);
            return;
        }
        try {
            LocatorBarOptimizer.forEach(manager, fromEntity, consumer, graphics, deltaTracker);
        } catch (Throwable t) {
            Features.LOCATOR_BAR.fail("locator bar", t);
            original.call(manager, fromEntity, consumer);
        }
    }
}
