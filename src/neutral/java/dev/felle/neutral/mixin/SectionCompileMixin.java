package dev.felle.neutral.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.felle.neutral.TerrainSubmission;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(SectionCompiler.class)
abstract class SectionCompileMixin {
    @WrapMethod(method="compile")
    private SectionCompiler.Results neutral$time(SectionPos pos, RenderSectionRegion region, VertexSorting sorting,
            SectionBufferBuilderPack buffers, Operation<SectionCompiler.Results> original) {
        int trip=TerrainSubmission.target(pos);
        long start=trip==0 ? 0 : System.nanoTime();
        var result=original.call(pos,region,sorting,buffers);
        if (trip!=0 && result!=null)
            TerrainSubmission.completed((TerrainSubmission.Carrier)(Object)result,trip,pos.x(),start,System.nanoTime());
        return result;
    }
}
