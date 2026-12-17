package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import dev.felle.optimizations.render.gpu.GlStateCache;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates redundant RenderPearl OpenGL state transitions across all GPU vendors:
 *
 * <ol>
 *   <li>Coalesces {@code _glBindFramebuffer(GL_FRAMEBUFFER, fbo)} into one
 *       {@code GL33C.glBindFramebuffer(GL_FRAMEBUFFER, fbo)} call when both read and draw FBOs
 *       differ from {@code fbo} instead of issuing separate {@code GL_READ_FRAMEBUFFER} and
 *       {@code GL_DRAW_FRAMEBUFFER} driver calls.</li>
 *   <li>Caches active program and VAO bindings in {@link GlStateCache} (disabled automatically if
 *       external shader backends such as Iris/Oculus/VulkanMod are loaded).</li>
 * </ol>
 */
@Mixin(value = GlStateManager.class, remap = false)
public abstract class GlStateCacheMixin {
    @Shadow private static int readFbo;
    @Shadow private static int writeFbo;

    @Inject(method = "_glBindFramebuffer(II)V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void fellesopt$coalesceBindFramebuffer(int target, int fbo, CallbackInfo ci) {
        if (target == 36160 && readFbo != fbo && writeFbo != fbo) {
            GL33C.glBindFramebuffer(36160, fbo);
            readFbo = fbo;
            writeFbo = fbo;
            GlStateCache.recordFboCoalesced();
            ci.cancel();
        }
    }

    @Inject(method = "_glUseProgram(I)V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void fellesopt$cacheUseProgram(int program, CallbackInfo ci) {
        if (GlStateCache.canCacheProgramAndVao()) {
            RenderSystem.assertOnRenderThread();
            if (GlStateCache.trySkipUseProgram(program)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "glDeleteProgram(I)V", at = @At("HEAD"), remap = false)
    private static void fellesopt$invalidateDeletedProgram(int program, CallbackInfo ci) {
        GlStateCache.onDeleteProgram(program);
    }

    @Inject(method = "_glBindVertexArray(I)V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void fellesopt$cacheBindVertexArray(int vao, CallbackInfo ci) {
        if (GlStateCache.canCacheProgramAndVao()) {
            RenderSystem.assertOnRenderThread();
            if (GlStateCache.trySkipBindVao(vao)) {
                ci.cancel();
            }
        }
    }
}
