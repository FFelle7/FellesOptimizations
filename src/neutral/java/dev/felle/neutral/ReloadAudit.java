package dev.felle.neutral;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Development observer of public model-renderer counters on the packaged mod. No resource handles escape. */
final class ReloadAudit {
    static final int CYCLES = Integer.getInteger("fellesopt.neutralReloads", 0);
    static final boolean LAYERED = Boolean.getBoolean("fellesopt.neutralLayered");
    private static final Logger LOG = LoggerFactory.getLogger("FellesReloadProbe");
    private CompletableFuture<Void> reload;
    private int settled, completed;
    private long previousUploads, previousDraws;

    ReloadAudit() {
        if (CYCLES < 1 || CYCLES > 30 || !Boolean.getBoolean("fellesopt.neutralBackground")
                || !Boolean.getBoolean("fellesopt.gpuInstancedModels"))
            throw new IllegalStateException("Select the isolated model reload test");
        ClientLifecycleEvents.CLIENT_STARTED.register(started ->
            ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
                try { snapshot(true); }
                catch (Exception failure) { throw new IllegalStateException("Missing shutdown evidence", failure); }
            }));
    }

    boolean tick(Minecraft client) throws Exception {
        if (reload != null) {
            if (!reload.isDone()) return false;
            reload.join();
            reload = null;
            completed++;
        }
        if (client.gui.overlay() != null || client.gui.screen() != null || client.isPaused()) {
            settled = 0;
            return false;
        }
        if (++settled < 60) return false;
        if (LAYERED) {
            int verified = 0;
            for (var entity : client.level.entitiesForRendering()) {
                if (entity.getType() != EntityTypes.MANNEQUIN || !(entity instanceof LivingEntity living)) continue;
                var chest = living.getItemBySlot(EquipmentSlot.CHEST);
                var shield = living.getItemBySlot(EquipmentSlot.OFFHAND);
                var layers = shield.get(DataComponents.BANNER_PATTERNS);
                if (!chest.hasFoil() || chest.get(DataComponents.TRIM) == null || !shield.is(Items.SHIELD)
                        || !shield.hasFoil() || layers == null || layers.layers().size() != 3)
                    throw new IllegalStateException("Missing layered equipment");
                verified++;
            }
            if (verified != 64) throw new IllegalStateException("Wrong mannequin count " + verified);
            LOG.info("RELOAD_KIT cycle={} verified={} layers=3", completed, verified);
        }
        snapshot(false);
        if (completed == CYCLES) return true;
        settled = 0;
        reload = client.reloadResourcePacks();
        return false;
    }

    private static long count(Object object, String name) throws ReflectiveOperationException {
        return ((Number) object.getClass().getMethod(name).invoke(object)).longValue();
    }

    private void snapshot(boolean stopping) throws Exception {
        RenderSystem.assertOnRenderThread();
        var type = Class.forName("dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer");
        Object owner = type.getMethod("instance").invoke(null);
        Object cache = type.getMethod("meshCache").invoke(owner);
        Object ring = type.getMethod("ring").invoke(owner);
        if (LAYERED) {
            var itemType = Class.forName("dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer");
            Object item = itemType.getMethod("instance").invoke(null);
            Object itemCache = itemType.getMethod("meshCache").invoke(item);
            Object itemRing = itemType.getMethod("ring").invoke(item);
            long staticBytes = count(itemCache,"staticGpuBytes"), reserved = count(itemRing,"totalReservedBytes");
            long generation = count(itemCache,"generation"), count = count(itemCache,"entryCount");
            LOG.info("RELOAD_ITEM cycle={} closing={} generation={} entries={} static={} reserved={} retired={} draws={}",
                completed, stopping, generation, count, staticBytes, reserved, count(itemRing,"retiredBytes"),
                count(item, "instancedDrawCalls"));
            LOG.info("RELOAD_FALLBACK cycle={} model={} item={}", completed,
                type.getMethod("fallbackSummary").invoke(owner), itemType.getMethod("fallbackSummary").invoke(item));
            if (stopping && (staticBytes != 0 || count != 0 || reserved != 0 || count(itemRing,"busySlotCount") != 0))
                throw new IllegalStateException("Unreleased item resources");
        }
        long entries = count(cache, "entries"), uploads = count(cache, "uploads"), draws = count(owner, "drawCalls");
        long slab = count(cache, "staticGpuBytes"), active = count(ring, "activeBufferBytes");
        long retired = count(ring, "retiredBytes"), pending = count(ring, "retiredCount"), busy = count(ring, "busySlotCount");
        if (!stopping) System.gc();
        long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        LOG.info("RELOAD_AUDIT cycle={} closing={} entries={} uploads={} draws={} static={} active={} retired={} pending={} busy={} heap={}",
            completed, stopping, entries, uploads, draws, slab, active, retired, pending, busy, used);
        if (stopping) {
            if (entries != 0 || slab != 0 || active != 0 || retired != 0 || pending != 0 || busy != 0)
                throw new IllegalStateException("Unreleased GPU accounting at shutdown");
        } else {
            if (entries <= 0 || slab <= 0 || active <= 0 || draws <= previousDraws || uploads <= previousUploads)
                throw new IllegalStateException("Expected fresh model uploads and draws");
            previousUploads = uploads;
            previousDraws = draws;
        }
    }
}
