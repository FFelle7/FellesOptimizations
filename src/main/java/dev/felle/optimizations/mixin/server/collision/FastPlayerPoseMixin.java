package dev.felle.optimizations.mixin.server.collision;

import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates the redundant {@code Pose.SWIMMING} {@code level.noCollision} scan in {@link Player#updatePlayerPose}
 * on the 99%+ common case where the player fits in their desired pose (e.g. {@code STANDING} or {@code CROUCHING}).
 *
 * <p>Mathematically exact: when {@code desiredDim.width() >= swimDim.width()} and
 * {@code desiredDim.height() >= swimDim.height()}, the {@code Pose.SWIMMING} AABB is a geometric subset of the
 * desired pose's AABB at the same position, so {@code noCollision(desired)} implies {@code noCollision(SWIMMING)}.
 * Whenever {@code desired} does not fit (or for spectators/passengers/custom smaller poses), vanilla logic runs unchanged.
 */
@Mixin(Player.class)
public abstract class FastPlayerPoseMixin {
    @Shadow
    protected abstract Pose getDesiredPose();

    @Shadow
    protected abstract boolean canPlayerFitWithinBlocksAndEntitiesWhen(Pose pose);

    @Inject(method = "updatePlayerPose", at = @At("HEAD"), cancellable = true)
    private void fellesopt$fastUpdatePlayerPose(CallbackInfo ci) {
        Player self = (Player) (Object) this;
        if (self.isSpectator() || self.isPassenger()) {
            return;
        }
        Pose desired = this.getDesiredPose();
        EntityDimensions desiredDim = self.getDimensions(desired);
        EntityDimensions swimDim = self.getDimensions(Pose.SWIMMING);
        if (desiredDim.width() >= swimDim.width() && desiredDim.height() >= swimDim.height()) {
            if (this.canPlayerFitWithinBlocksAndEntitiesWhen(desired)) {
                self.setPose(desired);
                ci.cancel();
            } else if (desired == Pose.SWIMMING) {
                // Desired IS SWIMMING and failed to fit: vanilla returns immediately without changing pose.
                ci.cancel();
            } else {
                // Desired did not fit; run the remaining vanilla checks without re-testing desired.
                if (this.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.SWIMMING)) {
                    Pose fallback = desired != Pose.CROUCHING && this.canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING)
                            ? Pose.CROUCHING
                            : Pose.SWIMMING;
                    self.setPose(fallback);
                }
                ci.cancel();
            }
        }
    }
}
