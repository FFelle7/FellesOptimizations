package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class CoreTests {
    public static void main(String[] args) throws Exception {
        TestSupport t = new TestSupport("Core");

        t.test("default policy requires explicit qualification", () -> {
            FeatureConfig c = FeatureConfig.parse("{}", false);
            check(!c.enabled(Feature.builder("a", Tier.SAFE).build()), "unreviewed SAFE stays off");
            for (Feature feature : Features.ALL) {
                check(c.enabled(feature) == feature.internal, "fresh defaults: " + feature.id);
            }
            check(c.enabled(Features.DIAGNOSTICS), "diagnostics available");
            check(!c.enabled(Feature.builder("b", Tier.VISUAL).build()), "visual off");
            check(!c.enabled(Feature.builder("c", Tier.AGGRESSIVE).build()), "aggressive off");
        });

        t.test("config values override defaults; junk values are ignored", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"features\":{\"a\":false,\"b\":true,\"c\":\"yes\"}}", false);
            check(!c.enabled(Feature.builder("a", Tier.SAFE).build()), "a off");
            check(c.enabled(Feature.builder("b", Tier.VISUAL).build()), "b on");
            check(!c.enabled(Feature.builder("c", Tier.AGGRESSIVE).build()), "c keeps default");
        });

        t.test("broken config falls back to defaults in lenient mode", () -> {
            FeatureConfig c = FeatureConfig.parse("{ not json", true);
            check(c.loadProblem() != null, "problem recorded");
            check(!c.enabled(Features.ITEM_BACKFACE_CULLING), "defaults used");
        });

        t.test("experimental beta flags default off, load per key, and survive a save round trip", () -> {
            ExperimentalFlags.loadFromConfig(FeatureConfig.parse("{}", false).experimental());
            check(!ExperimentalFlags.anyEnabled(), "no experimental flag on by default");
            FeatureConfig c = FeatureConfig.parse("{\"experimental\":{\"gpu_instanced_items\":true,\"packed_totem_particles\":true,"
                + "\"gpu_instanced_particles\":true,\"direct_packed_particle_bridge\":false,\"gpu_instanced_models\":\"yes\"}}", false);
            ExperimentalFlags.loadFromConfig(c.experimental());
            check(ExperimentalFlags.gpuInstancedItems(), "items on");
            check(!ExperimentalFlags.gpuInstancedModels(), "junk value ignored");
            check(ExperimentalFlags.packedTotemParticles() && !ExperimentalFlags.packedCritParticles(), "per-type packed toggles");
            check(!ExperimentalFlags.directPackedParticleBridge(), "bridge individually disabled");
            String saved = c.toJson(java.util.List.of());
            check(saved.contains("\"experimental\"") && saved.contains("\"packed_totem_particles\": true"), "experimental block preserved on save");
            ExperimentalFlags.resetForTests();
            check(!ExperimentalFlags.anyEnabled(), "reset");
        });

        t.test("broken file is kept as .broken", () -> {
            Path dir = Files.createTempDirectory("fo-config");
            Path file = dir.resolve("fellesoptimizations.json");
            Files.writeString(file, "[[[");
            FeatureConfig c = FeatureConfig.load(file);
            check(c.loadProblem() != null, "problem recorded");
            check(Files.exists(dir.resolve("fellesoptimizations.json.broken")), "backup written");
        });

        t.test("config round trip", () -> {
            Path dir = Files.createTempDirectory("fo-config");
            Path file = dir.resolve("fellesoptimizations.json");
            FeatureConfig c = FeatureConfig.load(file);
            c.set("entity_culling", false);
            c.save(file, Features.ALL);
            FeatureConfig back = FeatureConfig.load(file);
            check(!back.enabled(Features.ENTITY_CULLING), "saved value read back");
            check(!Files.readString(file).contains("\"visibility\""), "internal features are not written");
        });

        t.test("conflicting mod makes the feature stand down", () -> {
            Feature f = Feature.builder("x", Tier.SAFE).conflicts("entityculling").build();
            Boot.Decision d = Boot.decide(f, FeatureConfig.parse("{}", false), Set.of("entityculling")::contains, false);
            check("entityculling".equals(d.conflictMod()), "conflict found");
            Boot.Decision ok = Boot.decide(f, FeatureConfig.parse("{}", false), Set.of("sodium")::contains, false);
            check(ok.conflictMod() == null, "no conflict");
        });

        t.test("safe mode blocks even opt-in SAFE hooks", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"features\":{\"v\":true}}", false);
            c.set(Features.IDLE_FURNACE.id, true);
            check(Boot.decide(Features.IDLE_FURNACE, c, m -> false, true).safeModeBlocked(), "furnace blocked");
            check(!Boot.decide(Features.DIAGNOSTICS, c, m -> false, true).safeModeBlocked(), "diagnostics stay");
            check(Boot.decide(Feature.builder("v", Tier.VISUAL).build(), c, m -> false, true).safeModeBlocked(), "visual blocked");
            check(Boot.decide(Feature.builder("a", Tier.AGGRESSIVE).build(), c, m -> false, true).safeModeBlocked(), "aggressive blocked");
        });

        t.test("every known conflict mod id is listed", () -> {
            for (String id : List.of("lithium", "entityculling", "moreculling", "dynamic_fps", "ferritecore", "badoptimizations",
                "immediatelyfast", "krypton", "enhancedblockentities")) {
                check(Features.KNOWN_MODS.contains(id), id);
            }
            check(Features.ENTITY_CULLING.conflicts.contains("entityculling"), "entity culling stands down for Entity Culling");
            check(Features.BLOCK_ENTITY_CULLING.conflicts.contains("entityculling"), "block entity culling stands down for Entity Culling");
        });

        t.test("mixins map to features by package", () -> {
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.entity.LevelExtractorEntityMixin") == Features.ENTITY_CULLING, "entity");
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.blockentity.BlockEntityRenderDispatcherMixin") == Features.BLOCK_ENTITY_CULLING, "block entity");
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.visibility.ClientLevelBlockMixin") == Features.VISIBILITY, "visibility");
            check(Features.forMixin("dev.felle.optimizations.mixin.core.diag.MinecraftFrameMixin") == Features.DIAGNOSTICS, "diagnostics");
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.entityx.Foo") == null, "no prefix confusion");
            check(Features.forMixin("com.example.Other") == null, "foreign mixin");
        });

        t.test("a half-applied feature stays inert", () -> {
            Feature f = Feature.builder("half", Tier.SAFE).mixins("test.half").runtimeSwitchable().build();
            f.boot(true, null, false);
            f.expect("a.Target", "m.A");
            f.expect("b.Target", "m.B");
            f.markApplied("a.Target", "m.A");
            check(!f.active(), "one of two mixins applied: inert");
            check(f.status().startsWith("inert"), "status explains: " + f.status());
            check(f.pendingTargets().equals(List.of("b.Target")), "pending target listed");
            f.markApplied("b.Target", "m.B");
            check(f.active(), "all applied: active");
        });

        t.test("runtime switch, failure and requirements", () -> {
            Feature base = Feature.builder("base", Tier.SAFE).build();
            Feature f = Feature.builder("dep", Tier.SAFE).requires(base).runtimeSwitchable().build();
            base.boot(true, null, false);
            f.boot(true, null, false);
            check(f.active(), "active");
            check(f.setRuntimeEnabled(false) && !f.active(), "switched off");
            check(f.setRuntimeEnabled(true) && f.active(), "switched on");
            base.fail("test", new RuntimeException("x"));
            f.refresh();
            check(!f.active(), "requirement failed");
            f.fail("test", new RuntimeException("y"));
            check(f.status().contains("failed"), "failure in status");
        });

        t.test("feature off in config but switchable keeps its mixins; restart-only does not", () -> {
            Feature switchable = Feature.builder("sw", Tier.VISUAL).runtimeSwitchable().build();
            switchable.boot(false, null, false);
            check(switchable.gateOpen(), "switchable keeps mixins");
            check(!switchable.active(), "but is off");
            Feature fixed = Feature.builder("fx", Tier.VISUAL).build();
            fixed.boot(false, null, false);
            check(!fixed.gateOpen(), "restart-only feature skips mixins");
            check(!fixed.setRuntimeEnabled(true), "cannot be switched on at runtime");
        });

        t.test("number settings: defaults, clamping, junk ignored, round trip", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"settings\":{\"entity_budget\":-5,\"sign_text_distance\":64,\"pregen_parallel\":\"x\"}}", false);
            check(c.setting(Setting.ENTITY_BUDGET) == Setting.ENTITY_BUDGET.min, "clamped up to the minimum");
            check(c.setting(Setting.SIGN_TEXT_DISTANCE) == 64, "value read");
            check(c.setting(Setting.PREGEN_PARALLEL) == Setting.PREGEN_PARALLEL.defaultValue, "junk value keeps default");
            Path dir = Files.createTempDirectory("fo-settings");
            Path file = dir.resolve("fellesoptimizations.json");
            c.setSetting("dropped_item_lod_distance", 24);
            c.save(file, Features.ALL);
            FeatureConfig back = FeatureConfig.load(file);
            check(back.setting(Setting.ITEM_LOD_DISTANCE) == 24, "saved value read back");
            check(back.setting(Setting.SIGN_TEXT_DISTANCE) == 64, "other value kept");
            check(Files.readString(file).contains("\"hidden_entity_tick_interval\": 4"), "defaults written so they can be edited");
        });

        t.test("new features: tiers, defaults and mixin packages", () -> {
            check(Features.PARTICLE_CULLING.tier == Tier.SAFE && Features.SIGN_TEXT_CULLING.tier == Tier.SAFE
                && Features.CLIENT_PUSH_SKIP.tier == Tier.SAFE && Features.PARTICLE_LIGHT_CACHE.tier == Tier.SAFE
                && Features.HOLOGRAM_FAST_PATH.tier == Tier.SAFE && Features.WORKER_PRIORITY.tier == Tier.SAFE, "safe ones");
            check(Features.SIGN_TEXT_DISTANCE.tier == Tier.VISUAL && Features.ENTITY_BUDGET.tier == Tier.VISUAL
                && Features.HIDDEN_ENTITY_TICKS.tier == Tier.VISUAL && Features.DROPPED_ITEM_LOD.tier == Tier.VISUAL, "visual ones");
            check(Features.SERVER_GOVERNOR.tier == Tier.AGGRESSIVE, "governor is aggressive");
            for (Feature f : Features.ALL) {
                if (!f.internal) check(f.runtimeSwitchable, f.id + " should be switchable at runtime");
            }
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.signtext.SignTextSideMixin") == Features.SIGN_TEXT_CULLING, "sign side");
            check(Features.forMixin("dev.felle.optimizations.mixin.culling.signdistance.SignTextDistanceMixin") == Features.SIGN_TEXT_DISTANCE, "sign distance");
            check(Features.forMixin("dev.felle.optimizations.mixin.sim.push.LivingEntityPushMixin") == Features.CLIENT_PUSH_SKIP, "push");
            check(Features.forMixin("dev.felle.optimizations.mixin.render.particlelight.ParticleLightMixin") == Features.PARTICLE_LIGHT_CACHE, "light");
            check(Features.SIGN_TEXT_CULLING.conflicts.contains("moreculling"), "sign text stands down for More Culling");
        });

        t.test("particle settings preserve defaults, selections, mod ids and unknown switches", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"effects\":{\"particles\":false,\"future_effect\":false,\"block_particles\":\"no\"},"
                + "\"disabled_particles\":[\"minecraft:flame\",\"example:sparks\",false,17]}", false);
            check(!c.effect(EffectSetting.PARTICLES), "master off");
            check(c.effect(EffectSetting.BLOCK_PARTICLES) && c.effect(EffectSetting.ITEM_PICKUP), "junk and absent switches default on");
            check(c.disabledParticles().equals(Set.of("minecraft:flame", "example:sparks")), "valid ids retained");
            c.setEffect(EffectSetting.PARTICLES, true);
            c.setParticle("minecraft:flame", true);
            c.setParticle("minecraft:smoke", false);
            Path file = Files.createTempDirectory("fo-particles").resolve("config.json");
            c.save(file, Features.ALL);
            FeatureConfig back = FeatureConfig.load(file);
            check(back.effect(EffectSetting.PARTICLES), "master restored independently");
            check(back.disabledParticles().equals(Set.of("example:sparks", "minecraft:smoke")), "selections round trip");
            check(Files.readString(file).contains("\"future_effect\": false"), "unknown switches preserved");
        });

        t.test("broken extras cannot leak partially parsed configuration", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"features\":[]}", true);
            check(c.effect(EffectSetting.PARTICLES) && c.disabledParticles().isEmpty(), "fallback keeps all effects enabled");
        });

        t.test("crash guard: marker left behind means safe mode next launch", () -> {
            Path dir = Files.createTempDirectory("fo-guard");
            CrashGuard first = new CrashGuard(dir.resolve("fellesoptimizations.boot"));
            check(!first.begin(), "first launch is clean");
            // the game dies here: reachedMenu() is never called
            CrashGuard second = new CrashGuard(dir.resolve("fellesoptimizations.boot"));
            check(second.begin(), "second launch sees the failed one");
            second.reachedMenu();
            CrashGuard third = new CrashGuard(dir.resolve("fellesoptimizations.boot"));
            check(!third.begin(), "after a good launch the next one is clean");
        });

        t.test("lossless migration disables quality changes while retaining unknown keys", () -> {
            var c = FeatureConfig.parse("""
                {"features":{"server_governor":true,"entity_culling":true,"future":false},
                 "effects":{"particles":false},"disabled_particles":["minecraft:smoke"],"future":{"value":15}}
                """, false);
            c.selectLossless();
            check(!c.enabled(Features.SERVER_GOVERNOR), "no simulation-distance changes");
            check(!c.enabled(Features.ENTITY_CULLING), "sampled occlusion is opt-in");
            check(c.effect(EffectSetting.PARTICLES) && c.disabledParticles().isEmpty(), "restore particle eligibility");
            String migrated = c.toJson(Features.ALL);
            check(migrated.contains("\"value\": 15") && migrated.contains("\"future\": false"), "unknown input survives");
            check(FeatureConfig.parse(migrated, false).hasLosslessMigration(), "migration is marked in the same write");
        });
        t.test("JSON-only worldgen enables the parity oracle and work counters", () -> {
            ExperimentalFlags.loadFromConfig(java.util.Map.of("fast_worldgen", true));
            try {
                check(dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.fastPaletteCountEnabled(), "palette");
                check(dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.fastMaterialRulesEnabled(), "surface");
                check(dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.fastDoFillEnabled(), "density");
            } finally {
                ExperimentalFlags.resetForTests();
            }
        });
        t.test("every worldgen switch that casts a density buffer also applies the accessor for it", () -> {
            System.setProperty("fellesopt.fastClimate", "true");
            try {
                check(new MixinGate().shouldApplyMixin("net.minecraft.world.level.levelgen.DensityBuffer",
                    "dev.felle.optimizations.mixin.server.worldgen.DensityBufferAccessor"), "fastClimate alone");
            } finally {
                System.clearProperty("fellesopt.fastClimate");
            }
        });
        t.test("graphics tiers: every tier sets every setting, ordered from least to most", () -> {
            var tiers = GraphicsTier.values();
            check(tiers.length == 4 && tiers[0] == GraphicsTier.LOW && tiers[3] == GraphicsTier.ULTRA, "low, medium, high, ultra");
            var keys = GraphicsTier.LOW.settings().keySet();
            for (GraphicsTier tier : tiers) check(tier.settings().keySet().equals(keys), tier + " sets exactly the same settings");
            check(keys.contains("renderDistance") && keys.contains("particles") && keys.contains("cloudStatus")
                && keys.contains("sodium.useBlockFaceCulling"), "vanilla and Sodium settings are covered");
            int[] distance = new int[4], simulation = new int[4];
            double[] entities = new double[4];
            for (int i = 0; i < 4; i++) {
                distance[i] = Integer.parseInt(tiers[i].settings().get("renderDistance"));
                simulation[i] = Integer.parseInt(tiers[i].settings().get("simulationDistance"));
                entities[i] = Double.parseDouble(tiers[i].settings().get("entityDistanceScaling"));
            }
            for (int i = 1; i < 4; i++) {
                check(distance[i] > distance[i - 1] && simulation[i] > simulation[i - 1] && entities[i] > entities[i - 1],
                    tiers[i] + " reaches further than " + tiers[i - 1]);
            }
            check(GraphicsTier.LOW.settings().get("particles").equals("MINIMAL") && GraphicsTier.ULTRA.settings().get("particles").equals("ALL"),
                "particles from minimal to all");
            check(GraphicsTier.LOW.settings().get("cloudStatus").equals("OFF") && GraphicsTier.ULTRA.settings().get("cloudStatus").equals("FANCY"),
                "clouds off to fancy");
            check(GraphicsTier.LOW.settings().get("ambientOcclusion").equals("false") && GraphicsTier.ULTRA.settings().get("ambientOcclusion").equals("true"),
                "smooth lighting only above low");
            check(GraphicsTier.fromName("ultra") == GraphicsTier.ULTRA && GraphicsTier.fromName(" Low ") == GraphicsTier.LOW && GraphicsTier.fromName("fast") == null,
                "names parse leniently");
            check(GraphicsTier.LOW.featureProfile().equals("EMERGENCY") && GraphicsTier.MEDIUM.featureProfile().equals("COMPETITIVE")
                && GraphicsTier.HIGH.featureProfile().equals("NEAR_IDENTICAL") && GraphicsTier.ULTRA.featureProfile().equals("LOSSLESS"),
                "feature switches: everything on at low, only the lossless ones at ultra");
        });

        t.test("an unrelated rollback snapshot never authorizes replacing the current file", () -> {
            Path dir = Files.createTempDirectory("fo-stale-backup");
            Path current = dir.resolve("fellesoptimizations.json");
            Path backup = dir.resolve("fellesoptimizations-before-lossless.json");
            String legacy = "{\"features\":{\"entity_culling\":true},\"future\":13}";
            String previous = "{\"features\":{\"entity_culling\":false},\"future\":12}";
            Files.writeString(current, legacy);
            Files.writeString(backup, previous);
            Boot.init(dir, ignored -> false);
            check(Files.readString(current).equals(legacy), "source preserved");
            check(!Boot.losslessMigrationApplied() && !Boot.configured(Features.ENTITY_CULLING), "safe defaults");
            check(!Boot.restoreBeforeLossless(), "no undo against the wrong file");
            check(Files.readString(backup).equals(previous), "snapshot preserved");
        });
        t.finish();
    }
}
