package dev.felle.optimizations.core;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Mixin plugin shared by every FellesOptimizations mixin config.
 *
 * <p>Skips a feature's mixins when the feature is off (and cannot be switched on at runtime), stands down for a
 * conflicting mod, or is blocked by safe mode. Records which mixins were applied so that a half-applied feature
 * stays inert instead of crashing. Never loads game classes.
 */
public final class MixinGate implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        FabricLoader loader = FabricLoader.getInstance();
        Boot.init(loader.getConfigDir(), loader::isModLoaded);
    }

    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        Feature feature = Features.forMixin(mixinClassName);
        if (feature == null) return true;
        if (!feature.gateOpen()) return false;
        feature.expect(targetClassName, mixinClassName);
        return true;
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override public List<String> getMixins() { return null; }

    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        Feature feature = Features.forMixin(mixinClassName);
        if (feature != null) feature.markApplied(targetClassName, mixinClassName);
    }
}
