package dev.felle.optimizations.mixin.render.storage;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.felle.optimizations.render.gpu.DeviceStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder", remap = false)
abstract class StorageFenceMixin {
    @ModifyExpressionValue(method = "submit", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL33C;glFenceSync(II)J"))
    private long fellesopt$checkStorageFence(long fence) {
        if (fence == 0L) DeviceStorage.nullResult("Submission fence");
        return fence;
    }

    // Pinned 26.3 throws here on an invalid wait, GL_WAIT_FAILED, or a timed-out
    // submission. Keep ordinary polling (including nonblocking timeouts) untouched.
    // Keep distinct single-site injectors. Multi-site callbacks can hoist the
    // CallbackInfo allocation to the head of the hot polling method.
    @Inject(method = "awaitSubmit(JJ)Z", require = 1, allow = 1,
            at = @At(value = "NEW", ordinal = 0, target = "(Ljava/lang/String;)Ljava/lang/IllegalStateException;"))
    private void fellesopt$invalidWait(CallbackInfoReturnable<Boolean> ci) {
        DeviceStorage.submissionFailed("Invalid storage wait");
    }

    @Inject(method = "awaitSubmit(JJ)Z", require = 1, allow = 1,
            at = @At(value = "NEW", ordinal = 1, target = "(Ljava/lang/String;)Ljava/lang/IllegalStateException;"))
    private void fellesopt$waitFailure(CallbackInfoReturnable<Boolean> ci) {
        DeviceStorage.submissionFailed("Storage wait failed");
    }

    @Inject(method = "submit()V", require = 1, allow = 1,
            at = @At(value = "NEW", target = "(Ljava/lang/String;)Ljava/lang/IllegalStateException;"))
    private void fellesopt$submitFailure(CallbackInfo ci) {
        DeviceStorage.submissionFailed("Storage submission timed out");
    }
}
