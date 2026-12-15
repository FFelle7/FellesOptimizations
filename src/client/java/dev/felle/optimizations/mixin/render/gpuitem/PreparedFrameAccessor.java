package dev.felle.optimizations.mixin.render.gpuitem;

import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
public interface PreparedFrameAccessor {
    @Accessor("groupsByPhase")
    Map<FeatureRenderPhase<?>, List<?>> fellesopt$groupsByPhase();
}
