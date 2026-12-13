package dev.felle.optimizations.mixin.hud.locator;

import java.util.Map;
import net.minecraft.client.waypoints.ClientWaypointManager;
import net.minecraft.world.waypoints.TrackedWaypoint;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientWaypointManager.class)
public interface ClientWaypointManagerAccessor {
    @Accessor("waypoints")
    Map<?, TrackedWaypoint> fellesopt$waypoints();
}
