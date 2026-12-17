package dev.felle.optimizations.mixin.server.combat;

import dev.felle.optimizations.sim.CachedSharedFlags;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Caches {@link Entity#DATA_SHARED_FLAGS_ID} in a primitive {@code byte} field synchronized on
 * every {@link SynchedEntityData} write and network packet update, turning {@code getSharedFlag}
 * (called by {@code isCurrentlyGlowing}, {@code isInvisible}, etc.) into a single field load.
 */
@Mixin(Entity.class)
public abstract class EntitySharedFlagMixin implements CachedSharedFlags {
    @Shadow @Final protected static EntityDataAccessor<Byte> DATA_SHARED_FLAGS_ID;
    @Shadow @Final protected SynchedEntityData entityData;

    @Unique private byte fellesopt$sharedFlags;
    @Unique private boolean fellesopt$sharedFlagsReady;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$initSharedFlags(CallbackInfo ci) {
        CachedSharedFlags.Holder.register(DATA_SHARED_FLAGS_ID);
        this.fellesopt$sharedFlags = this.entityData.get(DATA_SHARED_FLAGS_ID);
        this.fellesopt$sharedFlagsReady = true;
    }

    @Override
    public void fellesopt$setSharedFlags(byte flags) {
        this.fellesopt$sharedFlags = flags;
    }

    @Inject(method = "getSharedFlag(I)Z", at = @At("HEAD"), cancellable = true)
    private void fellesopt$fastGetSharedFlag(int flag, CallbackInfoReturnable<Boolean> cir) {
        if (this.fellesopt$sharedFlagsReady) {
            cir.setReturnValue((this.fellesopt$sharedFlags & (1 << flag)) != 0);
        }
    }
}
