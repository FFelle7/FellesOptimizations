package dev.felle.neutral.mixin;

import dev.felle.neutral.TerrainSubmission;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin({SectionCompiler.Results.class, CompiledSectionMesh.class})
abstract class SectionStampMixin implements TerrainSubmission.Carrier {
    @Unique private volatile TerrainSubmission.Stamp neutral$stamp;
    @Override public TerrainSubmission.Stamp neutral$stamp() { return neutral$stamp; }
    @Override public void neutral$stamp(TerrainSubmission.Stamp stamp) { neutral$stamp=stamp; }
}
