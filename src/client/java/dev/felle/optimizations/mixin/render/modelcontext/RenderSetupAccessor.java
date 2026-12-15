package dev.felle.optimizations.mixin.render.modelcontext;

import java.util.Map;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    /** Values are the package-private {@code RenderSetup.TextureBinding}; read them through {@link TextureBindingAccessor}. */
    @Accessor("textures")
    Map<String, ?> fellesopt$textures();
}
