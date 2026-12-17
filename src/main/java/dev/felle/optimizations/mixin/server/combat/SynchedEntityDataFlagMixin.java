package dev.felle.optimizations.mixin.server.combat;

import dev.felle.optimizations.sim.CachedSharedFlags;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps {@link CachedSharedFlags} synchronized on every local {@code set} and remote {@code assignValue}. */
@Mixin(SynchedEntityData.class)
public abstract class SynchedEntityDataFlagMixin {
    @Shadow @Final private SyncedDataHolder entity;

    @Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", at = @At("TAIL"))
    private <T> void fellesopt$onSet(EntityDataAccessor<T> accessor, T value, boolean force, CallbackInfo ci) {
        if (CachedSharedFlags.Holder.isSharedFlags(accessor)
                && this.entity instanceof CachedSharedFlags holder
                && value instanceof Byte b) {
            holder.fellesopt$setSharedFlags(b.byteValue());
        }
    }

    @Inject(method = "assignValue", at = @At("TAIL"))
    private <T> void fellesopt$onAssignValue(
            SynchedEntityData.DataItem<T> item, SynchedEntityData.DataValue<?> value, CallbackInfo ci) {
        if (CachedSharedFlags.Holder.isSharedFlags(item.getAccessor())
                && this.entity instanceof CachedSharedFlags holder
                && item.getValue() instanceof Byte b) {
            holder.fellesopt$setSharedFlags(b.byteValue());
        }
    }
}
