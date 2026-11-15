package dev.felle.optimizations.mixin.culling.entity;

import dev.felle.optimizations.culling.NameTagOnly;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityRenderState.class)
public abstract class EntityRenderStateMixin implements NameTagOnly {
    @Unique
    private boolean fellesopt$nameTagOnly;

    @Override
    public boolean fellesopt$nameTagOnly() { return fellesopt$nameTagOnly; }

    @Override
    public void fellesopt$setNameTagOnly(boolean value) { fellesopt$nameTagOnly = value; }
}
