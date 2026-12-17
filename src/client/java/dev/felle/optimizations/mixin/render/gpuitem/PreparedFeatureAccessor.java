package dev.felle.optimizations.mixin.render.gpuitem;

import java.util.Map;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Optional lookup after the host has grouped every submit and before it visits feature groups. */
@Mixin(FeatureRenderDispatcher.PreparedFrame.class)
public interface PreparedFeatureAccessor {
    @Accessor("groupsByFeature")
    Map<?, ?> fellesopt$groupsByFeature();
}
