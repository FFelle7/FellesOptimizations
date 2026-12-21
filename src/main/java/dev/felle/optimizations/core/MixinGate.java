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

    // A finite set of configuration/target pairs. Include the experimental early returns.
    private static final java.util.Map<String, String> decisions = new java.util.concurrent.ConcurrentHashMap<>();

    public static java.util.Map<String, String> decisions() { return java.util.Map.copyOf(decisions); }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        boolean selected = select(targetClassName, mixinClassName);
        decisions.putIfAbsent(mixinClassName + "@" + targetClassName, selected ? "pending" : "gated");
        return selected;
    }

    private boolean select(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(".render.shader.StackGuard")) {
            // Repairs a broken OS invariant and logs it; stays active in safe mode.
            return Boolean.parseBoolean(System.getProperty("fellesopt.stackGuard", "true"));
        }
        if (mixinClassName.contains(".render.shader.")) {
            return !Boot.safeMode() && (!mixinClassName.endsWith(".ShaderTranslationMixin")
                    || Boolean.parseBoolean(System.getProperty("fellesopt.shaderTranslations", "true")));
        }
        if (mixinClassName.contains(".render.storage.")) {
            return StorageCompatibility.permitted();
        }
        if (mixinClassName.contains(".render.transientmem.")) {
            if (Boot.safeMode()) return false;
            if (mixinClassName.endsWith(".GlRenderPassPushBatchMixin")
                    || mixinClassName.endsWith(".FrontendRenderPassPushBatchMixin")) {
                return Boolean.parseBoolean(System.getProperty("fellesopt.terrainPushBatch", "true"));
            }
            if (mixinClassName.endsWith(".DefaultChunkRendererPushBatchMixin")) {
                return FabricLoader.getInstance().isModLoaded("sodium")
                        && Boolean.parseBoolean(System.getProperty("fellesopt.terrainPushBatch", "true"));
            }
            if (mixinClassName.endsWith(".RenderSectionManagerTickThrottleMixin")) {
                return FabricLoader.getInstance().isModLoaded("sodium")
                        && Boolean.parseBoolean(System.getProperty("fellesopt.sodiumSetupThrottle", "true"));
            }
            if (mixinClassName.endsWith(".GlBufferRangeMapMixin")) {
                return Boolean.parseBoolean(System.getProperty("fellesopt.transientMemoryPool", "true"))
                        && Boolean.parseBoolean(System.getProperty("fellesopt.mutableRangeMap", "true"));
            }
            if (mixinClassName.endsWith(".GlStateCacheMixin")
                    || mixinClassName.endsWith(".VertexArrayCloseMixin")) {
                return Boolean.parseBoolean(System.getProperty("fellesopt.glStateCache", "true"));
            }
            if (mixinClassName.endsWith(".GuiNodeBoundsMixin")
                    || mixinClassName.endsWith(".GuiRenderStateMixin")) {
                return Boolean.parseBoolean(System.getProperty("fellesopt.guiBoundsCache", "true"));
            }
            if (mixinClassName.endsWith(".LivingEntityCullBoxMixin")) {
                return Boolean.parseBoolean(System.getProperty("fellesopt.fastEntityFlags", "true"));
            }
            return Boolean.parseBoolean(System.getProperty("fellesopt.transientMemoryPool", "true"));
        }
        if (mixinClassName.contains(".server.chunkarray.")) {
            return ExperimentalFlags.bulkPaletteWrite() && ExperimentalOwnership.blocked(ExperimentalFlags.BULK_PALETTE_WRITE) == null;
        }
        if (mixinClassName.contains(".server.chunkread.")) {
            return ExperimentalFlags.bulkPaletteRead();
        }
        if (mixinClassName.contains(".server.sharedsections.")) {
            return ExperimentalFlags.sharedChunkSections() && ExperimentalOwnership.blocked(ExperimentalFlags.SHARED_CHUNK_SECTIONS) == null;
        }
        if (mixinClassName.contains(".server.sharedlight.")) {
            return ExperimentalFlags.sharedChunkLight() && ExperimentalOwnership.blocked(ExperimentalFlags.SHARED_CHUNK_LIGHT) == null;
        }
        if (mixinClassName.contains(".server.cowlight.")) {
            return ExperimentalFlags.cowLightStorage() && ExperimentalOwnership.blocked(ExperimentalFlags.COW_LIGHT_STORAGE) == null;
        }
        if (mixinClassName.contains(".server.advancement.")) {
            if (Boot.safeMode() || FabricLoader.getInstance().isModLoaded("lithium")) return false;
            if (mixinClassName.endsWith(".EnterBlockMixin")) {
                return Boolean.getBoolean("fellesopt.enterBlockMiss");
            }
            return Boolean.parseBoolean(System.getProperty("fellesopt.fastAdvancements", "true"));
        }
        if (mixinClassName.contains(".server.combat.")) {
            if (mixinClassName.endsWith(".EntitySharedFlagMixin")
                    || mixinClassName.endsWith(".SynchedEntityDataFlagMixin")) {
                return !Boot.safeMode() && Boolean.parseBoolean(System.getProperty("fellesopt.fastEntityFlags", "true"));
            }
            return ExperimentalFlags.fastEnchantmentIter() && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_ENCHANTMENT_ITER) == null;
        }
        if (mixinClassName.contains(".server.collision.")) {
            return ExperimentalFlags.emptySectionCollision() && ExperimentalOwnership.blocked(ExperimentalFlags.EMPTY_SECTION_COLLISION) == null;
        }
        if (mixinClassName.contains(".server.chunktrace.")) {
            return !Boot.safeMode() && Boolean.getBoolean("fellesopt.traceServerChunks") && !FabricLoader.getInstance().isModLoaded("vmp");
        }
        if (mixinClassName.equals("dev.felle.optimizations.mixin.server.worldgen.AquiferRankMixin")
                || mixinClassName.equals("dev.felle.optimizations.mixin.server.worldgen.AquiferRankFillMixin")) {
            return AquiferRankCompatibility.permitted();
        }
        if (mixinClassName.contains(".server.worldgen.")) {
            if (Boot.safeMode()) return false;
            boolean all = ExperimentalFlags.fastWorldgen();
            if (mixinClassName.endsWith(".FourBitStorageMixin")) {
                return Boolean.getBoolean("fellesopt.fourBitWords")
                    && (all || Boolean.getBoolean("fellesopt.fastPaletteCount"))
                    && ExperimentalFlags.sharedChunkSections()
                    && ExperimentalOwnership.blocked(ExperimentalFlags.SHARED_CHUNK_SECTIONS) == null
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null
                    && CompatCapabilities.fourBitStorage();
            }
            if (mixinClassName.endsWith(".FastPaletteCountMixin")
                || mixinClassName.endsWith(".FastPaletteDataMixin")
                || mixinClassName.endsWith(".FastPalettedReencodeMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastPaletteCount"))
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null;
            }
            if (mixinClassName.endsWith(".FastClimateParameterListMixin")
                || mixinClassName.endsWith(".FastMultiNoiseBiomeSourceMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastClimate"))
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null;
            }
            if (mixinClassName.endsWith(".FastMaterialRuleMixin")
                || mixinClassName.endsWith(".FastMaterialColumnMixin")
                || mixinClassName.endsWith(".MaterialRuleContextAccessor")
                || mixinClassName.endsWith(".FastMaterialRuleContextMixin")
                || mixinClassName.endsWith(".FastXoroshiroFactoryMixin")
                || mixinClassName.endsWith(".FastVerticalGradientMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastMaterialRules"))
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null;
            }
            if (mixinClassName.endsWith(".FastDoFillMixin")
                || mixinClassName.endsWith(".FastUniformSectionMixin")
                || mixinClassName.endsWith(".SingleValuePaletteAccessor")
                || mixinClassName.endsWith(".NoiseBasedAquiferAccessor")
                || mixinClassName.endsWith(".FastNoiseAquiferMixin")) {
                return (all || Boolean.getBoolean("fellesopt.fastDoFill"))
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null;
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
                    && ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN) == null;
            }
            if (mixinClassName.endsWith(".ParallelWorldgenMixin") || mixinClassName.endsWith(".ParallelTemplateCacheMixin")) {
                return ExperimentalFlags.parallelWorldgen() && ExperimentalOwnership.blocked(ExperimentalFlags.PARALLEL_WORLDGEN) == null;
            }
            return false;
        }
        if (mixinClassName.contains(".server.autosave.")) {
            return ExperimentalFlags.smoothAutosave() && ExperimentalOwnership.blocked(ExperimentalFlags.SMOOTH_AUTOSAVE) == null;
        }
        if (mixinClassName.contains(".server.chunksend.")) {
            return ExperimentalFlags.directionalChunkSend() && ExperimentalOwnership.blocked(ExperimentalFlags.DIRECTIONAL_CHUNK_SEND) == null;
        }
        if (mixinClassName.contains(".server.worldgentrace.")) {
            return !Boot.safeMode() && Boolean.getBoolean("fellesopt.traceWorldgen");
        }
        if (mixinClassName.contains(".render.gpuitem.")) {
            if (Boot.safeMode()) return false;
            boolean items = ExperimentalFlags.gpuInstancedItems();
            boolean models = ExperimentalFlags.gpuInstancedModels();
            boolean particles = ExperimentalFlags.gpuInstancedParticles();
            if (mixinClassName.endsWith(".PreparedFeatureAccessor")) {
                return (items || models) && Boolean.parseBoolean(System.getProperty("fellesopt.lazyGear", "true"));
            }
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
        if (mixinClassName.contains(".render.indirect.")) {
            if (!IndirectSupport.STATUS.equals("verified")) return false;
            if (mixinClassName.endsWith(".TerrainViewMixin")) return IndirectSupport.VIEWS;
            return mixinClassName.endsWith(".TerrainCommandMixin") && IndirectSupport.INDIRECT;
        }
        if (mixinClassName.contains(".render.shortindex.")) return ShortIndexSupport.STATUS.equals("verified");
        if (mixinClassName.contains(".render.planes.")) return TerrainSupport.STATUS.equals("verified");
        if (mixinClassName.contains(".render.expiry.")) return ChunkExpirySupport.STATUS.equals("verified");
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
        decisions.put(mixinClassName + "@" + targetClassName, "applied");
        BuildProvenance.recordAppliedMixin();
        Feature feature = Features.forMixin(mixinClassName);
        if (feature != null) feature.markApplied(targetClassName, mixinClassName);
    }
}
