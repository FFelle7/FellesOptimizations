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

        t.test("ordered expiry matches full scans, including strict ties, movement and invalidation", () -> {
            var a = new it.unimi.dsi.fastutil.longs.Long2ReferenceLinkedOpenHashMap<Long>();
            var b = new it.unimi.dsi.fastutil.longs.Long2ReferenceLinkedOpenHashMap<Long>();
            var rng = new java.util.Random(889);
            long time = 0;
            for (int step=0; step<2000; step++) {
                for (int j=0; j<32; j++) {
                    long pos = rng.nextInt(1024);
                    if (rng.nextInt(10)==0) { a.remove(pos); b.remove(pos); continue; }
                    if (a.getAndMoveToLast(pos)==null && a.size()>=512) a.removeFirst();
                    if (b.getAndMoveToLast(pos)==null && b.size()>=512) b.removeFirst();
                    Long stamp = time;
                    a.putAndMoveToLast(pos,stamp);
                    b.putAndMoveToLast(pos,stamp);
                }
                if (step%101==0) time+=5_000_000_000L;
                else if (step%139==0) time+=6_000_000_000L;
                else time+=rng.nextInt(3)*10_000_000L;
                long now = time;
                boolean changed = a.values().removeIf(t0 -> now > t0+5_000_000_000L);
                int removed = OrderedExpiry.drain(b.values(), t0 -> now > t0+5_000_000_000L);
                check(changed == (removed>0) && a.equals(b) &&
                    java.util.Arrays.equals(a.keySet().toLongArray(), b.keySet().toLongArray()), "map state " + step);
            }
            check(!OrderedExpiry.safe(-1) && !OrderedExpiry.safe(Long.MAX_VALUE-1), "clock guard");
        });

        t.test("experimental eligibility reports the actual ownership gate", () -> {
            var mods = Set.of("lithium","starlight","vmp");
            for (String key : List.of("fast_enchantment_iter","empty_section_collision","shared_chunk_sections",
                    "cow_light_storage","shared_chunk_light","bulk_palette_write","directional_chunk_send"))
                check(ExperimentalOwnership.blocked(key,mods::contains,false)!=null,key);
            check(ExperimentalOwnership.blocked("parallel_worldgen",mods::contains,false,4)!=null,"<=4 core integrated blocked");
            check(ExperimentalOwnership.blocked("parallel_worldgen",mods::contains,false,6)==null,"6+ core integrated allowed");
            check(ExperimentalOwnership.blocked("parallel_worldgen",mods::contains,true,2)==null,"dedicated");
            check(ExperimentalOwnership.blocked("fast_worldgen","c2me"::equals,true)!=null,"worldgen gate");
            check(ExperimentalOwnership.blocked("gpu_instanced_models",mods::contains,false)==null,"unrelated renderer");
        });

        t.test("stable plane order preserves full quad bytes, barriers and input positions", () -> {
            var sorter = new TerrainPlanes();
            for (int face=0;face<7;face++) {
                int[] planes = {0,16,5,5,8,2,14};
                int[] order = face==6 ? new int[]{0,1,2,3,4,5,6}
                    : face<3 ? new int[]{1,2,3,0,4,6,5} : new int[]{0,2,3,1,4,5,6};
                int[] segments = new int[14];
                segments[4]=28;
                segments[5]=face;
                byte[] original = new byte[7*80];
                new java.util.Random(face).nextBytes(original);
                var buf = java.nio.ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i=0;i<7;i++) for (int j=0;j<4;j++) {
                    int p=80*i+20*j, shift=face%3*10;
                    int q=(planes[i]+8)*32768+(i==4 && j==3?1:0);
                    buf.putInt(p,(q>>>10)<<shift);
                    buf.putInt(p+4,(q&1023)<<shift);
                }
                var direct = java.nio.ByteBuffer.allocateDirect(original.length).order(buf.order());
                direct.put(0,original);
                segments[4]++;
                check(sorter.order(direct,segments)<0 && direct.equals(buf),"reject malformed");
                segments[4]--;
                check(sorter.order(direct,segments)>=0 && direct.position()==0,"input position");
                for (int i=0;i<7;i++) for (int j=0;j<80;j++)
                    check(direct.get(i*80+j)==original[order[i]*80+j],"quad bytes "+face);
                check(sorter.order(direct,segments)==0,"idempotence");
            }
        });

        t.test("indirect command layout, valid unsigned limits and malformed offsets", () -> {
            var dst=java.nio.ByteBuffer.allocate(40).order(java.nio.ByteOrder.nativeOrder());
            check(TerrainCommands.append(dst,24L,60,-4),"admit");
            check(!TerrainCommands.append(dst,3L,6,0) && !TerrainCommands.append(dst,1L<<34,6,0),"alignment and overflow");
            check(!TerrainCommands.append(dst,-4L,6,0) && !TerrainCommands.append(dst,4L,-6,0),"negative");
            check(TerrainCommands.append(dst,0x3fffffffcL,12,23),"unsigned");
            check(!TerrainCommands.append(dst,0L,0,0),"bounds");
            dst.flip();
            for (int value:new int[]{60,1,6,-4,0,12,1,-1,23,0}) check(dst.getInt()==value,"field");
        });

        t.test("Sodium provides Indium on 26.3 without a second renderer", () -> {
            check(!ShortIndexLayout.external("indium", "sodium"), "verified self-alias");
            check(ShortIndexLayout.external("indium", "indium"), "separate Indium");
            check(ShortIndexLayout.external("indium", "unknown"), "another provider");
            check(ShortIndexLayout.external("indium", null), "missing provider");
            check(ShortIndexLayout.external("iris", "sodium"), "unrelated claim");
        });

        t.test("shared short terrain indices preserve order through 65535 and reject unsafe batches", () -> {
            var buf=java.nio.ByteBuffer.allocate(ShortIndexLayout.BYTES).order(java.nio.ByteOrder.nativeOrder());
            ShortIndexLayout.encode(buf);
            check(buf.position()==0 && buf.remaining()==196608,"whole upload");
            var words=buf.asShortBuffer();
            int[] diagonal={0,1,2,2,3,0};
            for (int q=0;q<16384;q++) for (int j=0;j<6;j++)
                check(Short.toUnsignedInt(words.get(6*q+j))==4*q+diagonal[j],"triangle order");
            check(ShortIndexLayout.allowed(98304,false,false),"exact maximum");
            check(!ShortIndexLayout.allowed(98304,false,true),"fixed sentinel");
            check(ShortIndexLayout.allowed(98298,false,true),"fixed-safe upper bound");
            check(!ShortIndexLayout.allowed(98310,false,false),"overflow");
            check(!ShortIndexLayout.allowed(6,true,false),"programmable sentinel");
            var plan=new ShortIndexLayout();
            plan.put(0,98304,200000,0);
            plan.put(1,6,0,0);
            check(plan.covers(2,98304) && plan.indices()==98310,"maximum per draw");
            check(!plan.covers(1,98304) && !plan.covers(2,6),"host agreement");
            plan.put(0,6,0,1);
            check(!plan.covers(1,6),"nonzero byte offset needs native INT");
            plan.put(0,6,0,0);
            plan.put(2,6,4,0);
            check(!plan.covers(2,6),"slot gap");
            plan.put(0,7,0,0);
            check(!plan.covers(1,7),"incomplete quad");
            plan.put(0,6,-1,0);
            check(!plan.covers(1,6),"unsafe base");
            plan.put(0,6,0,0);
            check(plan.covers(1,6),"valid refill");
            var pending=new ShortIndexLayout.Pending();
            pending.arm(60);
            check(pending.finish(false)==60 && pending.finish(false)==0,"normal return counted once");
            pending.arm(24);
            check(pending.abort() && pending.finish(false)==0 && !pending.abort(),"failed draw never counted");
            pending.arm(18);
            check(pending.finish(true)==0 && pending.finish(false)==0,"interrupted draw excluded");
            pending.arm(-1);
            check(pending.finish(false)==-1 && !pending.abort(),"native fallback only");
        });

        t.test("default policy requires explicit qualification", () -> {
            FeatureConfig c = FeatureConfig.parse("{}", false);
            check(!c.enabled(Feature.builder("a", Tier.SAFE).build()), "unreviewed SAFE stays off");
            for (Feature feature : Features.ALL) {
                check(c.enabled(feature) == FeatureConfig.losslessDefault(feature), "fresh defaults: " + feature.id);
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

        t.test("promoted lossless flags default on and remain opt-out; opt-in beta flags default off", () -> {
            ExperimentalFlags.loadFromConfig(FeatureConfig.parse("{}", false).experimental());
            check(ExperimentalFlags.directionalChunkSend()
                && ExperimentalFlags.smoothLightUpdates() && ExperimentalFlags.fastWorldgen()
                && ExperimentalFlags.emptySectionCollision() && ExperimentalFlags.smoothAutosave()
                && ExperimentalFlags.gpuInstancedItems() && ExperimentalFlags.gpuInstancedModels()
                && ExperimentalFlags.gpuInstancedParticles()
                && ExperimentalFlags.anyPackedParticles() && ExperimentalFlags.directPackedParticleBridge() != TestSupport.FCLIENT
                && ExperimentalFlags.fastEnchantmentIter() && ExperimentalFlags.bulkPaletteWrite(),
                "promoted lossless optimizations default on");
            check(!ExperimentalFlags.sharedChunkLight(),
                "opt-in experimental flags default off");
            // FClient ships these two as opt-in: they change how a singleplayer server schedules work.
            check(ExperimentalFlags.cowLightStorage() != TestSupport.FCLIENT && ExperimentalFlags.parallelWorldgen() != TestSupport.FCLIENT,
                "copy-on-write light and parallel generation");
            ExperimentalFlags.loadFromConfig(java.util.Map.of("cow_light_storage", true, "parallel_worldgen", true));
            check(ExperimentalFlags.cowLightStorage() && ExperimentalFlags.parallelWorldgen(), "both can be asked for");
            FeatureConfig c = FeatureConfig.parse("{\"experimental\":{\"gpu_instanced_items\":false,\"packed_totem_particles\":true,"
                + "\"packed_crit_particles\":false,\"gpu_instanced_particles\":true,\"direct_packed_particle_bridge\":false,\"gpu_instanced_models\":\"yes\","
                + "\"cow_light_storage\":false,\"fast_worldgen\":false}}", false);
            ExperimentalFlags.loadFromConfig(c.experimental());
            check(!ExperimentalFlags.gpuInstancedItems(), "items opt-out");
            check(ExperimentalFlags.gpuInstancedModels(), "junk value keeps promoted default");
            check(!ExperimentalFlags.cowLightStorage() && !ExperimentalFlags.fastWorldgen(), "promoted flags honor explicit false");
            check(ExperimentalFlags.packedTotemParticles() && !ExperimentalFlags.packedCritParticles(), "per-type packed toggles");
            check(!ExperimentalFlags.directPackedParticleBridge(), "bridge individually disabled");
            String saved = c.toJson(java.util.List.of());
            check(saved.contains("\"experimental\"") && saved.contains("\"packed_totem_particles\": true"), "experimental block preserved on save");
            ExperimentalFlags.resetForTests();
            check(ExperimentalFlags.gpuInstancedModels() && ExperimentalFlags.gpuInstancedItems()
                && ExperimentalFlags.cowLightStorage() != TestSupport.FCLIENT, "reset restores defaults");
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
        AquiferRankChecks.register(t);
        t.finish();
    }
}
