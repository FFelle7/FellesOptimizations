package dev.felle.optimizations.render;

import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

/** Vanilla draws a dropped stack as up to five item models. Far away, one is enough (VISUAL tier). */
public final class DroppedItemLod {
    public static final AtomicLong REDUCED = new AtomicLong();
    /** Debug only (smoke test): models drawn for the last reduced stack. */
    public static volatile int lastReducedCount = -1;

    private DroppedItemLod() {}

    public static void apply(ItemEntity entity, ItemEntityRenderState state) {
        if (!Features.DROPPED_ITEM_LOD.active() || state.count <= 1) return;
        try {
            Vec3 camera = Minecraft.getInstance().gameRenderer.mainCamera().position();
            double limit = Setting.ITEM_LOD_DISTANCE.get();
            if (camera.distanceToSqr(entity.getX(), entity.getY(), entity.getZ()) <= limit * limit) return;
            state.count = 1;
            lastReducedCount = 1;
            REDUCED.incrementAndGet();
        } catch (Throwable t) {
            Features.DROPPED_ITEM_LOD.fail("item lod", t);
        }
    }
}
