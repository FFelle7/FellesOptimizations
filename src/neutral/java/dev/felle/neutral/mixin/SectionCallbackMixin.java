package dev.felle.neutral.mixin;

import dev.felle.neutral.TerrainSubmission;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class SectionCallbackMixin {
    @Inject(method="vertexBufferUploadCallback",at=@At("RETURN"))
    private void neutral$vertices(CompiledSectionMesh mesh, ChunkSectionLayer layer, CallbackInfo ci) {
        TerrainSubmission.upload((TerrainSubmission.Carrier)(Object)mesh,layer,false);
    }

    @Inject(method="indexBufferUploadCallback",at=@At("RETURN"))
    private void neutral$indices(CompiledSectionMesh mesh, ChunkSectionLayer layer, boolean resort, CallbackInfo ci) {
        if (!resort) TerrainSubmission.upload((TerrainSubmission.Carrier)(Object)mesh,layer,true);
    }
}
