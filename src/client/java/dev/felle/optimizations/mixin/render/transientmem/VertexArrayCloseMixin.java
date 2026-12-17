package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.backend.opengl.VertexArray;
import dev.felle.optimizations.render.gpu.GlStateCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidates the cached active VAO ID in {@link GlStateCache} whenever a {@link VertexArray} is deleted. */
@Mixin(value = VertexArray.class, remap = false)
public abstract class VertexArrayCloseMixin {
    @Shadow protected int vertexArrayId;

    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void fellesopt$onCloseVertexArray(CallbackInfo ci) {
        GlStateCache.onDeleteVao(this.vertexArrayId);
    }
}
