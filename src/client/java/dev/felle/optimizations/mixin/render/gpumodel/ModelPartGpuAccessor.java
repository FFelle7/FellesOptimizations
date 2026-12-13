package dev.felle.optimizations.mixin.render.gpumodel;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ModelPart.class)
public interface ModelPartGpuAccessor {
    @Accessor("cubes")
    List<ModelPart.Cube> fellesopt$cubes();

    @Accessor("children")
    Map<String, ModelPart> fellesopt$children();
}
