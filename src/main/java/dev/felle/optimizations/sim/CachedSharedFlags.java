package dev.felle.optimizations.sim;

import net.minecraft.network.syncher.EntityDataAccessor;

/**
 * Internal bridge caching {@code Entity.DATA_SHARED_FLAGS_ID} as a raw {@code byte} field on
 * {@code Entity} to eliminate per-frame {@code SynchedEntityData.get -> getItem -> Byte.byteValue}
 * lookups inside {@code isCurrentlyGlowing}, {@code isInvisible}, and movement state queries.
 */
public interface CachedSharedFlags {
    void fellesopt$setSharedFlags(byte flags);

    final class Holder {
        private static volatile EntityDataAccessor<Byte> sharedFlagsAccessor;

        private Holder() {}

        public static void register(EntityDataAccessor<Byte> accessor) {
            if (sharedFlagsAccessor == null && accessor != null) {
                sharedFlagsAccessor = accessor;
            }
        }

        public static boolean isSharedFlags(EntityDataAccessor<?> accessor) {
            return accessor != null && accessor == sharedFlagsAccessor;
        }
    }
}
