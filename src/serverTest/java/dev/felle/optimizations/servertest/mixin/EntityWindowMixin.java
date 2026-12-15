package dev.felle.optimizations.servertest.mixin;

import dev.felle.optimizations.servertest.EntityWindow;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntitySectionStorage.class)
abstract class EntityWindowMixin<T extends EntityAccess> {
    @SuppressWarnings("unchecked")
    @Inject(method="forEachAccessibleNonEmptySection",at=@At("HEAD"),cancellable=true)
    private void lab$window(AABB box, AbortableIterationConsumer<EntitySection<T>> consumer, CallbackInfo ci) {
        if (EntityWindow.visit((EntitySectionStorage<T>)(Object)this,box,consumer)) ci.cancel();
    }
}
