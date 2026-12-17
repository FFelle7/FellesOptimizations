package dev.felle.optimizations.mixin.render.indirect;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.felle.optimizations.core.IndirectSupport;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A verified Sodium GLDrawBatch owns three native arrays until delete(). Reuse
 * their Java views only while the exact address and shape still agree. put()
 * updates those same arrays directly. No draw, index, visibility or GPU state
 * is cached here. Never free native arrays or pass a stale view to RenderPearl.
 */
@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.gpu.device.batch.GLDrawBatch",remap=false)
public abstract class TerrainViewMixin {
    @Shadow @Final private long pElementCount;
    @Shadow @Final private long pBaseVertex;
    @Shadow @Final private long pElementPointer;
    @Unique private PointerBuffer fellesopt$offsets;
    @Unique private IntBuffer fellesopt$counts;
    @Unique private IntBuffer fellesopt$bases;

    @WrapOperation(method="draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V",
            at=@At(value="INVOKE",target="Lorg/lwjgl/system/MemoryUtil;memPointerBuffer(JI)Lorg/lwjgl/PointerBuffer;"),
            require=1)
    private PointerBuffer fellesopt$offsetView(long address,int n,Operation<PointerBuffer> original) {
        if (n<=0 || address==0L || address!=pElementPointer || !RenderSystem.isOnRenderThread())
            return original.call(address,n);
        PointerBuffer view=fellesopt$offsets;
        if (view!=null && view.position()==0 && view.limit()==n && view.capacity()==n
                && MemoryUtil.memAddress(view)==address) {
            IndirectSupport.viewHits++;
            return view;
        }
        IndirectSupport.viewMisses++;
        return fellesopt$offsets=original.call(address,n);
    }

    @WrapOperation(method="draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V",
            at=@At(value="INVOKE",target="Lorg/lwjgl/system/MemoryUtil;memIntBuffer(JI)Ljava/nio/IntBuffer;"),
            require=2)
    private IntBuffer fellesopt$intView(long address,int n,Operation<IntBuffer> original) {
        if (n<=0 || address==0L || (address!=pElementCount && address!=pBaseVertex)
                || !RenderSystem.isOnRenderThread()) return original.call(address,n);
        boolean counts=address==pElementCount;
        IntBuffer view=counts ? fellesopt$counts : fellesopt$bases;
        if (view!=null && view.isDirect() && view.position()==0 && view.limit()==n && view.capacity()==n
                && MemoryUtil.memAddress(view)==address) {
            IndirectSupport.viewHits++;
            return view;
        }
        IndirectSupport.viewMisses++;
        view=original.call(address,n);
        if (counts) fellesopt$counts=view;
        else fellesopt$bases=view;
        return view;
    }

    @Inject(method="delete()V",at=@At("HEAD"),require=1)
    private void fellesopt$dropViews(CallbackInfo ci) {
        fellesopt$offsets=null;
        fellesopt$counts=null;
        fellesopt$bases=null;
    }
}
