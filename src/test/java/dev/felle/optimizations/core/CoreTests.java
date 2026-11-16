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

        t.test("tier defaults: SAFE on, VISUAL and AGGRESSIVE off", () -> {
            FeatureConfig c = FeatureConfig.parse("{}", false);
            check(c.enabled(Feature.builder("a", Tier.SAFE).build()), "safe on");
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
            check(c.enabled(Feature.builder("a", Tier.SAFE).build()), "defaults used");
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

        t.test("safe mode blocks VISUAL and AGGRESSIVE only", () -> {
            FeatureConfig c = FeatureConfig.parse("{\"features\":{\"v\":true}}", false);
            check(!Boot.decide(Feature.builder("s", Tier.SAFE).build(), c, m -> false, true).safeModeBlocked(), "safe stays");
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

        t.finish();
    }
}
