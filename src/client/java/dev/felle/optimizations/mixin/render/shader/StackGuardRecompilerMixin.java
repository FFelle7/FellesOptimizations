package dev.felle.optimizations.mixin.render.shader;

import com.mojang.renderpearl.backend.opengl.GlPipelineRecompiler;
import dev.felle.optimizations.render.shader.StackGuard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Checks the worker's stack guard page around SPIRV-Cross translation. */
@Mixin(value = GlPipelineRecompiler.class, remap = false)
public abstract class StackGuardRecompilerMixin {
    @Inject(method = "decompileShader", at = @At("HEAD"), require = 1, allow = 1)
    private void fellesopt$guardBeforeSpvc(CallbackInfoReturnable<String> cir) {
        StackGuard.prepare("before SPIRV-Cross");
    }

    @Inject(method = "decompileShader", at = @At("RETURN"), require = 1)
    private void fellesopt$guardAfterSpvc(CallbackInfoReturnable<String> cir) {
        StackGuard.check("after SPIRV-Cross");
    }
}
