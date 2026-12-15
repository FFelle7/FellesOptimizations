package dev.felle.optimizations.mixin.render.indirect;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.felle.optimizations.render.gpu.TerrainCommandBatch;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.gpu.device.batch.GLDrawBatch",remap=false)
public abstract class TerrainCommandMixin {
    @Unique private TerrainCommandBatch fellesopt$commands;

    @Inject(method="put(IIIJ)V",at=@At("HEAD"),require=1)
    private void fellesopt$changed(CallbackInfo ci) {
        if (fellesopt$commands!=null) fellesopt$commands.invalidate();
    }

    @WrapWithCondition(method="draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V",
        at=@At(value="INVOKE",target="Lcom/mojang/renderpearl/api/commands/RenderPass;multiDrawIndexed(Lorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;Ljava/nio/IntBuffer;I)V"),require=1)
    private boolean fellesopt$submit(RenderPass pass,PointerBuffer pointers,IntBuffer counts,IntBuffer bases,int size) {
        if (fellesopt$commands==null) fellesopt$commands=new TerrainCommandBatch();
        return fellesopt$commands.direct(pass,pointers,counts,bases,size);
    }

    @Inject(method="delete()V",at=@At("HEAD"),require=1)
    private void fellesopt$destroy(CallbackInfo ci) {
        if (fellesopt$commands!=null) {
            fellesopt$commands.close();
            fellesopt$commands=null;
        }
    }
}
