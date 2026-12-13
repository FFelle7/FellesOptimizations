package dev.felle.neutral.mixin;

import dev.felle.neutral.TerrainSubmission.Carrier;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
abstract class SectionMeshMixin {
    @Inject(method="<init>",at=@At("RETURN"))
    private void neutral$copy(TranslucencyPointOfView pov, SectionCompiler.Results result, long start, CallbackInfo ci) {
        if (result!=null) ((Carrier)this).neutral$stamp(((Carrier)(Object)result).neutral$stamp());
    }
}
