package dev.felle.optimizations.render;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.lang.ref.WeakReference;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * {@code distant_animation_half_rate} (VISUAL): players and mobs further than {@code distant_detail_distance} blocks
 * reuse last frame's render state every other frame, with only its position moved to the current interpolated spot.
 * Their animation (limbs, head, armour, held items) updates at half the frame rate; movement stays smooth.
 * Render thread only.
 */
public final class DistantAnimation {
    private static final class Cached {
        final WeakReference<Entity> owner;
        EntityRenderState state;
        long frame;

        Cached(Entity entity) { owner = new WeakReference<>(entity); }
    }

    private static final int MAX_ENTRIES = 4096;
    private static final Int2ObjectOpenHashMap<Cached> CACHE = new Int2ObjectOpenHashMap<>();
    private static long frame;
    private static boolean inFrame;
    private static double camX, camY, camZ;
    private static Entity cameraRoot;
    private static EntityRenderDispatcher activeDispatcher;
    private static long evicted;
    public static long reused, extracted;

    private DistantAnimation() {}

    /** Owner thread only. Invalidate even during a delegate call so it cannot republish old state. */
    public static void invalidate() {
        frame++;
        inFrame = false;
        cameraRoot = null;
        activeDispatcher = null;
        evicted += CACHE.size();
        CACHE.clear();
    }

    static long generation() { return frame; }
    public static int entries() { return CACHE.size(); }
    public static long evictions() { return evicted; }

    public static void beginFrame(Camera camera) {
        frame++;
        inFrame = false;
        cameraRoot = null;
        if (!Features.DISTANT_ANIMATION.active() || camera == null) {
            if (!CACHE.isEmpty() || activeDispatcher != null) invalidate();
            return;
        }
        Vec3 p = camera.position();
        camX = p.x; camY = p.y; camZ = p.z;
        Entity cameraEntity = camera.entity();
        cameraRoot = cameraEntity == null ? null : cameraEntity.getRootVehicle();
        if ((frame & 63) == 0) {
            ObjectIterator<Int2ObjectMap.Entry<Cached>> it = CACHE.int2ObjectEntrySet().iterator();
            while (it.hasNext()) if (frame - it.next().getValue().frame > 2) {
                it.remove();
                evicted++;
            }
        }
        inFrame = true;
    }

    public static EntityRenderState extract(EntityRenderDispatcher dispatcher, Entity entity, float partialTicks,
                                            Operation<EntityRenderState> original) {
        if (inFrame && activeDispatcher != dispatcher) {
            if (activeDispatcher != null) invalidate();
            else activeDispatcher = dispatcher;
        }
        boolean remember = false;
        if (inFrame && entity instanceof LivingEntity) {
            try {
                double limit = Setting.DISTANT_DETAIL_DISTANCE.get();
                if ((cameraRoot == null || entity.getRootVehicle() != cameraRoot)
                        && entity.distanceToSqr(camX, camY, camZ) > limit * limit) {
                    int id = entity.getId();
                    Cached cached = CACHE.get(id);
                    if (cached != null && cached.frame == frame - 1 && ((frame + id) & 1) == 1
                            && cached.owner.refersTo(entity) && cached.state.entityType == entity.getType()) {
                        EntityRenderState state = cached.state;
                        state.x = Mth.lerp(partialTicks, entity.xOld, entity.getX());
                        state.y = Mth.lerp(partialTicks, entity.yOld, entity.getY());
                        state.z = Mth.lerp(partialTicks, entity.zOld, entity.getZ());
                        cached.frame = frame;
                        reused++;
                        return state;
                    }
                    remember = true;
                }
            } catch (Throwable t) {
                disable(t);
            }
        }
        return extractFresh(dispatcher, entity, partialTicks, original, remember);
    }

    static EntityRenderState extractFresh(EntityRenderDispatcher dispatcher, Entity entity, float partialTicks,
                                          Operation<EntityRenderState> original, boolean remember) {
        long extractionFrame = frame;
        // The delegate may mutate state before throwing. Its exception must propagate without a retry.
        EntityRenderState state = original.call(dispatcher, entity, partialTicks);
        if (!remember || !inFrame || extractionFrame != frame || state == null) return state;
        try {
            int id = entity.getId();
            Cached cached = CACHE.get(id);
            if (cached == null || !cached.owner.refersTo(entity)) {
                if (cached == null && CACHE.size() >= MAX_ENTRIES) return state;
                if (cached != null) evicted++;
                cached = new Cached(entity);
                CACHE.put(id, cached);
            }
            cached.state = state;
            cached.frame = frame;
            extracted++;
        } catch (Throwable t) {
            disable(t);
        }
        return state;
    }

    private static void disable(Throwable failure) {
        invalidate();
        Features.DISTANT_ANIMATION.fail("distant animation", failure);
    }
}
