package dev.felle.neutral.mixin;

import dev.felle.neutral.TerrainSubmission;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
abstract class TerrainBatchMixin {
    @Inject(method="uploadTerrainBuffersToGpu",at=@At("HEAD"))
    private void neutral$begin(CallbackInfo ci) { TerrainSubmission.beginBatch(); }
    @Inject(method="uploadTerrainBuffersToGpu",at=@At("RETURN"))
    private void neutral$end(CallbackInfo ci) { TerrainSubmission.endBatch(); }
}
