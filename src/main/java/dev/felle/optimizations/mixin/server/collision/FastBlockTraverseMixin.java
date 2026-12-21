package dev.felle.optimizations.mixin.server.collision;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Exact same-cell fast path for {@link BlockGetter#forEachBlockIntersectedBetween}.
 *
 * <p>When an entity's movement keeps all 6 integer block bounds {@code [floor(minX)..floor(maxX)]} x
 * {@code [floor(minY)..floor(maxY)]} x {@code [floor(minZ)..floor(maxZ)]} identical between {@code startBox}
 * and {@code endBox}, the convex swept volume is strictly contained in that exact cell box. Every block visited by
 * {@code addCollisionsAlongTravel} and the trailing {@code endBox} loop is already in the {@code startBox} set,
 * so iterating {@link BlockPos#betweenCornersInDirection(int, int, int, int, int, int, Vec3)} directly produces
 * the exact same block visits, order, and step index (0) with zero {@code LongOpenHashSet} allocation and zero
 * 3D DDA raymarch.
 */
@Mixin(BlockGetter.class)
public interface FastBlockTraverseMixin {
    @Inject(
            method = "forEachBlockIntersectedBetween(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/BlockGetter$BlockStepVisitor;)Z",
            at = @At("HEAD"),
            cancellable = true)
    private static void fellesopt$sameBoundsFastPath(
            Vec3 from, Vec3 to, AABB endBox, BlockGetter.BlockStepVisitor visitor,
            CallbackInfoReturnable<Boolean> cir) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq < (double) (1.0E-5F * 1.0E-5F)) {
            return; // Vanilla already takes its fast betweenClosed path without LongOpenHashSet.
        }
        int eMinX = Mth.floor(endBox.minX);
        int eMinY = Mth.floor(endBox.minY);
        int eMinZ = Mth.floor(endBox.minZ);
        int eMaxX = Mth.floor(endBox.maxX);
        int eMaxY = Mth.floor(endBox.maxY);
        int eMaxZ = Mth.floor(endBox.maxZ);

        // Compute startBox = endBox.move(delta.scale(-1.0)) with exact IEEE-754 arithmetic matching vanilla.
        double negDx = dx * -1.0;
        double negDy = dy * -1.0;
        double negDz = dz * -1.0;
        if (Mth.floor(endBox.minX + negDx) == eMinX
                && Mth.floor(endBox.minY + negDy) == eMinY
                && Mth.floor(endBox.minZ + negDz) == eMinZ
                && Mth.floor(endBox.maxX + negDx) == eMaxX
                && Mth.floor(endBox.maxY + negDy) == eMaxY
                && Mth.floor(endBox.maxZ + negDz) == eMaxZ) {
            Vec3 delta = new Vec3(dx, dy, dz);
            for (BlockPos pos : BlockPos.betweenCornersInDirection(eMinX, eMinY, eMinZ, eMaxX, eMaxY, eMaxZ, delta)) {
                if (!visitor.visit(pos, 0)) {
                    cir.setReturnValue(false);
                    return;
                }
            }
            cir.setReturnValue(true);
        }
    }
}
