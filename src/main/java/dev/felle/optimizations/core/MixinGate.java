package dev.felle.optimizations.core;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.api.EnvType;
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
        Boot.init(loader.getConfigDir(), loader::isModLoaded, loader.getEnvironmentType() == EnvType.SERVER);
    }

    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(".server.chunkarray.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.bulkPaletteWrite()
                && !loader.isModLoaded("vmp") && !loader.isModLoaded("c2me");
        }
        if (mixinClassName.contains(".server.chunkread.")) {
            return ExperimentalFlags.bulkPaletteRead();
        }
        if (mixinClassName.contains(".server.sharedsections.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.sharedChunkSections()
                && !loader.isModLoaded("vmp") && !loader.isModLoaded("c2me");
        }
        if (mixinClassName.contains(".server.sharedlight.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.sharedChunkLight()
                && !loader.isModLoaded("vmp") && !loader.isModLoaded("c2me") && !loader.isModLoaded("scalablelux") && !loader.isModLoaded("starlight");
        }
        if (mixinClassName.contains(".server.cowlight.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.cowLightStorage()
                && !loader.isModLoaded("scalablelux") && !loader.isModLoaded("starlight");
        }
        if (mixinClassName.contains(".server.combat.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.fastEnchantmentIter()
                && !loader.isModLoaded("lithium");
        }
        if (mixinClassName.contains(".server.collision.")) {
            FabricLoader loader = FabricLoader.getInstance();
            return ExperimentalFlags.emptySectionCollision()
                && !loader.isModLoaded("lithium");
        }
        if (mixinClassName.contains(".server.chunktrace.")) {
            return !Boot.safeMode() && Boolean.getBoolean("fellesopt.traceServerChunks") && !FabricLoader.getInstance().isModLoaded("vmp");
        }
        if (mixinClassName.contains(".server.worldgen.")) {
            if (Boot.safeMode()) return false;
            boolean all = ExperimentalFlags.fastWorldgen();
            if (mixinClassName.endsWith(".FastPaletteCountMixin")
                || mixinClassName.endsWith(".FastPaletteDataMixin")
                || mixinClassName.endsWith(".FastPalettedReencodeMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastPaletteCount"))
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            if (mixinClassName.endsWith(".FastClimateParameterListMixin")
                || mixinClassName.endsWith(".FastMultiNoiseBiomeSourceMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastClimate"))
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            if (mixinClassName.endsWith(".FastMaterialRuleMixin")
                || mixinClassName.endsWith(".FastMaterialColumnMixin")
                || mixinClassName.endsWith(".MaterialRuleContextAccessor")
                || mixinClassName.endsWith(".FastMaterialRuleContextMixin")
                || mixinClassName.endsWith(".FastXoroshiroFactoryMixin")
                || mixinClassName.endsWith(".FastVerticalGradientMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastMaterialRules"))
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            if (mixinClassName.endsWith(".FastDoFillMixin")
                || mixinClassName.endsWith(".FastUniformSectionMixin")
                || mixinClassName.endsWith(".SingleValuePaletteAccessor")
                || mixinClassName.endsWith(".NoiseBasedAquiferAccessor")
                || mixinClassName.endsWith(".FastNoiseAquiferMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastDoFill"))
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            if (mixinClassName.endsWith(".DensityBufferAccessor")
                || mixinClassName.endsWith(".ScopedDensityBufferAccessor")
                || mixinClassName.endsWith(".FastDensityBufferArenaMixin")
                || mixinClassName.endsWith(".FastPerlinVolumeMixin")
                || mixinClassName.endsWith(".FastSmearedPerlinVolumeMixin")
                || mixinClassName.endsWith(".FastBeardifierMixin")) {
                // The climate fast path reads density buffers too.
                return (all || Boolean.getBoolean("fellesopt.fastMaterialRules")
                    || Boolean.getBoolean("fellesopt.fastDoFill")
                    || Boolean.getBoolean("fellesopt.fastClimate") && mixinClassName.endsWith("DensityBufferAccessor"))
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            if (mixinClassName.endsWith(".ParallelWorldgenMixin") || mixinClassName.endsWith(".ParallelTemplateCacheMixin")) {
                return FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER && ExperimentalFlags.parallelWorldgen()
                    && !FabricLoader.getInstance().isModLoaded("c2me");
            }
            return false;
        }
        if (mixinClassName.contains(".server.autosave.")) {
            return ExperimentalFlags.smoothAutosave() && !FabricLoader.getInstance().isModLoaded("servercore");
        }
        if (mixinClassName.contains(".server.chunksend.")) {
            return ExperimentalFlags.directionalChunkSend() && !FabricLoader.getInstance().isModLoaded("vmp");
        }
        if (mixinClassName.contains(".server.worldgentrace.")) {
            return !Boot.safeMode() && Boolean.getBoolean("fellesopt.traceWorldgen");
        }
        if (mixinClassName.contains(".render.gpuitem.")) {
            if (Boot.safeMode()) return false;
            boolean items = ExperimentalFlags.gpuInstancedItems();
            boolean models = ExperimentalFlags.gpuInstancedModels();
            boolean particles = ExperimentalFlags.gpuInstancedParticles();
            if (mixinClassName.endsWith(".FeatureRenderDispatcherGpuScopeMixin")) {
                return items || models || particles;
            }
            // Shared phase/order accessors are used by both GPU instanced items and GPU instanced models.
            if (mixinClassName.endsWith(".PreparedFrameAccessor")
                || mixinClassName.endsWith(".PreparedGroupAccessor")
                || mixinClassName.endsWith(".RenderTypeFeatureRendererOrderMixin")) {
                return items || models;
            }
            return items;
        }
        if (mixinClassName.contains(".render.gpumodel.")) {
            return ExperimentalFlags.gpuInstancedModels();
        }
        if (mixinClassName.contains(".render.gpuparticle.")) {
            return ExperimentalFlags.gpuInstancedParticles();
        }
        if (mixinClassName.contains(".render.packedparticle.")) {
            return ExperimentalFlags.anyPackedParticles();
        }
        if (mixinClassName.contains(".render.smoothlight.")) {
            return ExperimentalFlags.smoothLightUpdates();
        }
        if (mixinClassName.contains(".server.pipeline.")) {
            return ExperimentalFlags.traceChunkPipeline() && !FabricLoader.getInstance().isModLoaded("vmp");
        }
        if (mixinClassName.contains(".render.chunkvis.")) {
            return ExperimentalFlags.traceChunkPipeline();
        }
        // Mixins into Sodium classes live in a ".sodium." sub-package and only apply when Sodium is installed.
        if (mixinClassName.contains(".sodium.") && !CompatCapabilities.sodiumCuboid().usable()) return false;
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
        BuildProvenance.recordAppliedMixin();
        Feature feature = Features.forMixin(mixinClassName);
        if (feature != null) feature.markApplied(targetClassName, mixinClassName);
    }
}
