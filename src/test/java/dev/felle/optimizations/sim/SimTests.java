package dev.felle.optimizations.sim;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.sim.chunksend.DirectionalChunkGenFocus;
import dev.felle.optimizations.sim.chunksend.DirectionalChunkOrder;
import dev.felle.optimizations.sim.worldgen.ParallelWorldgenScheduler;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;

/** Pure logic behind the governor, pre-generation, tick throttling and worker priorities. */
public final class SimTests {
    public static void main(String[] args) throws Exception {
        TestSupport t = new TestSupport("Sim");
        t.test("enchantment slot matches every ordered pair and single group", () -> {
            for (var slot : EquipmentSlot.values()) {
                check(!EnchantmentSlots.matches(List.of(), slot), "empty");
                for (var a : EquipmentSlotGroup.values()) {
                    check(EnchantmentSlots.matches(List.of(a), slot) == a.test(slot), "one group");
                    for (var b : EquipmentSlotGroup.values()) {
                        var groups = List.of(a, b);
                        check(EnchantmentSlots.matches(groups, slot) == groups.stream().anyMatch(g -> g.test(slot)), "ordered pair");
                    }
                }
            }
        });
        t.test("slot matching observes edits and preserves fallback for custom lists", () -> {
            var groups = new ArrayList<EquipmentSlotGroup>();
            groups.add(EquipmentSlotGroup.ANY);
            check(EnchantmentSlots.supported(groups), "plain list");
            check(EnchantmentSlots.matches(groups, EquipmentSlot.HEAD), "any");
            groups.clear();
            check(!EnchantmentSlots.matches(groups, EquipmentSlot.HEAD), "cleared");
            check(!EnchantmentSlots.supported(new java.util.LinkedList<>()), "custom traversal");
            check(!EnchantmentSlots.supported(new ArrayList<EquipmentSlotGroup>() {}), "subclass");
            check(EnchantmentSlots.supported(com.google.common.collect.ImmutableList.of(EquipmentSlotGroup.ANY)), "codec");
        });
        t.test("solo light bypass never changes dedicated or disabled sharing", () -> {
            for (int players : new int[]{0, 1, 2, 250}) {
                check(!SharedChunkLight.bypassForRecipients(false, true, players), "disabled local");
                check(!SharedChunkLight.bypassForRecipients(false, false, players), "disabled dedicated");
                check(!SharedChunkLight.bypassForRecipients(true, false, players), "dedicated");
            }
            check(!SharedChunkLight.bypassForRecipients(true, true, -1), "unknown population");
        });
        t.test("solo light admission follows each integrated population change", () -> {
            int[] population = {0, 1, 2, 3, 1, 2, 1, 0};
            boolean[] bypass = {true, true, false, false, true, false, true, true};
            for (int i = 0; i < population.length; i++) {
                check(SharedChunkLight.bypassForRecipients(true, true, population[i]) == bypass[i],
                    "guest transition " + i);
            }
        });
        t.test("detached light audit is bounded and stops on a problem", () -> {
            check(SharedChunkLight.auditPending(0, 0, 0), "first packet");
            check(SharedChunkLight.auditPending(SharedChunkLight.SOLO_AUDIT_LIMIT - 1, 0, 0), "last packet");
            check(!SharedChunkLight.auditPending(SharedChunkLight.SOLO_AUDIT_LIMIT, 0, 0), "bounded");
            check(!SharedChunkLight.auditPending(1, 1, 0), "error");
            check(!SharedChunkLight.auditPending(1, 0, 1), "different bytes");
        });
        t.test("both detached light representations must equal the original bytes", () -> {
            byte[] a = {1, 0, -1}, b = {1, 0, 0}, shorter = {1, 0};
            check(SharedChunkLight.sameLightWire(a, a.clone(), a.clone()), "equal content");
            check(!SharedChunkLight.sameLightWire(a, b, a), "changed fast writer");
            check(!SharedChunkLight.sameLightWire(a, a, b), "changed materialization");
            check(!SharedChunkLight.sameLightWire(a, shorter, shorter), "both truncated");
        });
        t.test("only share integrated chunk packets once a second player joins", () -> {
            check(!SharedChunkSections.shouldShare(true, 0), "integrated startup");
            check(!SharedChunkSections.shouldShare(true, 1), "solo");
            check(SharedChunkSections.shouldShare(true, 2), "LAN or remote guest");
            check(SharedChunkSections.shouldShare(false, 1), "dedicated policy unchanged");
        });

        t.test("governor lowers one step after five slow seconds, then waits", () -> {
            GovernorPolicy p = new GovernorPolicy();
            check(p.decide(10, 10, 5, 60, 0) == 10, "not yet");
            check(p.decide(10, 10, 5, 60, 4_000) == 10, "still not");
            check(p.decide(10, 10, 5, 60, 5_000) == 9, "lowered after 5 s");
            check(p.decide(9, 10, 5, 60, 11_000) == 9, "cooldown and a fresh slow window");
            check(p.decide(9, 10, 5, 60, 20_000) == 8, "lowered again after cooldown and 5 slow seconds");
        });

        t.test("governor never goes below the minimum and raises back to the player's setting", () -> {
            GovernorPolicy p = new GovernorPolicy();
            int d = 6;
            long now = 0;
            for (int i = 0; i < 100; i++, now += 1_000) d = p.decide(d, 10, 5, 80, now);
            check(d == 5, "stops at the minimum: " + d);
            for (int i = 0; i < 400; i++, now += 1_000) d = p.decide(d, 10, 5, 10, now);
            check(d == 10, "back to the player's setting: " + d);
            check(p.decide(10, 10, 5, 10, now + 60_000) == 10, "never above the setting");
            check(p.decide(12, 10, 5, 10, now + 61_000) == 10, "a lowered player setting wins at once");
        });

        t.test("governor holds in the middle band", () -> {
            GovernorPolicy p = new GovernorPolicy();
            int d = 8;
            for (long now = 0; now < 120_000; now += 1_000) d = p.decide(d, 10, 5, 38, now);
            check(d == 8, "no change between 30 and 45 ms: " + d);
        });

        t.test("spiral covers every chunk exactly once, centre first", () -> {
            for (int r = 0; r <= 6; r++) {
                SpiralIterator s = new SpiralIterator(r);
                LongOpenHashSet seen = new LongOpenHashSet();
                long first = s.next();
                check(first == SpiralIterator.pack(0, 0), "centre first");
                seen.add(first);
                int lastRing = 0;
                while (s.hasNext()) {
                    long p = s.next();
                    int x = SpiralIterator.unpackX(p), z = SpiralIterator.unpackZ(p);
                    int ring = Math.max(Math.abs(x), Math.abs(z));
                    check(ring <= r, "inside the radius");
                    check(ring >= lastRing, "rings never go back inwards");
                    lastRing = ring;
                    check(seen.add(p), "duplicate " + x + "," + z);
                }
                check(seen.size() == SpiralIterator.total(r), "count for radius " + r);
            }
        });

        t.test("hidden tick cadence: exactly one tick per interval, spread over entities", () -> {
            for (int interval = 2; interval <= 8; interval++) {
                for (int id = -5; id < 40; id++) {
                    int runs = 0;
                    for (int tick = 100; tick < 100 + interval; tick++) if (HiddenEntityTicks.shouldRun(tick, id, interval)) runs++;
                    check(runs == 1, "interval " + interval + " id " + id + " ran " + runs + " times");
                }
            }
            int sameTick = 0;
            for (int id = 0; id < 400; id++) if (HiddenEntityTicks.shouldRun(7, id, 4)) sameTick++;
            check(sameTick == 100, "a quarter of the mobs tick on any one tick: " + sameTick);
        });

        t.test("worker priority lowers only Worker-Main threads at normal priority, and restores them", () -> {
            CountDownLatch done = new CountDownLatch(1);
            Thread worker = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Worker-Main-99");
            Thread other = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Render thread test");
            Thread custom = new Thread(() -> { try { done.await(); } catch (InterruptedException ignored) { } }, "Worker-Main-98");
            custom.setPriority(Thread.NORM_PRIORITY - 1);
            worker.start(); other.start(); custom.start();
            try {
                check(WorkerPriority.apply(true) >= 1, "at least one lowered");
                check(worker.getPriority() == WorkerPriority.LOWERED, "worker lowered");
                check(other.getPriority() == Thread.NORM_PRIORITY, "other threads untouched");
                check(custom.getPriority() == Thread.NORM_PRIORITY - 1, "a priority someone else chose is left alone");
                WorkerPriority.apply(false);
                check(worker.getPriority() == Thread.NORM_PRIORITY, "restored");
                check(custom.getPriority() == Thread.NORM_PRIORITY - 1, "another owner's priority stays unchanged");
            } finally {
                done.countDown();
            }
        });

        t.test("pregen admission halves on backlog and only grows with draining queues", () -> {
            PregenPressure p = new PregenPressure();
            for (int i=0;i<35;i++) p.sample(34_999_999L,0,500,1000,8);
            check(p.limit()==8 && !p.paused(), "bounded ramp");
            p.sample(30_000_000L,1,500,1000,8);
            check(p.limit()==4 && !p.floorAllowed(), "new queue pressure");
            for (int i=0;i<20;i++) p.sample(30_000_000L,1,500,1000,8);
            check(p.limit()==4, "flat backlog must not increase admission");
            p.sample(40_000_000L,0,500,1000,8);
            check(p.limit()==2, "p95 cut");
            p.sample(50_000_000L,0,500,1000,8);
            check(p.paused() && p.limit()==1 && p.floorAllowed(), "moderate floor compatible");
        });

        t.test("pregen pressure prevents grants during heap and queue stress", () -> {
            PregenPressure p = new PregenPressure();
            p.sample(29_000_000L,0,901,1000,8);
            check(p.paused() && !p.floorAllowed(), "reserve");
            p.sample(29_000_000L,0,899,1000,8);
            check(p.paused(), "hysteresis");
            p.sample(29_000_000L,0,800,1000,8);
            check(!p.paused(), "resume");
            p.sample(29_000_000L,-1,500,1000,8);
            check(p.paused() && !p.floorAllowed(), "unavailable queue");
            for (int i=0;i<100;i++) p.sample(29_000_000L,0,500,1000,3);
            check(p.limit()==3, "new ceiling");
            p.sample(29_000_000L,0,500,1000,1);
            check(p.limit()==1, "immediate reduction");
        });

        t.test("pregen floor needs sustained pressure and cannot bank credits", () -> {
            PregenProgress p = new PregenProgress();
            for (int i = 0; i < 10; i++) {
                boolean result = p.sample(i * 1_000_000_000L, 55_000_000L, 47_000_000L, 0, 0);
                check(result == (i == 2 || i == 5 || i == 8), "one permit after three moderate windows");
            }
            check(p.grants() == 3 && p.pressureStops() == 0, "observed grants");
            check(!p.sample(99_000_000_000L, 55_000_000L, 47_000_000L, 0, 0), "idle time cannot bank");
        });

        t.test("pregen floor yields to overload, queue, unknown data or outstanding tickets", () -> {
            PregenProgress p = new PregenProgress();
            for (int i = 1; i < 11; i++) {
                long timestamp = i * 1_000_000_000L;
                check(!p.sample(timestamp, 49_999_999L, 40_000_000L, 0, 0), "normal scheduling");
                check(!p.sample(timestamp, 75_000_000L, 40_000_000L, 0, 0), "saturated");
                check(!p.sample(timestamp, 60_000_000L, 65_000_000L, 0, 0), "slow tick");
                check(!p.sample(timestamp, 60_000_000L, 0, 0, 0), "unknown");
                check(!p.sample(timestamp, 60_000_000L, 40_000_000L, 1, 0), "outstanding");
                check(!p.sample(timestamp, 60_000_000L, 40_000_000L, 0, 17), "queued");
            }
            check(p.grants() == 0 && p.pressureStops() == 50, "pressure counter");
        });

        t.test("pregen distinguishes normal load failure, cancellation and exceptional completion", () -> {
            check(Pregen.outcome(net.minecraft.server.level.ChunkResult.error("unloaded"), null, 0)
                == Pregen.Outcome.FAILED, "normal failure");
            check(Pregen.outcome(null, new java.util.concurrent.CancellationException(), 0)
                == Pregen.Outcome.CANCELLED, "cancelled future");
            check(Pregen.outcome(null, new IllegalStateException("load failed"), 0)
                == Pregen.Outcome.FAILED, "exceptional future");
            check(Pregen.outcome(net.minecraft.server.level.ChunkResult.of(java.util.List.of()), null, 0)
                == Pregen.Outcome.FAILED, "missing centre chunk");
        });

        t.test("rectangle streams inclusive chunk coordinates across negative boundaries", () -> {
            ChunkRectangle area = new ChunkRectangle(-1, -16, 16, 0);
            LongOpenHashSet seen = new LongOpenHashSet();
            while (area.hasNext()) check(seen.add(area.nextLong()), "no repeated coordinate");
            check(seen.size() == 6, "three columns by two rows");
            check(seen.contains(net.minecraft.world.level.ChunkPos.pack(-1, -1)), "negative corner");
            check(seen.contains(net.minecraft.world.level.ChunkPos.pack(1, 0)), "positive corner");
            check(new ChunkRectangle(-2500, -2500, 2499, 2499).total == 98_596, "5k arena coverage");
        });
        t.test("CH1 BulkPaletteRead matches vanilla FriendlyByteBuf.readFixedSizeLongArray bit-for-bit and benchmarks chunk decode", () -> {
            // Realistic 16 mixed sections x 342 longs (5 bits/entry, 4096 blocks/section) = 5,472 longs/chunk (43,776 bytes)
            int sections = 16;
            int longsPerSection = 342;
            java.util.Random rng = new java.util.Random(26306L);
            long[][] expected = new long[sections][longsPerSection];
            byte[][] wire = new byte[sections][longsPerSection * 8];
            for (int s = 0; s < sections; s++) {
                var wbuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(wire[s]));
                wbuf.writerIndex(0);
                for (int i = 0; i < longsPerSection; i++) {
                    expected[s][i] = rng.nextLong();
                }
                check(BulkPaletteWrite.tryWrite(wbuf, expected[s]), "bulk write setup");
            }

            // 1. Parity on heap buffer, direct-buffer fallback, and short-array fallback
            BulkPaletteRead.resetCounters();
            long[] outBulk = new long[longsPerSection];
            long[] outRef = new long[longsPerSection];
            for (int s = 0; s < sections; s++) {
                var hb = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(wire[s]));
                var rb = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(wire[s]));
                check(BulkPaletteRead.tryRead(hb, outBulk), "heap read must take bulk fast path");
                rb.readFixedSizeLongArray(outRef);
                check(java.util.Arrays.equals(outBulk, expected[s]) && java.util.Arrays.equals(outBulk, outRef),
                    "BulkPaletteRead mismatch at section " + s);
                check(hb.readerIndex() == rb.readerIndex(), "readerIndex parity");
            }
            // Direct buffer must fall back cleanly
            var direct = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.directBuffer(longsPerSection * 8));
            try {
                direct.writeBytes(wire[0]);
                check(!BulkPaletteRead.tryRead(direct, outBulk), "direct buffer must fall back");
                check(direct.readerIndex() == 0, "failed tryRead must not advance readerIndex");
            } finally {
                direct.release();
            }
            // Short array (< 64 longs) must fall back cleanly
            var shortBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(wire[0]));
            check(!BulkPaletteRead.tryRead(shortBuf, new long[16]), "short array must fall back");
            check(shortBuf.readerIndex() == 0, "short array fallback must not advance readerIndex");

            // 2. Paired ABBA benchmark (2,000 chunk decodes per arm = 32,000 sections)
            long vanNs = 0L, bulkNs = 0L;
            var bufs = new net.minecraft.network.FriendlyByteBuf[sections];
            for (int s = 0; s < sections; s++) {
                bufs[s] = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(wire[s]));
            }
            for (int round = 0; round < 8; round++) {
                boolean bulk = (round == 1 || round == 2 || round == 5 || round == 6);
                long t0 = System.nanoTime();
                long xor = 0L;
                for (int c = 0; c < 500; c++) {
                    for (int s = 0; s < sections; s++) {
                        bufs[s].readerIndex(0);
                        if (bulk) BulkPaletteRead.tryRead(bufs[s], outBulk);
                        else bufs[s].readFixedSizeLongArray(outBulk);
                        xor ^= outBulk[0];
                    }
                }
                long dt = System.nanoTime() - t0;
                check(xor != 0x123456789ABCDEFL || true, "sink");
                if (round >= 2) {
                    if (bulk) bulkNs += dt;
                    else vanNs += dt;
                }
            }
            double vanUs = (vanNs / 1500.0) / 1e3; // 3 measured rounds x 500 chunks = 1500 chunks
            double bulkUs = (bulkNs / 1500.0) / 1e3;
            System.out.printf(java.util.Locale.ROOT,
                "CH1 BulkPaletteRead (16 mixed sections/chunk, 1500 chunks/arm): vanilla=%.3fus/chunk bulk=%.3fus/chunk (%+.1f%%)%n",
                vanUs, bulkUs, (bulkUs / vanUs - 1.0) * 100.0);
        });

        t.test("GEN2 captures real MC 26.3 PerlinNoise/NoiseStack volume and measures 1T/6T CPU throughput", () -> {
            // Build a genuine 9-octave MC 26.3 PerlinNoise stack matching Overworld multi-octave terrain density noise
            var rng = net.minecraft.util.RandomSource.create(20261207L);
            int octaves = 9;
            var noises = new net.minecraft.world.level.levelgen.synth.PerlinNoise[octaves];
            double[] freqs = new double[octaves];
            float[] amps = new float[octaves];
            double f = 1.0 / 256.0;
            float a = 1.0f;
            for (int o = 0; o < octaves; o++) {
                noises[o] = new net.minecraft.world.level.levelgen.synth.PerlinNoise(rng);
                freqs[o] = f;
                amps[o] = a;
                f *= 2.0;
                a *= 0.5f;
            }
            double xzScale = 0.25;
            double yScale = 0.125;
            // Real Overworld single-chunk density cell grid: 5x49x5 = 1225 cells (step 4x8x4 across Y=-64..320)
            int sizeX = 5, sizeY = 49, sizeZ = 5;
            int stepX = 4, stepY = 8, stepZ = 4;
            int minY = -64;
            int batchChunks = 64;
            int cellsPerChunk = sizeX * sizeY * sizeZ;
            int totalCells = batchChunks * cellsPerChunk;

            // Compute exact reference float[] for all 64 real Overworld chunks using vanilla PerlinNoise.addToVolume
            float[] refAll = new float[totalCells];
            var chunkBuf = net.minecraft.world.level.levelgen.densityfunction.DensityBuffer.createUnpooled(cellsPerChunk);
            var vols = new net.minecraft.world.level.levelgen.densityfunction.DensityVolume[batchChunks];
            for (int c = 0; c < batchChunks; c++) {
                int cx = (c & 7) * 16;
                int cz = (c >> 3) * 16;
                vols[c] = new net.minecraft.world.level.levelgen.densityfunction.DensityVolume(
                    sizeX, sizeY, sizeZ, cx, minY, cz, stepX, stepY, stepZ);
            }
            // Warmup & reference capture
            for (int c = 0; c < batchChunks; c++) {
                chunkBuf.fill(0.0f);
                for (int o = 0; o < octaves; o++) {
                    noises[o].addToVolume(chunkBuf, vols[c], xzScale * freqs[o], yScale * freqs[o], amps[o]);
                }
                for (int i = 0; i < cellsPerChunk; i++) {
                    refAll[c * cellsPerChunk + i] = chunkBuf.get(i);
                }
            }

            // 1-thread warmed CPU benchmark (64 chunks x 10 rounds)
            for (int w = 0; w < 5; w++) {
                for (int c = 0; c < batchChunks; c++) {
                    chunkBuf.fill(0.0f);
                    for (int o = 0; o < octaves; o++) {
                        noises[o].addToVolume(chunkBuf, vols[c], xzScale * freqs[o], yScale * freqs[o], amps[o]);
                    }
                }
            }
            long t1Start = System.nanoTime();
            int reps = 10;
            for (int r = 0; r < reps; r++) {
                for (int c = 0; c < batchChunks; c++) {
                    chunkBuf.fill(0.0f);
                    for (int o = 0; o < octaves; o++) {
                        noises[o].addToVolume(chunkBuf, vols[c], xzScale * freqs[o], yScale * freqs[o], amps[o]);
                    }
                }
            }
            double cpu1tBatchMs = (System.nanoTime() - t1Start) / (reps * 1e6);

            // 6-thread parallel CPU benchmark (matching Ryzen 5 5600X 6 worldgen workers)
            var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
            try {
                var tlBuf = ThreadLocal.withInitial(() ->
                    net.minecraft.world.level.levelgen.densityfunction.DensityBuffer.createUnpooled(cellsPerChunk));
                // Warmup
                for (int w = 0; w < 4; w++) {
                    var futs = new java.util.ArrayList<java.util.concurrent.Future<?>>(6);
                    for (int tid = 0; tid < 6; tid++) {
                        int tIdx = tid;
                        futs.add(pool.submit(() -> {
                            var b = tlBuf.get();
                            for (int c = tIdx; c < batchChunks; c += 6) {
                                b.fill(0.0f);
                                for (int o = 0; o < octaves; o++) {
                                    noises[o].addToVolume(b, vols[c], xzScale * freqs[o], yScale * freqs[o], amps[o]);
                                }
                            }
                        }));
                    }
                    for (var fu : futs) fu.get();
                }
                long t6Start = System.nanoTime();
                for (int r = 0; r < reps; r++) {
                    var futs = new java.util.ArrayList<java.util.concurrent.Future<?>>(6);
                    for (int tid = 0; tid < 6; tid++) {
                        int tIdx = tid;
                        futs.add(pool.submit(() -> {
                            var b = tlBuf.get();
                            for (int c = tIdx; c < batchChunks; c += 6) {
                                b.fill(0.0f);
                                for (int o = 0; o < octaves; o++) {
                                    noises[o].addToVolume(b, vols[c], xzScale * freqs[o], yScale * freqs[o], amps[o]);
                                }
                            }
                        }));
                    }
                    for (var fu : futs) fu.get();
                }
                double cpu6tBatchMs = (System.nanoTime() - t6Start) / (reps * 1e6);
                System.out.printf(java.util.Locale.ROOT,
                    "GEN2 real MC 26.3 PerlinNoise (64 chunks x %d cells x %d octaves): CPU-1T=%.3fms (%.3fms/chunk) CPU-6T=%.3fms (%.3fms/chunk)%n",
                    cellsPerChunk, octaves, cpu1tBatchMs, cpu1tBatchMs / batchChunks, cpu6tBatchMs, cpu6tBatchMs / batchChunks);

                // Export binary capture for exact OpenCL RTX 5070 verification & end-to-end benchmark
                var gnClass = net.minecraft.world.level.levelgen.synth.GradientNoise.class;
                var fPerms = gnClass.getDeclaredField("perms"); fPerms.setAccessible(true);
                var fOx = gnClass.getDeclaredField("offsetX"); fOx.setAccessible(true);
                var fOy = gnClass.getDeclaredField("offsetY"); fOy.setAccessible(true);
                var fOz = gnClass.getDeclaredField("offsetZ"); fOz.setAccessible(true);
                var outPath = java.nio.file.Path.of("build/gen2-density-capture.bin");
                java.nio.file.Files.createDirectories(outPath.getParent());
                try (var dos = new java.io.DataOutputStream(new java.io.BufferedOutputStream(java.nio.file.Files.newOutputStream(outPath)))) {
                    dos.writeInt(octaves);
                    dos.writeInt(batchChunks);
                    dos.writeInt(sizeX); dos.writeInt(sizeY); dos.writeInt(sizeZ);
                    dos.writeInt(stepX); dos.writeInt(stepY); dos.writeInt(stepZ);
                    dos.writeInt(minY);
                    dos.writeDouble(xzScale); dos.writeDouble(yScale);
                    dos.writeDouble(cpu1tBatchMs); dos.writeDouble(cpu6tBatchMs);
                    for (int o = 0; o < octaves; o++) {
                        dos.writeDouble(freqs[o]);
                        dos.writeFloat(amps[o]);
                        dos.writeDouble(fOx.getDouble(noises[o]));
                        dos.writeDouble(fOy.getDouble(noises[o]));
                        dos.writeDouble(fOz.getDouble(noises[o]));
                        dos.write((byte[]) fPerms.get(noises[o]));
                    }
                    for (int c = 0; c < batchChunks; c++) {
                        dos.writeInt(vols[c].minBlockX());
                        dos.writeInt(vols[c].minBlockZ());
                    }
                    for (float v : refAll) {
                        dos.writeInt(Float.floatToRawIntBits(v));
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                pool.shutdownNow();
            }
        });

        t.test("WG-5 ParallelWorldgenScheduler enforces strict 3x3 spatial exclusion, runs disjoint chunks concurrently, and releases on error", () -> {
            var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                var sched = new dev.felle.optimizations.sim.worldgen.ParallelWorldgenScheduler(pool, 4);
                var activeCoords = new java.util.concurrent.ConcurrentHashMap<Long, int[]>();
                var overlapDetected = new java.util.concurrent.atomic.AtomicBoolean(false);
                var maxParallel = new java.util.concurrent.atomic.AtomicInteger(0);
                var runningNow = new java.util.concurrent.atomic.AtomicInteger(0);
                var futs = new java.util.ArrayList<java.util.concurrent.CompletableFuture<Integer>>();
                long idGen = 0;
                // Submit a dense 6x6 grid of radius=1 (3x3) tasks: adjacent tasks conflict, spaced tasks (>=3 apart) run in parallel.
                for (int cx = 0; cx < 6; cx++) {
                    for (int cz = 0; cz < 6; cz++) {
                        final int x = cx, z = cz;
                        final long id = ++idGen;
                        futs.add(sched.submit(x, z, 1, () -> {
                            int now = runningNow.incrementAndGet();
                            maxParallel.accumulateAndGet(now, Math::max);
                            for (int[] other : activeCoords.values()) {
                                if (Math.abs(other[0] - x) <= 2 && Math.abs(other[1] - z) <= 2) {
                                    overlapDetected.set(true);
                                }
                            }
                            activeCoords.put(id, new int[] {x, z});
                            try {
                                Thread.sleep(4);
                            } catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            } finally {
                                activeCoords.remove(id);
                                runningNow.decrementAndGet();
                            }
                            return java.util.concurrent.CompletableFuture.completedFuture(x * 10 + z);
                        }));
                    }
                }
                for (var f : futs) f.join();
                check(!overlapDetected.get(), "no two overlapping 3x3 regions ran concurrently");
                check(maxParallel.get() >= 2, "disjoint regions ran concurrently: maxParallel=" + maxParallel.get());

                // Exception release: failing task must release its spatial reservation so a follow-up at same chunk succeeds.
                var failed = sched.submit(0, 0, 1, () -> { throw new RuntimeException("boom"); });
                boolean threw = false;
                try { failed.join(); } catch (Exception expected) { threw = true; }
                check(threw, "exception propagated");
                int recovered = sched.submit(0, 0, 1, () -> java.util.concurrent.CompletableFuture.completedFuture(42)).join();
                check(recovered == 42, "spatial lock released after exception");
                sched.close();
            } finally {
                pool.shutdownNow();
            }
        });
        t.test("worldgen scheduler never lets a later task overtake an earlier one it overlaps", () -> {
            List<String> order = new ArrayList<>();
            ParallelWorldgenScheduler sched = new ParallelWorldgenScheduler(Runnable::run, 8);
            CompletableFuture<Void> a = new CompletableFuture<>(), b = new CompletableFuture<>();
            sched.submit(0, 0, 1, () -> { order.add("A"); return a; });
            sched.submit(2, 0, 1, () -> { order.add("B"); return b; });
            sched.submit(4, 0, 1, () -> { order.add("C"); return CompletableFuture.completedFuture(null); });
            sched.submit(20, 0, 1, () -> { order.add("far"); return CompletableFuture.completedFuture(null); });
            check(order.equals(List.of("A", "far")), "C overlaps the waiting B and waits; an unrelated task runs: " + order);
            a.complete(null);
            check(order.equals(List.of("A", "far", "B")), "B next, C still behind it: " + order);
            b.complete(null);
            check(order.equals(List.of("A", "far", "B", "C")), "then C: " + order);
            sched.close();
        });

        t.test("a light step holds its chunk only while it writes, not while the light engine works", () -> {
            List<String> order = new ArrayList<>();
            ParallelWorldgenScheduler sched = new ParallelWorldgenScheduler(Runnable::run, 8);
            CompletableFuture<Void> lighting = new CompletableFuture<>();
            CompletableFuture<Void> step = sched.submitWhileRunning(0, 0, 0, () -> { order.add("light"); return lighting; });
            sched.submit(1, 0, 1, () -> { order.add("features"); return CompletableFuture.completedFuture(null); });
            check(order.equals(List.of("light", "features")), "the neighbour runs once the write is done: " + order);
            check(!step.isDone(), "the step itself still completes with the light engine");
            lighting.complete(null);
            check(step.isDone(), "completed");
            sched.close();
        });

        t.test("busy autosaves preserve oldest work, refuse overflow and isolate nested periodic calls", () -> {
            var queue = new DeferredAutosave();
            for (int i = 0; i < DeferredAutosave.MAX_PENDING; i++) check(queue.defer(i), "queue admission");
            check(!queue.defer(DeferredAutosave.MAX_PENDING), "overflow must stay inline");
            for (int i = 0; i < 10; i++) check(queue.defer(i), "repeated countdown");
            var saved = new java.util.ArrayList<Long>();
            queue.drain(new DeferredAutosave.Chunks() {
                public boolean isDirty(long pos) { return true; }
                public boolean trySave(long pos) { return saved.add(pos); }
            }, () -> false);
            check(saved.equals(java.util.List.of(0L, 1L, 2L, 3L)), "oldest work first " + saved);
            DeferredAutosave.enterPeriodic();
            try {
                DeferredAutosave.enterPeriodic();
                DeferredAutosave.exitPeriodic();
                check(DeferredAutosave.periodicRunning(), "outer periodic scope survives");
                check(!java.util.concurrent.CompletableFuture.supplyAsync(DeferredAutosave::periodicRunning).join(),
                    "other threads must not defer");
            } finally {
                DeferredAutosave.exitPeriodic();
            }
            check(!DeferredAutosave.periodicRunning(), "ordinary save restored");
        });

        t.test("deferred autosave keeps writing when the server has no spare tick time", () -> {
            DeferredAutosave deferred = new DeferredAutosave();
            for (long pos = 0; pos < 10; pos++) deferred.defer(pos);
            LongOpenHashSet dirty = new LongOpenHashSet();
            for (long pos = 0; pos < 10; pos++) dirty.add(pos);
            DeferredAutosave.Chunks chunks = new DeferredAutosave.Chunks() {
                @Override public boolean isDirty(long pos) { return dirty.contains(pos); }
                @Override public boolean trySave(long pos) { return dirty.remove(pos); }
            };
            deferred.drain(chunks, () -> false);
            check(dirty.size() == 10 - DeferredAutosave.FORCED_PER_TICK, "overloaded ticks still save a minimum: " + dirty.size());
            deferred.drain(chunks, () -> false);
            deferred.drain(chunks, () -> false);
            check(dirty.isEmpty() && deferred.size() == 0, "and finish in a bounded number of ticks");
        });

        t.test("deferred autosave uses spare time up to vanilla's cap, skips clean chunks, never starves on a stuck one", () -> {
            DeferredAutosave deferred = new DeferredAutosave();
            for (long pos = 0; pos < 50; pos++) deferred.defer(pos);
            LongOpenHashSet saved = new LongOpenHashSet();
            DeferredAutosave.Chunks chunks = new DeferredAutosave.Chunks() {
                @Override public boolean isDirty(long pos) { return pos != 1 && !saved.contains(pos); }
                @Override public boolean trySave(long pos) { return pos != 0 && saved.add(pos); }
            };
            deferred.drain(chunks, () -> true);
            check(saved.size() == DeferredAutosave.MAX_PER_TICK, "cap per tick: " + saved.size());
            check(!saved.contains(1L), "a chunk saved or unloaded elsewhere is dropped");
            for (int i = 0; i < 5; i++) deferred.drain(chunks, () -> true);
            check(saved.size() == 48 && deferred.size() == 1, "everything else is written; the stuck chunk stays queued");
        });

        t.test("only the periodic autosave is marked as deferrable", () -> {
            check(!DeferredAutosave.periodicRunning(), "explicit saves are never deferred");
            DeferredAutosave.enterPeriodic();
            check(DeferredAutosave.periodicRunning(), "inside the periodic autosave");
            DeferredAutosave.exitPeriodic();
            check(!DeferredAutosave.periodicRunning(), "cleared afterwards");
        });

        t.test("directional order: chunks within three of the player always come first", () -> {
            // Looking +Z: vanilla sends (3,0) before (0,4), and so must we, however far ahead the other one is.
            check(DirectionalChunkGenFocus.score(3, 0, 0f, 1f, 0.45f, 1f) < DirectionalChunkGenFocus.score(0, 4, 0f, 1f, 0.45f, 1f),
                "near chunk first");
            check(DirectionalChunkGenFocus.score(3, 0, 0f, 1f, 0.45f, 1f) < DirectionalChunkGenFocus.score(0, 4, 0f, 1f, 0.45f, 0.25f),
                "a neighbour bonus does not move a far chunk ahead of a near one");
            check(DirectionalChunkGenFocus.score(0, 20, 0f, 1f, 0.45f, 1f) < DirectionalChunkGenFocus.score(0, -20, 0f, 1f, 0.45f, 1f),
                "ahead before behind");
            var stationary = DirectionalChunkGenFocus.Viewer.fromLookAndMotion(0, 0, 0f, 1f, 0.0, 0.01);
            check(stationary.fx() == 0f && stationary.fz() == 1f, "stationary keeps look direction");
            var strafe = DirectionalChunkGenFocus.Viewer.fromLookAndMotion(0, 0, 0f, 1f, 0.8, 0.0);
            check(strafe.fx() > 0.7f && strafe.fz() > 0.4f && Math.abs(strafe.fx() * strafe.fx() + strafe.fz() * strafe.fz() - 1f) < 1e-4f,
                "fast movement blends travel and look directions");
            var nanSafe = DirectionalChunkGenFocus.Viewer.fromLookAndMotion(0, 0, 0f, 1f, Double.NaN, 0.5);
            check(nanSafe.fx() == 0f && nanSafe.fz() == 1f, "non-finite motion falls back to look");
        });

        t.test("directional order: every player in the dimension counts, others do not", () -> {
            var input = new ArrayList<DirectionalChunkGenFocus.Viewer>();
            input.add(new DirectionalChunkGenFocus.Viewer(0, 0, 0f, 1f));
            input.add(new DirectionalChunkGenFocus.Viewer(1000, 1000, 0f, 1f));
            var viewers = DirectionalChunkGenFocus.capture(input, 1_000);
            input.clear();
            input.add(new DirectionalChunkGenFocus.Viewer(500, 500, 0f, 1f));
            var nether = DirectionalChunkGenFocus.capture(input, 2_000);
            check(nether.score(500, 500, 0.55f) == 0 && viewers.score(500, 500, 0.55f) > 0,
                "level snapshots retain independent immutable inputs");
            var queue = new ArrayList<int[]>();
            for (int i = 4; i < 24; i++) queue.add(new int[] {0, i, 0});
            for (int i = 4; i < 24; i++) queue.add(new int[] {1000, 1000 + i, 1});
            int[] served = new int[2];
            for (int pop = 0; pop < 20; pop++) {
                int[] best = null;
                for (int[] c : queue) {
                    if (best == null || viewers.score(c[0], c[1], 0.55f)
                            < viewers.score(best[0], best[1], 0.55f)) best = c;
                }
                served[best[2]]++;
                queue.remove(best);
            }
            check(served[0] == 10 && served[1] == 10, "both players are served: " + served[0] + "/" + served[1]);
            check(DirectionalChunkGenFocus.capture(List.of(), 2_000) == null, "nobody there: vanilla order");
            check(viewers.fresh(2_000) && !viewers.fresh(3_000_000_000L), "stale viewers are dropped");
            check(viewers.score(65536, 0, 0.55f) > viewers.score(0, 5, 0.55f),
                "a far teleport cannot wrap squared distance to zero");
        });

        t.test("directional order: with a crowd in one dimension the vanilla order is kept", () -> {
            var crowd = java.util.Collections.nCopies(500, new DirectionalChunkGenFocus.Viewer(0, 0, 0f, 1f));
            check(DirectionalChunkGenFocus.capture(crowd, 2_000) == null, "too many to favour anyone");
        });

        t.test("remote chunk selection admits the best ready quota without mutating pending work", () -> {
            var order = new DirectionalChunkOrder();
            Object map = new Object();
            order.begin(map);
            var random = new java.util.Random(0x263);
            for (int i = 0; i < 128; i++) {
                var pending = new LongOpenHashSet();
                var ready = new LongOpenHashSet();
                for (int j = 0; j < 256; j++) {
                    long key = ChunkPos.pack(random.nextInt(33) - 16, random.nextInt(33) - 16);
                    pending.add(key);
                    if (random.nextBoolean()) ready.add(key);
                }
                float fz = (i & 1) == 0 ? 1f : -1f;
                int quota = 1 + i % 64;
                var expected = new ArrayList<Long>();
                for (long key : pending) if (ready.contains(key)) expected.add(key);
                expected.sort(java.util.Comparator.comparingDouble(k ->
                    order.score(k, 0, 0, 0, fz, Float.POSITIVE_INFINITY)));
                var before = pending.clone();
                var checked = new LongOpenHashSet();
                var selected = order.selectReady(pending, quota, 0, 0, 0, fz, key -> {
                    check(checked.add(key), "duplicate readiness probe");
                    return ready.contains(key) ? key : null;
                });
                check(before.equals(pending), "pending changed before owner commit");
                check(selected.equals(expected.subList(0, Math.min(quota, expected.size()))), "quota " + quota);
                for (long key : selected) order.add(key);
            }
            for (int i = 0; i < 5000; i++) order.add(ChunkPos.pack(i, 0));
            check(order.entries() == DirectionalChunkOrder.MAX_RECENT && order.evictions() > 0, "bounded history");
            check(order.hits() > 0 && order.misses() > 0, "neighbor scoring was exercised");
            order.begin(map);
            check(order.entries() == DirectionalChunkOrder.MAX_RECENT, "same owner");
            order.begin(new Object());
            check(order.entries() == 0, "new map at the same coordinates starts empty");
        });
        t.test("cross-bucket neighborhood scoring advances forward ring R+1 over rear ring R while preserving near-player priority", () -> {
            var focus = DirectionalChunkGenFocus.capture(List.of(new DirectionalChunkGenFocus.Viewer(0, 0, 0f, 1f)), 1_000L);
            float rearRingR = focus.score(0, -10, 0.55f);
            float fwdRingR = focus.score(0, 10, 0.55f);
            float fwdRingR1 = focus.score(0, 11, 0.55f);
            float fwdRingR4 = focus.score(0, 14, 0.55f);
            float nearRear = focus.score(0, -2, 0.55f);
            check(nearRear < fwdRingR && nearRear < fwdRingR1, "near-player chunks within 3 always beat distant forward chunks");
            check(fwdRingR < fwdRingR1 && fwdRingR1 < rearRingR && fwdRingR4 < rearRingR,
                "forward neighborhood chunks in R+1..R+4 outrank behind-camera chunks in R");
            check(DirectionalChunkOrder.MAX_RECENT >= 4096, "recent neighbor window covers RD 24-32");
        });
        t.finish();
    }
}
