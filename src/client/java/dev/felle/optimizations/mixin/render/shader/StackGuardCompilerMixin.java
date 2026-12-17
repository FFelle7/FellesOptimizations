package dev.felle.optimizations.mixin.render.shader;

import com.mojang.renderpearl.frontend.shaders.GlslCompiler;
import dev.felle.optimizations.render.shader.StackGuard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Checks the worker's stack guard page around shaderc, including inside its include upcalls. */
@Mixin(value = GlslCompiler.class, remap = false)
public abstract class StackGuardCompilerMixin {
    @Inject(method = "compileToSpv", at = @At("HEAD"), require = 1, allow = 1)
    private void fellesopt$guardBeforeShaderc(CallbackInfoReturnable<?> cir) {
        StackGuard.prepare("before shaderc");
    }

    @Inject(method = "compileToSpv", at = @At("RETURN"), require = 1)
    private void fellesopt$guardAfterShaderc(CallbackInfoReturnable<?> cir) {
        StackGuard.check("after shaderc");
    }

    @Inject(method = "lambda$createIncludeResolver$0", at = @At("HEAD"), require = 0, allow = 1)
    private void fellesopt$guardInInclude(CallbackInfoReturnable<Long> cir) {
        StackGuard.check("shaderc include upcall");
    }
}
