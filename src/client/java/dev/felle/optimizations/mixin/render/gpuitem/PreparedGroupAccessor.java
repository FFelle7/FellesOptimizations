package dev.felle.optimizations.mixin.render.gpuitem;

import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedGroup")
public interface PreparedGroupAccessor {
    @Accessor("featureGroupIndex")
    int fellesopt$featureGroupIndex();

    @Accessor("featureType")
    FeatureRendererType<?> fellesopt$featureType();
}
