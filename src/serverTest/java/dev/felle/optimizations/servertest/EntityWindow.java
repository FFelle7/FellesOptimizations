package dev.felle.optimizations.servertest;

import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;

/**
 * E6 lab. Vanilla selects a sorted range of keys for each X, then filters by Y/Z.
 * If exactly one Y/Z key can survive for each X, look it up at the same time
 * vanilla would enter that X column. No snapshot survives a user callback.
 */
public final class EntityWindow {
    public static volatile Thread owner;
    public static long accepted, declined, visits, aborted;
    private EntityWindow() {}

    public static <T extends EntityAccess> boolean visit(EntitySectionStorage<T> storage, AABB b,
            AbortableIterationConsumer<EntitySection<T>> consumer) {
        if (Thread.currentThread()!=owner) return false;
        if (storage.getClass()!=EntitySectionStorage.class || b==null || b.getClass()!=AABB.class ||
                !(b.minX>=-30_000_000 && b.maxX<=30_000_000 && b.minY>=-2_000_000 && b.maxY<=2_000_000
                && b.minZ>=-30_000_000 && b.maxZ<=30_000_000
                && b.minX<=b.maxX && b.minY<=b.maxY && b.minZ<=b.maxZ)) {
            declined++;
            return false;
        }
        int z=SectionPos.posToSectionCoord(b.minZ-2.0);
        int y=SectionPos.posToSectionCoord(b.minY-4.0);
        int lo=SectionPos.posToSectionCoord(b.minX-2.0);
        int hi=SectionPos.posToSectionCoord(b.maxX+2.0);
        if (z!=SectionPos.posToSectionCoord(b.maxZ+2.0) ||
                y!=SectionPos.posToSectionCoord(b.maxY+0.0) || hi-lo>3) {
            declined++;
            return false;
        }
        accepted++;
        for (int x=lo;x<=hi;x++) {
            EntitySection<T> section=storage.getSection(SectionPos.asLong(x,y,z));
            if (section==null || section.isEmpty() || !section.getStatus().isAccessible()) continue;
            visits++;
            if (consumer.accept(section).shouldAbort()) {
                aborted++;
                break;
            }
        }
        return true;
    }
}
