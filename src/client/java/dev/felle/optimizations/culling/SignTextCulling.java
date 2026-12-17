package dev.felle.optimizations.culling;

import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Sign text, decided when the sign's render state is extracted (vanilla and Sodium both go through the vanilla
 * renderer). {@code sign_text_culling} drops the side facing away from the camera; {@code sign_text_distance} drops
 * all text beyond {@code sign_text_distance} blocks.
 */
public final class SignTextCulling {
    public static final AtomicLong SIDES_SKIPPED = new AtomicLong();
    public static final AtomicLong DISTANT_SKIPPED = new AtomicLong();
    /** Debug only (smoke test): last decision per sign position, as a {@link SignSides} constant or 3 for "distance". */
    public static volatile boolean track;
    private static final Long2IntOpenHashMap LAST = new Long2IntOpenHashMap();

    private SignTextCulling() {}

    public static void hiddenSide(SignBlockEntity sign, SignRenderState state, Vec3 camera) {
        if (!Features.SIGN_TEXT_CULLING.active() || camera == null
                || dev.felle.optimizations.compat.IrisCompat.shadersMayBeActive()) return;
        try {
            var blockState = sign.getBlockState();
            if (!(blockState.getBlock() instanceof SignBlock block)) return;
            BlockPos pos = sign.getBlockPos();
            Vec3 centre = block.getSignHitboxCenterPosition(blockState);
            int side = SignSides.hiddenSide(camera.x - (pos.getX() + centre.x), camera.y - (pos.getY() + centre.y),
                camera.z - (pos.getZ() + centre.z), block.getYRotationDegrees(blockState));
            if (side == SignSides.BACK && state.backText != null) {
                state.backText = null;
                SIDES_SKIPPED.incrementAndGet();
            } else if (side == SignSides.FRONT && state.frontText != null) {
                state.frontText = null;
                SIDES_SKIPPED.incrementAndGet();
            }
            if (track) LAST.put(pos.asLong(), side);
        } catch (Throwable t) {
            Features.SIGN_TEXT_CULLING.fail("sign side", t);
        }
    }

    public static void distance(SignBlockEntity sign, SignRenderState state, Vec3 camera) {
        if (!Features.SIGN_TEXT_DISTANCE.active() || camera == null) return;
        try {
            if (state.frontText == null && state.backText == null) return;
            double limit = Setting.SIGN_TEXT_DISTANCE.get();
            BlockPos pos = sign.getBlockPos();
            if (camera.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= limit * limit) return;
            state.frontText = null;
            state.backText = null;
            DISTANT_SKIPPED.incrementAndGet();
            if (track) LAST.put(sign.getBlockPos().asLong(), 3);
        } catch (Throwable t) {
            Features.SIGN_TEXT_DISTANCE.fail("sign distance", t);
        }
    }

    /** With {@link #track} on: the last decision for the sign at {@code pos}, or -1 when it was never extracted. */
    public static int lastDecision(BlockPos pos) { return LAST.getOrDefault(pos.asLong(), -1); }

    public static void clearTracking() { LAST.clear(); }
}
