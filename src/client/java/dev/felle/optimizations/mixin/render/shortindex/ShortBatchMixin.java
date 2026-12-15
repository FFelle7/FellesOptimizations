package dev.felle.optimizations.mixin.render.shortindex;

import dev.felle.optimizations.core.ShortIndexLayout;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.gpu.device.batch.GLDrawBatch",remap=false)
public abstract class ShortBatchMixin implements ShortIndexLayout.Source {
    @Unique private ShortIndexLayout fellesopt$shape;
    @Inject(method="put(IIIJ)V",at=@At("HEAD"),require=1)
    private void fellesopt$record(int slot,int count,int base,long first,CallbackInfo ci) {
        if (fellesopt$shape==null) fellesopt$shape=new ShortIndexLayout();
        fellesopt$shape.put(slot,count,base,first);
    }
    @Override public ShortIndexLayout fellesopt$indexLayout() { return fellesopt$shape; }
}
