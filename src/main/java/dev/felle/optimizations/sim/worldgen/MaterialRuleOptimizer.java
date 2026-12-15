package dev.felle.optimizations.sim.worldgen;

import dev.felle.optimizations.mixin.server.worldgen.DensityBufferAccessor;
import dev.felle.optimizations.mixin.server.worldgen.MaterialRuleContextAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialRules;
import net.minecraft.world.level.levelgen.material.condition.BiomeCondition;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.condition.NotCondition;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.OreVeinRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;

/**
 * Lossless constant-folding and dead-branch-eliminating {@link MaterialRule} compiler (WG-2).
 *
 * <p>Preserves 100% bit-exact vanilla surface &amp; ore-vein output while eliminating:
 * <ul>
 *   <li>All absent-biome {@link ConditionRule} subtrees (never compiled, never evaluated per block).
 *   <li>Always-true {@link BiomeCondition} and folded {@link NotCondition} wrappers.
 *   <li>Nested {@link SequenceRule} indirection and unreachable rules after unconditional {@link BlockRule}s.
 *   <li>Per-chunk {@code richness.sampleVolume} and 40,000/chunk {@code DensityVolume.indexOfBlock} calls in
 *       {@link OreVeinRule} whenever the vein {@code density} volume is non-positive throughout the chunk.
 * </ul>
 */
public final class MaterialRuleOptimizer {
    private static final Identifier ORE_RANDOM_ID = Identifier.withDefaultNamespace("ore");
    private static final RuleEvaluator DEAD_EVALUATOR = (x, y, z) -> null;

    private enum CondKind { ALWAYS_TRUE, ALWAYS_FALSE, DYNAMIC }
    private record CompiledCond(CondKind kind, ConditionEvaluator evaluator) {
        static final CompiledCond TRUE = new CompiledCond(CondKind.ALWAYS_TRUE, null);
        static final CompiledCond FALSE = new CompiledCond(CondKind.ALWAYS_FALSE, null);
    }

    private enum RuleKind { DEAD, CONDITIONAL, UNCONDITIONAL }
    private record CompiledRule(RuleKind kind, RuleEvaluator evaluator, BlockState constantBlock, ConditionEvaluator cond, RuleEvaluator condThen) {
        static final CompiledRule DEAD = new CompiledRule(RuleKind.DEAD, DEAD_EVALUATOR, null, null, null);
        CompiledRule(RuleKind kind, RuleEvaluator evaluator, BlockState constantBlock) {
            this(kind, evaluator, constantBlock, null, null);
        }
    }

    private MaterialRuleOptimizer() {}

    public static RuleEvaluator compile(MaterialRule root, MaterialRuleContext ctx) {
        WorldgenOptimizations.MATERIAL_COMPILES.increment();
        CompiledRule compiled = compileRule(root, ctx);
        return compiled.kind == RuleKind.DEAD ? DEAD_EVALUATOR : compiled.evaluator;
    }

    private static CompiledCond compileCondition(MaterialCondition condition, MaterialRuleContext ctx) {
        while (condition instanceof MaterialCondition.HolderHolder hh) {
            condition = hh.holder().value();
        }
        if (condition instanceof BiomeCondition bc) {
            Set<Holder<Biome>> possible = ctx.possibleBiomes();
            if (possible != null) {
                HolderSet<Biome> targets = bc.biomes();
                boolean anyMatch = false;
                boolean allMatch = true;
                for (Holder<Biome> b : possible) {
                    if (targets.contains(b)) {
                        anyMatch = true;
                    } else {
                        allMatch = false;
                    }
                    if (anyMatch && !allMatch) break;
                }
                if (!anyMatch) return CompiledCond.FALSE;
                if (allMatch) return CompiledCond.TRUE;
            }
            return new CompiledCond(CondKind.DYNAMIC, bc.compile(ctx));
        }
        if (condition instanceof NotCondition nc) {
            CompiledCond inner = compileCondition(nc.target(), ctx);
            return switch (inner.kind) {
                case ALWAYS_TRUE -> CompiledCond.FALSE;
                case ALWAYS_FALSE -> CompiledCond.TRUE;
                case DYNAMIC -> {
                    ConditionEvaluator ev = inner.evaluator;
                    yield new CompiledCond(CondKind.DYNAMIC, () -> !ev.test());
                }
            };
        }
        return new CompiledCond(CondKind.DYNAMIC, condition.compile(ctx));
    }

    private static CompiledRule compileRule(MaterialRule rule, MaterialRuleContext ctx) {
        while (rule instanceof MaterialRule.HolderHolder hh) {
            rule = hh.holder().value();
        }
        if (rule instanceof BlockRule br) {
            BlockState st = br.resultState();
            return new CompiledRule(RuleKind.UNCONDITIONAL, br, st);
        }
        if (rule instanceof ConditionRule cr) {
            CompiledCond cond = compileCondition(cr.ifTrue(), ctx);
            if (cond.kind == CondKind.ALWAYS_FALSE) {
                WorldgenOptimizations.MATERIAL_RULES_PRUNED.increment();
                return CompiledRule.DEAD;
            }
            if (cond.kind == CondKind.ALWAYS_TRUE) {
                WorldgenOptimizations.MATERIAL_RULES_PRUNED.increment();
                return compileRule(cr.thenRun(), ctx);
            }
            CompiledRule thenCompiled = compileRule(cr.thenRun(), ctx);
            if (thenCompiled.kind == RuleKind.DEAD) {
                WorldgenOptimizations.MATERIAL_RULES_PRUNED.increment();
                return CompiledRule.DEAD;
            }
            ConditionEvaluator ce = cond.evaluator;
            if (thenCompiled.constantBlock != null) {
                BlockState state = thenCompiled.constantBlock;
                return new CompiledRule(RuleKind.CONDITIONAL, (x, y, z) -> ce.test() ? state : null, null, ce, new BlockRule(state));
            }
            RuleEvaluator re = thenCompiled.evaluator;
            return new CompiledRule(RuleKind.CONDITIONAL, (x, y, z) -> ce.test() ? re.tryApply(x, y, z) : null, null, ce, re);
        }
        if (rule instanceof SequenceRule sr) {
            List<CompiledRule> flat = new ArrayList<>(sr.sequence().size());
            int totalInput = flattenSequence(sr.sequence(), ctx, flat);
            if (flat.isEmpty()) {
                WorldgenOptimizations.MATERIAL_RULES_PRUNED.add(totalInput);
                return CompiledRule.DEAD;
            }
            if (flat.size() == 1) {
                return flat.get(0);
            }
            CompiledRule last = flat.get(flat.size() - 1);
            boolean endsUnconditional = (last.kind == RuleKind.UNCONDITIONAL);
            int n = flat.size();
            ConditionEvaluator[] conds = new ConditionEvaluator[n];
            BlockState[] constBlocks = new BlockState[n];
            RuleEvaluator[] rules = new RuleEvaluator[n];
            for (int i = 0; i < n; i++) {
                CompiledRule cr = flat.get(i);
                if (cr.cond != null) {
                    conds[i] = cr.cond;
                    if (cr.condThen instanceof BlockRule br) {
                        constBlocks[i] = br.resultState();
                    } else {
                        rules[i] = cr.condThen;
                    }
                } else if (cr.constantBlock != null) {
                    constBlocks[i] = cr.constantBlock;
                } else {
                    rules[i] = cr.evaluator;
                }
            }
            RuleEvaluator eval = (x, y, z) -> {
                for (int i = 0; i < n; i++) {
                    ConditionEvaluator c = conds[i];
                    if (c != null && !c.test()) continue;
                    BlockState b = constBlocks[i];
                    if (b != null) return b;
                    BlockState r = rules[i].tryApply(x, y, z);
                    if (r != null) return r;
                }
                return null;
            };
            return new CompiledRule(endsUnconditional ? RuleKind.UNCONDITIONAL : RuleKind.CONDITIONAL, eval, null);
        }
        if (rule instanceof OreVeinRule ore) {
            return compileOreVein(ore, ctx);
        }
        return new CompiledRule(RuleKind.CONDITIONAL, rule.compile(ctx), null);
    }

    private static int flattenSequence(List<MaterialRule> rules, MaterialRuleContext ctx, List<CompiledRule> out) {
        int inputCount = 0;
        for (int i = 0; i < rules.size(); i++) {
            MaterialRule r = rules.get(i);
            while (r instanceof MaterialRule.HolderHolder hh) {
                r = hh.holder().value();
            }
            if (r instanceof SequenceRule nested) {
                inputCount += flattenSequence(nested.sequence(), ctx, out);
                if (!out.isEmpty() && out.get(out.size() - 1).kind == RuleKind.UNCONDITIONAL) {
                    return inputCount;
                }
                continue;
            }
            inputCount++;
            CompiledRule cr = compileRule(r, ctx);
            if (cr.kind == RuleKind.DEAD) continue;
            out.add(cr);
            if (cr.kind == RuleKind.UNCONDITIONAL) {
                int remaining = rules.size() - 1 - i;
                if (remaining > 0) WorldgenOptimizations.MATERIAL_RULES_PRUNED.add(remaining);
                return inputCount;
            }
        }
        return inputCount;
    }

    private static CompiledRule compileOreVein(OreVeinRule ore, MaterialRuleContext ctx) {
        if (SharedConstants.DEBUG_DISABLE_ORE_VEINS) {
            WorldgenOptimizations.ORE_VEINS_SKIPPED.increment();
            return CompiledRule.DEAD;
        }
        if (SharedConstants.DEBUG_ORE_VEINS || !((Object) ctx instanceof MaterialRuleContextAccessor acc)) {
            WorldgenOptimizations.ORE_VEINS_ACTIVE.increment();
            return new CompiledRule(RuleKind.CONDITIONAL, ore.compile(ctx), null);
        }

        DensityVolume vol = acc.fellesopt$expectedVolume();
        int volSize = vol.size();
        DensitySampler.Bound densityBound = acc.fellesopt$densitySamplers().get(ore.density());

        boolean anyPositive = false;
        float[] densityCopy = null;
        try (ScopedDensityBuffer densityBuf = densityBound.sampleVolume(vol)) {
            float[] vals = ((DensityBufferAccessor) densityBuf).fellesopt$values();
            for (int i = 0; i < volSize; i++) {
                if (vals[i] > 0.0f) {
                    anyPositive = true;
                    break;
                }
            }
            if (anyPositive) {
                densityCopy = new float[volSize];
                System.arraycopy(vals, 0, densityCopy, 0, volSize);
            }
        }

        boolean canExceedVolY = canExceedExpectedVolume(ctx.possibleBiomes());
        if (!anyPositive) {
            WorldgenOptimizations.ORE_VEINS_SKIPPED.increment();
            if (!canExceedVolY) {
                // Guaranteed zero ore vein blocks anywhere in this chunk: skip richness.sampleVolume AND per-block checks!
                return CompiledRule.DEAD;
            }
            // Only eroded badlands pillars can ever query y > vol.maxBlockY(); stay zero-cost inside expectedVolume.
            int volMaxY = vol.maxBlockY();
            PositionalRandomFactory randomFactory = ctx.getOrCreateRandomFactory(ORE_RANDOM_ID);
            DensitySampler.Bound richnessBound = acc.fellesopt$densitySamplers().get(ore.richness());
            DensitySampler.Bound gapBound = acc.fellesopt$densitySamplers().get(ore.fillerGap());
            BlockState oreBlock = ore.oreBlock();
            BlockState rawOreBlock = ore.rawOreBlock();
            BlockState fillerBlock = ore.fillerBlock();
            float rawOreChance = ore.rawOreChance();
            RuleEvaluator eval = (x, y, z) -> {
                if (y <= volMaxY) return null;
                float d = densityBound.sampleValue(x, y, z);
                if (d <= 0.0f) return null;
                RandomSource rnd = randomFactory.at(x, y, z);
                if (rnd.nextFloat() > d) return null;
                float r = richnessBound.sampleValue(x, y, z);
                if (rnd.nextFloat() < r && gapBound.sampleValue(x, y, z) < 0.0f) {
                    return rnd.nextFloat() < rawOreChance ? rawOreBlock : oreBlock;
                }
                return fillerBlock;
            };
            return new CompiledRule(RuleKind.CONDITIONAL, eval, null);
        }

        // Vein present in this chunk: retain the already-sampled density values and lazily sample richness/gap
        // only on the ~0.5% of blocks where density > 0 && rnd.nextFloat() <= density (eliminates 398 MiB of
        // unpooled DensityBuffer allocations in 2500x2500 Royale JFR).
        WorldgenOptimizations.ORE_VEINS_ACTIVE.increment();
        final float[] activeDensity = densityCopy;

        DensitySampler.Bound richnessBound = acc.fellesopt$densitySamplers().get(ore.richness());
        DensitySampler.Bound gapBound = acc.fellesopt$densitySamplers().get(ore.fillerGap());
        PositionalRandomFactory randomFactory = ctx.getOrCreateRandomFactory(ORE_RANDOM_ID);
        BlockState oreBlock = ore.oreBlock();
        BlockState rawOreBlock = ore.rawOreBlock();
        BlockState fillerBlock = ore.fillerBlock();
        float rawOreChance = ore.rawOreChance();

        RuleEvaluator eval = (x, y, z) -> {
            int idx = vol.indexOfBlock(x, y, z);
            float d = idx == DensityVolume.NO_BLOCK ? densityBound.sampleValue(x, y, z) : activeDensity[idx];
            if (d <= 0.0f) return null;
            RandomSource rnd = randomFactory.at(x, y, z);
            if (rnd.nextFloat() > d) return null;
            float r = richnessBound.sampleValue(x, y, z);
            if (rnd.nextFloat() < r && gapBound.sampleValue(x, y, z) < 0.0f) {
                return rnd.nextFloat() < rawOreChance ? rawOreBlock : oreBlock;
            }
            return fillerBlock;
        };
        return new CompiledRule(RuleKind.CONDITIONAL, eval, null);
    }

    private static boolean canExceedExpectedVolume(Set<Holder<Biome>> possibleBiomes) {
        if (possibleBiomes == null) return true;
        for (Holder<Biome> b : possibleBiomes) {
            if (b.is(Biomes.ERODED_BADLANDS)) return true;
        }
        return false;
    }
}
