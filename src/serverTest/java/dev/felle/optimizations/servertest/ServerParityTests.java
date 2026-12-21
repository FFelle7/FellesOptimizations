package dev.felle.optimizations.servertest;

import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.diag.ServerChunkTrace;
import dev.felle.optimizations.mixin.server.sharedsections.LevelChunkSectionCountsAccessor;
import dev.felle.optimizations.sim.BulkPaletteWrite;
import dev.felle.optimizations.sim.EmptySectionCollision;
import dev.felle.optimizations.sim.Pregen;
import dev.felle.optimizations.sim.SharedChunkLight;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import dev.felle.optimizations.sim.NoShrinkLongArrayFIFOQueue;
import dev.felle.optimizations.servertest.mixin.LightEngineAudit;
import dev.felle.optimizations.servertest.mixin.LevelLightAudit;
import dev.felle.optimizations.sim.SharedChunkSections;
import dev.felle.optimizations.sim.WireCachedLightData;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.visitors.CollectToTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.util.BitStorage;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class ServerParityTests {
    private static final int IDLE_BENCH_ROUNDS = 64;

    // The headless GameTest server sprints ticks while the chunk workers run in wall-clock time.
    @GameTest(maxTicks = 15_000)
    public void pregenStopRestartAndFlush(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var chunks = level.getChunkSource();
        var storage = chunks.getDataStorage().get(TicketStorage.TYPE);
        var origin = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
        var center = new ChunkPos(origin.x() + 16, origin.z() + 16);
        var unrelatedTicket = new TicketType(0, TicketType.FLAG_LOADING);
        var stopped = new ArrayList<String>();
        var restarted = new ArrayList<String>();
        var expected = new ArrayList<ChunkPos>();
        var visits = new ArrayList<CollectToTag>();
        var scans = new ArrayList<CompletableFuture<Void>>();
        for (int z = center.z() - 1; z <= center.z() + 1; z++) {
            for (int x = center.x() - 1; x <= center.x() + 1; x++) expected.add(new ChunkPos(x, z));
        }

        // The cancellation assertion needs a job which can issue a ticket on this tick.
        // Pregen pauses before issuing when at least 20 samples give a P95 >= 50 ms.
        // Wait within the original timeout, without creating either ticket or driving the scheduler early.
        int[] deferred = {0};
        helper.startSequence()
            .thenWaitUntil(() -> {
                int count = 0, slow = 0;
                for (long ns : server.getTickTimesNanos()) {
                    if (ns != 0) count++;
                    if (ns >= 50_000_000L) slow++;
                }
                boolean ready = count < 20 || slow <= count / 20;
                if (!ready) deferred[0]++;
                helper.assertTrue(ready, "Waiting for a live-ticket admission window");
            })
            .thenExecute(() -> {
                chunks.addTicketWithRadius(unrelatedTicket, center, 0);
                helper.assertTrue(Pregen.start(server, level.dimension(), center.x(), center.z(), 1, stopped::add),
                    "The first job should start.");
                Pregen.onServerTick(server);
                helper.assertTrue(storage.getTickets(center.pack()).stream()
                    .anyMatch(ticket -> ticket.getType() != unrelatedTicket && isPregenTicket(ticket.getType())),
                    "The first job must own a live loading ticket before stopping.");
                Pregen.stop(server, stopped::add);
                helper.assertTrue(!Pregen.running(server), "Stopping releases the active job.");
                helper.assertTrue(stopped.stream().anyMatch(message -> message.startsWith("Stopped.")
                    && message.contains("1 cancelled") && message.contains("0 in progress")), "Exact stop accounting: " + stopped);
                System.out.println("PREGEN_CANCEL deferredTicks=" + deferred[0] + " live=1 cancelled=1");
                assertTickets(helper, storage, center, unrelatedTicket, expected);
                helper.assertTrue(Pregen.start(server, level.dimension(), center.x(), center.z(), 1, restarted::add),
                    "The same coordinates must be restartable while old callbacks are outstanding.");
            })
            .thenWaitUntil(() -> helper.assertTrue(!Pregen.running(server), Pregen.status(server)))
            .thenExecute(() -> {
                helper.assertTrue(restarted.stream().anyMatch(message -> message.startsWith("Finished.")
                    && message.contains("9/9 issued, 9 generated, 0 failed, 0 cancelled, 0 in progress")),
                    "Exact restart accounting: " + restarted);
                assertTickets(helper, storage, center, unrelatedTicket, expected);
                chunks.removeTicketWithRadius(unrelatedTicket, center, 0);
                chunks.save(true);
                for (ChunkPos position : expected) {
                    var visitor = new CollectToTag();
                    visits.add(visitor);
                    scans.add(chunks.chunkScanner().scanChunk(position, visitor));
                }
            })
            .thenWaitUntil(() -> helper.assertTrue(scans.stream().allMatch(CompletableFuture::isDone),
                "Waiting for flushed chunk data to be read."))
            .thenExecute(() -> {
                for (int i = 0; i < scans.size(); i++) {
                    scans.get(i).join();
                    ChunkPos position = expected.get(i);
                    helper.assertTrue(visits.get(i).getResult() instanceof CompoundTag tag
                        && tag.getStringOr("Status", "").equals("minecraft:full")
                        && tag.getIntOr("xPos", Integer.MIN_VALUE) == position.x()
                        && tag.getIntOr("zPos", Integer.MIN_VALUE) == position.z(),
                        "A successful pregen position lacks matching FULL chunk data after flush: " + position);
                }
                writeEvidence("pregen-positions.csv", expected.stream()
                    .map(position -> position.x() + "," + position.z()).toList());
                if (Boolean.getBoolean(ChunkPacketWorkload.PROPERTY)) {
                    writeEvidence("chunk-packet-workload.csv", ChunkPacketWorkload.capture(level, expected));
                }
                if (Boolean.getBoolean(ChunkPacketWorkload.SECTION_PROPERTY)) {
                    writeEvidence("chunk-section-replay.csv", ChunkPacketWorkload.captureSectionReplay(level, expected));
                }
            })
            .thenSucceed();
    }

    @GameTest
    public void serverCommandsRequireAdmin(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var command = server.getCommands().getDispatcher().getRoot().getChild("fellesoptserver");
        var console = server.createCommandSourceStack();
        helper.assertTrue(command != null && command.canUse(console), "The console must be able to use Felles commands.");
        helper.assertTrue(!command.canUse(console.withPermission(PermissionSet.NO_PERMISSIONS)),
            "A caller without admin permission must be denied.");
        helper.succeed();
    }

    @GameTest(maxTicks = 600)
    @SuppressWarnings("removal") // This helper supplies a real packet listener and EmbeddedChannel.
    public void serverSenderTraceHooksApply(GameTestHelper helper) {
        if (!Boolean.getBoolean(ServerChunkTrace.PROPERTY)) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var server = level.getServer();
        var map = level.getChunkSource().chunkMap;
        var position = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
        helper.startSequence()
            .thenWaitUntil(() -> helper.assertTrue(map.getChunkToSend(position.pack()) != null,
                "The GameTest fixture chunk is not yet ready to send."))
            .thenExecute(() -> {
                var player = helper.makeMockServerPlayerInLevel();
                try {
                    ServerChunkTrace.start(server);
                    var sender = new PlayerChunkSender(false);
                    LevelChunk chunk = map.getChunkToSend(position.pack());
                    if (Boolean.getBoolean(BulkPaletteWrite.AUDIT_PROPERTY)) {
                        helper.setBlock(BlockPos.ZERO, Blocks.DIAMOND_BLOCK);
                        assertBulkPaletteBytes(helper, chunk);
                    }
                    sender.markChunkPendingToSend(chunk);
                    sender.sendNextChunks(player);
                    var result = ServerChunkTrace.report(server);
                    helper.assertTrue(!sender.isPending(position.pack()), "The test chunk must be picked by the remote branch.");
                    helper.assertTrue(result.contains("Remote picks 1, quota underfills 0, empty 0")
                        && result.contains("(1 retained of 1)") && result.contains("Sender-thread construction total"),
                        "The live sender must report selection and packet construction: " + result);
                    if (ExperimentalFlags.directionalChunkSend()) {
                        // Hold the nearest chunk behind an incomplete dependency. A remote quota of one must
                        // deliver a ready neighbor now and the held chunk exactly once after release.
                        player.setPos(position.x() * 16 + 8.5, player.getY(), position.z() * 16 + 8.5);
                        LevelChunk neighbor = null;
                        for (int dx = -1; dx <= 1 && neighbor == null; dx++) {
                            for (int dz = -1; dz <= 1 && neighbor == null; dz++) {
                                if (dx != 0 || dz != 0) {
                                    neighbor = map.getChunkToSend(ChunkPos.pack(position.x() + dx, position.z() + dz));
                                }
                            }
                        }
                        helper.assertTrue(neighbor != null, "A ready neighboring chunk is required");
                        var held = new CompletableFuture<Void>();
                        visibleHolder(level, position).addSendDependency(held);
                        try {
                            sender.onChunkBatchReceivedByClient(1f);
                            sender.markChunkPendingToSend(chunk);
                            sender.markChunkPendingToSend(neighbor);
                            sender.sendNextChunks(player);
                            helper.assertTrue(sender.isPending(position.pack()) && !sender.isPending(neighbor.getPos().pack()),
                                "An incomplete dependency must not use a remote send slot");
                        } finally {
                            held.complete(null);
                        }
                        sender.onChunkBatchReceivedByClient(1f);
                        sender.sendNextChunks(player);
                        result = ServerChunkTrace.report(server);
                        helper.assertTrue(!sender.isPending(position.pack()) && result.contains("Remote picks 3, quota underfills 0, empty 0")
                                && result.contains("(3 retained of 3)"),
                            "Held chunk must resume exactly once when ready: " + result);
                    }
                    if (ExperimentalFlags.traceChunkPipeline()) {
                        String pipeline = dev.felle.optimizations.diag.ChunkVisibilityLatency.summary();
                        helper.assertTrue(!pipeline.contains("queue->dispatch_all(n=0)"), "No pipeline samples: " + pipeline);
                        result += "\n" + pipeline;
                    }
                    writeEvidence("server-chunk-trace.txt", List.of(result));
                } finally {
                    ServerChunkTrace.clear(server);
                    server.getPlayerList().remove(player);
                }
            })
            .thenSucceed();
    }

    private static void assertBulkPaletteBytes(GameTestHelper helper, LevelChunk chunk) {
        long start = BulkPaletteWrite.writes();
        var packet = new ClientboundLevelChunkPacketData(chunk);
        FriendlyByteBuf bulk = packet.getReadBuffer();
        // A direct buffer is ineligible for the heap shortcut and exercises the original per-element path.
        FriendlyByteBuf vanilla = new FriendlyByteBuf(Unpooled.directBuffer(bulk.readableBytes(), bulk.readableBytes()));
        try {
            long writes = BulkPaletteWrite.writes() - start;
            helper.assertTrue(writes > 0, "The real chunk packet must reach the bulk palette writer.");
            ClientboundLevelChunkPacketData.extractChunkData(vanilla, chunk);
            helper.assertTrue(ByteBufUtil.equals(bulk, vanilla), "Bulk and vanilla chunk section bytes differ.");
            helper.assertTrue(BulkPaletteWrite.writes() - start == writes, "The direct comparator must use vanilla.");
            writeEvidence("bulk-palette-parity.txt", List.of(
                "Identical chunk section payloads: " + bulk.readableBytes() + " bytes; bulk writes=" + writes));
        } finally {
            vanilla.release();
            bulk.release();
        }
    }

    private static void writeEvidence(String filename, List<String> lines) {
        try {
            Path directory = Files.createDirectories(Path.of("reports"));
            Files.write(directory.resolve(filename), lines);
        } catch (IOException error) {
            throw new IllegalStateException("Could not write GameTest evidence " + filename, error);
        }
    }

    private static void assertTickets(GameTestHelper helper, TicketStorage storage, ChunkPos center, TicketType unrelated,
                                      List<ChunkPos> expected) {
        for (ChunkPos position : expected) {
            helper.assertTrue(storage.getTickets(position.pack()).stream().noneMatch(ticket -> isPregenTicket(ticket.getType())),
                "The job leaked a loading ticket at " + position);
        }
        helper.assertTrue(storage.getTickets(center.pack()).stream().anyMatch(ticket -> ticket.getType() == unrelated),
            "The job must preserve unrelated loading tickets on the same position.");
    }

    private static boolean isPregenTicket(TicketType type) {
        return type.timeout() == 6000L && type.flags() == TicketType.FLAG_LOADING;
    }

    @GameTest
    public void entityWindowOrdering(GameTestHelper helper) {
        EntityWindowTest.run(helper);
        helper.succeed();
    }

    /** The enchantment shortcut may only skip work that has no effect: a tick effect must still run. */
    @GameTest
    public void enchantmentTickEffectsStillRun(GameTestHelper helper) {
        var registry = helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var glow = registry.getOrThrow(ResourceKey.create(Registries.ENCHANTMENT,
            Identifier.fromNamespaceAndPath("fellesoptimizations_server_test", "tick_glow")));
        var protection = registry.getOrThrow(Enchantments.PROTECTION);
        var plain = helper.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 1, 2, 1);
        var glowing = helper.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 1);
        ItemStack protective = new ItemStack(Items.DIAMOND_HELMET);
        protective.enchant(protection, 4);
        ItemStack both = protective.copy();
        both.enchant(glow, 1);
        plain.setItemSlot(EquipmentSlot.HEAD, protective);
        glowing.setItemSlot(EquipmentSlot.HEAD, both);
        EnchantmentHelper.tickEffects(helper.getLevel(), plain);
        EnchantmentHelper.tickEffects(helper.getLevel(), glowing);
        helper.assertTrue(plain.getActiveEffects().isEmpty(), "No tick effect, nothing applied.");
        helper.assertTrue(glowing.hasEffect(MobEffects.GLOWING), "A tick effect beside other enchantments must still run.");
        helper.succeed();
    }

    @GameTest
    public void furnaceIdleAndWake(GameTestHelper helper) {
        var level = helper.getLevel();
        var feature = Features.IDLE_FURNACE;
        boolean initial = feature.runtimeEnabled();
        var vanillaPos = new BlockPos(0, 1, 0);
        var candidatePos = new BlockPos(1, 1, 0);
        helper.setBlock(vanillaPos, Blocks.FURNACE);
        helper.setBlock(candidatePos, Blocks.FURNACE);
        var vanilla = helper.getBlockEntity(vanillaPos, FurnaceBlockEntity.class);
        var candidate = helper.getBlockEntity(candidatePos, FurnaceBlockEntity.class);
        var control = helper.absolutePos(vanillaPos);
        var optimized = helper.absolutePos(candidatePos);
        try {
            for (int tick = 0; tick < 220; tick++) {
                if (tick == 10) {
                    vanilla.setItem(0, new ItemStack(Items.RAW_IRON));
                    candidate.setItem(0, new ItemStack(Items.RAW_IRON));
                }
                if (tick == 20) {
                    vanilla.setItem(1, new ItemStack(Items.COAL));
                    candidate.setItem(1, new ItemStack(Items.COAL));
                }
                feature.setRuntimeEnabled(false);
                AbstractFurnaceBlockEntity.serverTick(level, control, level.getBlockState(control), vanilla);
                feature.setRuntimeEnabled(true);
                helper.assertTrue(feature.active(), "Furnace optimization must be active in the parity test.");
                AbstractFurnaceBlockEntity.serverTick(level, optimized, level.getBlockState(optimized), candidate);
                for (int slot = 0; slot < 3; slot++) {
                    helper.assertTrue(ItemStack.matches(vanilla.getItem(slot), candidate.getItem(slot)),
                        "Furnace slot diverged at tick " + tick + ".");
                }
                helper.assertTrue(level.getBlockState(control).getValue(AbstractFurnaceBlock.LIT)
                    == level.getBlockState(optimized).getValue(AbstractFurnaceBlock.LIT), "LIT diverged at tick " + tick + ".");
            }
        } finally {
            feature.setRuntimeEnabled(initial);
        }
        helper.assertTrue(level.getServer().getCommands().getDispatcher().getRoot().getChild("fellesoptserver") != null,
            "The logical server must register its command tree.");
        helper.succeed();
    }

    @GameTest
    public void furnaceIdleCost(GameTestHelper helper) {
        if (!Boolean.getBoolean("fellesopt.benchIdleFurnace")) {
            helper.succeed();
            return;
        }
        var feature = Features.IDLE_FURNACE;
        boolean initial = feature.runtimeEnabled();
        var level = helper.getLevel();
        var state = Blocks.FURNACE.defaultBlockState();
        var origin = helper.absolutePos(BlockPos.ZERO);
        var furnaces = new FurnaceBlockEntity[4096];
        for (int i = 0; i < furnaces.length; i++) {
            furnaces[i] = new FurnaceBlockEntity(origin.offset(i & 15, i >>> 8, (i >>> 4) & 15), state);
        }
        var samples = new ArrayList<String>();
        samples.add("pair,first,disabled_ns,enabled_ns,calls_per_arm");
        try {
            for (int pair = -5; pair < 12; pair++) {
                boolean enabledFirst = (pair & 1) != 0;
                long first = timeIdleFurnaces(level, state, furnaces, enabledFirst, helper);
                long second = timeIdleFurnaces(level, state, furnaces, !enabledFirst, helper);
                if (pair >= 0) {
                    samples.add(pair + "," + (enabledFirst ? "enabled" : "disabled") + ","
                        + (enabledFirst ? second : first) + "," + (enabledFirst ? first : second) + ","
                        + (furnaces.length * IDLE_BENCH_ROUNDS));
                }
            }
        } finally {
            feature.setRuntimeEnabled(initial);
        }
        writeEvidence("idle-furnace-cost.csv", samples);
        helper.succeed();
    }

    private static long timeIdleFurnaces(ServerLevel level, BlockState state,
                                         FurnaceBlockEntity[] furnaces, boolean enabled, GameTestHelper helper) {
        Features.IDLE_FURNACE.setRuntimeEnabled(enabled);
        helper.assertTrue(Features.IDLE_FURNACE.active() == enabled, "Unexpected benchmark arm.");
        long start = System.nanoTime();
        for (int round = 0; round < IDLE_BENCH_ROUNDS; round++) {
            for (var furnace : furnaces) {
                AbstractFurnaceBlockEntity.serverTick(level, furnace.getBlockPos(), state, furnace);
            }
        }
        return System.nanoTime() - start;
    }

    @GameTest
    public void structurePaletteCacheIsSafeForParallelPlacement(GameTestHelper helper) {
        if (!dev.felle.optimizations.core.ExperimentalFlags.parallelWorldgen()) {
            helper.succeed();
            return;
        }
        try {
            var template = helper.getLevel().getServer().getStructureTemplateManager().getOrCreate(
                net.minecraft.resources.Identifier.withDefaultNamespace("village/plains/houses/plains_small_house_1"));
            Field palettes = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.class
                .getDeclaredField("palettes");
            palettes.setAccessible(true);
            Object palette = ((List<?>) palettes.get(template)).get(0);
            Field cache = palette.getClass().getDeclaredField("cache");
            cache.setAccessible(true);
            helper.assertTrue(cache.get(palette) instanceof java.util.concurrent.ConcurrentHashMap,
                "Parallel FEATURES workers share this cache; it was " + cache.get(palette).getClass().getName());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to inspect the structure palette", e);
        }
        helper.succeed();
    }

    // Its own batch: it generates and saves a block of chunks, which would otherwise skew the pre-generation test.
    @GameTest(maxTicks = 12000, environment = "fellesoptimizations_server_test:autosave")
    public void autosaveDurability(GameTestHelper helper) {
        if (!dev.felle.optimizations.core.ExperimentalFlags.smoothAutosave()) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        ChunkPos centre = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO));
        List<ChunkPos> forced = new java.util.ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                ChunkPos pos = new ChunkPos(centre.x() + 40 + dx, centre.z() + 40 + dz);
                level.setChunkForced(pos.x(), pos.z(), true);
                forced.add(pos);
            }
        }
        // The test server ticks flat out, so wait for the chunks themselves rather than for a number of ticks.
        helper.startSequence().thenWaitUntil(() -> {
            for (ChunkPos pos : forced) {
                var holder = visibleHolder(level, pos);
                helper.assertTrue(holder != null && holder.isReadyForSaving() && holder.wasAccessibleSinceLastSave()
                    && holder.getLatestChunk() instanceof net.minecraft.world.level.chunk.LevelChunk,
                    "waiting for " + pos);
            }
        }).thenExecute(() -> {
            try {
                var chunkMap = level.getChunkSource().chunkMap;
                var saveAll = net.minecraft.server.level.ChunkMap.class.getDeclaredMethod("saveAllChunks", boolean.class);
                var tick = net.minecraft.server.level.ChunkMap.class.getDeclaredMethod("tick", java.util.function.BooleanSupplier.class);
                saveAll.setAccessible(true);
                tick.setAccessible(true);
                java.util.function.BooleanSupplier busy = () -> false;
                java.util.function.Supplier<Long> unsaved = () -> forced.stream()
                    .filter(p -> level.getChunk(p.x(), p.z()).isUnsaved()).count();
                Runnable dirty = () -> forced.forEach(p -> level.getChunk(p.x(), p.z()).markUnsaved());

                // 1. Periodic autosave: spreads, then finishes even though no tick ever has spare time.
                dirty.run();
                dev.felle.optimizations.sim.DeferredAutosave.enterPeriodic();
                try {
                    saveAll.invoke(chunkMap, false);
                } finally {
                    dev.felle.optimizations.sim.DeferredAutosave.exitPeriodic();
                }
                long deferred = unsaved.get();
                helper.assertTrue(deferred > 0, "A periodic autosave of " + forced.size() + " dirty chunks should spread some");
                for (int i = 0; i < 400 && unsaved.get() > 0; i++) tick.invoke(chunkMap, busy);
                helper.assertTrue(unsaved.get() == 0, "Overloaded ticks must still write every deferred chunk: " + unsaved.get());

                // 2. /save-all (not the countdown): everything at once, as vanilla.
                dirty.run();
                saveAll.invoke(chunkMap, false);
                helper.assertTrue(unsaved.get() == 0, "An explicit save must not defer: " + unsaved.get() + " left");

                // 3. /save-off: nothing queued is written until saving is back on.
                dirty.run();
                dev.felle.optimizations.sim.DeferredAutosave.enterPeriodic();
                try {
                    saveAll.invoke(chunkMap, false);
                } finally {
                    dev.felle.optimizations.sim.DeferredAutosave.exitPeriodic();
                }
                long queued = unsaved.get();
                boolean before = level.noSave;
                level.noSave = true;
                for (int i = 0; i < 50; i++) tick.invoke(chunkMap, busy);
                helper.assertTrue(unsaved.get() == queued, "Nothing may be written under save-off: " + queued + " -> " + unsaved.get());
                level.noSave = before;

                // 4. Shutdown and /save-all flush write whatever is still queued.
                saveAll.invoke(chunkMap, true);
                helper.assertTrue(unsaved.get() == 0, "A flush must write everything: " + unsaved.get() + " left");
                writeEvidence("autosave-durability.txt", List.of(
                    "PASS autosaveDurability (deferred=" + deferred + " of " + forced.size() + ", saveOffHeld=" + queued + ")"));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("Failed to drive ChunkMap saving", e);
            } finally {
                forced.forEach(p -> level.setChunkForced(p.x(), p.z(), false));
            }
        }).thenSucceed();
    }

    private static net.minecraft.server.level.ChunkHolder visibleHolder(net.minecraft.server.level.ServerLevel level, ChunkPos pos) {
        try {
            var method = net.minecraft.server.level.ChunkMap.class.getDeclaredMethod("getVisibleChunkIfPresent", long.class);
            method.setAccessible(true);
            return (net.minecraft.server.level.ChunkHolder) method.invoke(level.getChunkSource().chunkMap, pos.pack());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to look up a chunk holder", e);
        }
    }

    @GameTest
    public void sharedChunkSectionsParity(GameTestHelper helper) {
        if (Boolean.getBoolean("fellesopt.testFourBitWords"))
            writeEvidence("four-bit-words.txt", FourBitWordParity.verify(helper));
        helper.assertTrue(SharedChunkSections.isActive() == SharedChunkSections.enabledByFlag(),
            "Section cache must honor configuration and compatibility gates");
        if (!SharedChunkSections.isActive()) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var base = helper.absolutePos(BlockPos.ZERO);
        var chunk = level.getChunkAt(base);
        SharedChunkSections.resetCounters();

        // A downstream operation can emit a shorter payload. Its original invocation must never be repeated.
        SharedChunkSections.onChunkUnload(chunk);
        LevelChunkSection empty = chunk.getSection(chunk.getSections().length - 1);
        var counts = (LevelChunkSectionCountsAccessor) empty;
        FriendlyByteBuf destination = new FriendlyByteBuf(Unpooled.buffer(empty.getSerializedSize() + 1));
        try {
            destination.writeByte(0x5C);
            int[] calls = {0};
            java.util.function.BiConsumer<LevelChunkSection, FriendlyByteBuf> writer = (s, buf) -> {
                calls[0]++;
                buf.writeByte(0x6B);
            };
            if (!SharedChunkSections.tryWrite(empty, counts.fellesopt$nonEmptyBlockCount(),
                    counts.fellesopt$fluidCount(), destination, writer)) writer.accept(empty, destination);
            helper.assertTrue(calls[0] == 1 && destination.writerIndex() == 2 && destination.getByte(1) == 0x6B
                && SharedChunkSections.misses() == 1 && SharedChunkSections.seals() == 0,
                "Unexpected payload length must retain exactly one original write and skip sealing");
        } finally {
            destination.release();
        }

        // Fabric reflects over every helper even when the optional section accessor is gated off.
        exerciseSectionReentry(helper, chunk, empty, counts.fellesopt$nonEmptyBlockCount(), counts.fellesopt$fluidCount());

        // 1. Initial seal + hit + recipient buffer isolation
        assertSharedMatchesVanilla(helper, chunk, "initial seal");
        long sealsAfterFirst = SharedChunkSections.seals();
        long hitsBeforeSecond = SharedChunkSections.hits();
        var pkt1 = new ClientboundLevelChunkPacketData(chunk);
        FriendlyByteBuf buf1 = pkt1.getReadBuffer();
        try {
            // Mutate recipient buffer view; must NOT affect cached bytes.
            if (buf1.readableBytes() > 0) buf1.setByte(0, buf1.getByte(0) ^ 0xFF);
        } finally {
            buf1.release();
        }
        helper.assertTrue(SharedChunkSections.hits() > hitsBeforeSecond,
            "Second packet construction must hit SharedChunkSections: " + SharedChunkSections.summary());
        assertSharedMatchesVanilla(helper, chunk, "after recipient buffer mutation");

        // 2. Palette growth (>16 distinct block states in one section) + A -> B -> A
        Block[] paletteBlocks = {
            Blocks.STONE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.DEEPSLATE,
            Blocks.OAK_PLANKS, Blocks.SPRUCE_PLANKS, Blocks.BIRCH_PLANKS, Blocks.JUNGLE_PLANKS,
            Blocks.ACACIA_PLANKS, Blocks.DARK_OAK_PLANKS, Blocks.GOLD_BLOCK, Blocks.IRON_BLOCK,
            Blocks.DIAMOND_BLOCK, Blocks.EMERALD_BLOCK, Blocks.NETHERITE_BLOCK, Blocks.COAL_BLOCK,
            Blocks.REDSTONE_BLOCK, Blocks.LAPIS_BLOCK, Blocks.OBSIDIAN
        };
        for (int i = 0; i < paletteBlocks.length; i++) {
            level.setBlock(base.offset(i & 7, 1 + (i >> 3), 0), paletteBlocks[i].defaultBlockState(), 3);
        }
        long staleBeforeResize = SharedChunkSections.staleInvalidations();
        assertSharedMatchesVanilla(helper, chunk, "after palette growth");
        helper.assertTrue(SharedChunkSections.staleInvalidations() > staleBeforeResize,
            "Palette growth must invalidate cached section");

        // A -> B -> A edit
        BlockPos abaPos = base.offset(0, 1, 1);
        BlockState origState = level.getBlockState(abaPos);
        level.setBlock(abaPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
        assertSharedMatchesVanilla(helper, chunk, "after A->B edit");
        level.setBlock(abaPos, origState, 3);
        assertSharedMatchesVanilla(helper, chunk, "after B->A restore");

        // 3. Direct PalettedContainer mutation bypassing LevelChunk.setBlockState
        int secIdx = level.getSectionIndex(base.getY() + 1);
        LevelChunkSection section = chunk.getSection(secIdx);
        section.getStates().set(0, 0, 0, Blocks.AMETHYST_BLOCK.defaultBlockState());
        assertSharedMatchesVanilla(helper, chunk, "after direct getStates().set");

        // Recounting a section (what chunk loading does, with or without fast_worldgen) is a read, not an alias escape.
        section.recalcBlockCounts();
        helper.assertTrue(!((dev.felle.optimizations.sim.RevisionedPalette) (Object) section.getStates())
            .fellesopt$hasExposedStorage(), "Counting block states must not disqualify the section from sharing");

        // 4. Raw-array alias escape (getRaw() called outside write/pack) must disqualify section cleanly
        try {
            Field dataField = PalettedContainer.class.getDeclaredField("data");
            dataField.setAccessible(true);
            Object data = dataField.get(section.getStates());
            Field storageField = data.getClass().getDeclaredField("storage");
            storageField.setAccessible(true);
            BitStorage storage = (BitStorage) storageField.get(data);
            long[] raw = storage.getRaw();
            // Exercise a raw alias without ever inventing an out-of-range palette id on disk.
            // Swap two existing ids, preserving counts, and restore the exact word after the check.
            helper.assertTrue(raw.length > 0, "Expected mixed palette storage");
            int bits = storage.getBits();
            long mask = (1L << bits) - 1;
            long before = raw[0];
            long delta = (before ^ (before >>> bits)) & mask;
            long disqBefore = SharedChunkSections.aliasDisqualifications();
            try {
                raw[0] = before ^ delta ^ (delta << bits);
                assertSharedMatchesVanilla(helper, chunk, "after raw getRaw() alias escape");
                helper.assertTrue(SharedChunkSections.aliasDisqualifications() > disqBefore,
                    "Alias escape must disqualify section: " + SharedChunkSections.summary());
            } finally {
                raw[0] = before;
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to test raw storage alias escape", e);
        }
        // 5. Datapack reload & chunk unload invalidation
        SharedChunkSections.onDataPackReloadStart();
        helper.assertTrue(SharedChunkSections.entries() == 0 && SharedChunkSections.retainedBytes() == 0,
            "Datapack reload must clear SharedChunkSections cache");
        assertSharedMatchesVanilla(helper, chunk, "after datapack reload");
        SharedChunkSections.onChunkUnload(chunk);
        helper.assertTrue(SharedChunkSections.unloadEvictions() > 0,
            "Chunk unload must evict chunk sections from SharedChunkSections");

        writeEvidence("shared-chunk-sections-parity.txt", List.of(
            "PASS sharedChunkSectionsParity (sealsAfterFirst=" + sealsAfterFirst + ")",
            SharedChunkSections.summary()));
        helper.succeed();
    }

    private static void exerciseSectionReentry(GameTestHelper helper, LevelChunk chunk, LevelChunkSection section,
                                              short blocks, short fluid) {
        int size = section.getSerializedSize();
        FriendlyByteBuf outer = new FriendlyByteBuf(Unpooled.buffer(size));
        FriendlyByteBuf inner = new FriendlyByteBuf(Unpooled.buffer(size));
        int[] calls = {0, 0};
        SharedChunkSections.onDataPackReloadStart();
        SharedChunkSections.resetCounters();
        try {
            helper.assertTrue(SharedChunkSections.tryWrite(section, blocks, fluid, outer, (s, buf) -> {
                calls[0]++;
                java.util.function.BiConsumer<LevelChunkSection, FriendlyByteBuf> nested = (n, out) -> {
                    calls[1]++;
                    n.write(out);
                };
                if (!SharedChunkSections.tryWrite(s, blocks, fluid, inner, nested)) nested.accept(s, inner);
                s.write(buf);
            }), "Outer seal must consume the write");
            helper.assertTrue(calls[0] == 1 && calls[1] == 1 && ByteBufUtil.equals(outer, inner),
                "Each recipient must get one complete write");
            long charged = SharedChunkSections.retainedBytes();
            SharedChunkSections.onChunkUnload(chunk);
            helper.assertTrue(SharedChunkSections.entries() == 0 && SharedChunkSections.retainedBytes() == 0
                && SharedChunkSections.seals() == 1 && charged >= size,
                "Nested seal left a duplicate charge after unload: " + SharedChunkSections.summary());
            for (int i = 0; i < 2; i++) {
                boolean unload = i == 0;
                outer.clear();
                helper.assertTrue(SharedChunkSections.tryWrite(section, blocks, fluid, outer, (s, buf) -> {
                    s.write(buf);
                    if (unload) SharedChunkSections.onChunkUnload(chunk);
                    else SharedChunkSections.onDataPackReloadStart();
                }) && ByteBufUtil.equals(outer, inner) && SharedChunkSections.entries() == 0
                    && SharedChunkSections.retainedBytes() == 0, "Invalidated section cannot publish after writer returns");
            }
            RuntimeException sentinel = new IllegalStateException("test writer failure");
            outer.clear();
            try {
                SharedChunkSections.tryWrite(section, blocks, fluid, outer, (s, buf) -> {
                    buf.writeByte(7);
                    throw sentinel;
                });
                throw new AssertionError("Section writer exception was swallowed");
            } catch (RuntimeException failure) {
                helper.assertTrue(failure == sentinel && outer.writerIndex() == 1 && SharedChunkSections.entries() == 0,
                    "Writer failure changed or was retried");
            }
            outer.clear();
            helper.assertTrue(SharedChunkSections.tryWrite(section, blocks, fluid, outer, LevelChunkSection::write)
                && SharedChunkSections.retainedBytes() == charged && ByteBufUtil.equals(outer, inner),
                "Writer failure must release ownership for the next call");
            System.out.println("SECTION_REENTRY calls=2 invalidations=2 failures=1 charge=" + charged + " payload=" + size);
        } finally {
            inner.release();
            outer.release();
            SharedChunkSections.onDataPackReloadStart();
            SharedChunkSections.resetCounters();
        }
    }

    private static void assertSharedMatchesVanilla(GameTestHelper helper, LevelChunk chunk, String phase) {
        var packet = new ClientboundLevelChunkPacketData(chunk);
        FriendlyByteBuf shared = packet.getReadBuffer();
        // Subclassing FriendlyByteBuf bypasses SharedChunkSections (exact FriendlyByteBuf.class check) to run vanilla.
        FriendlyByteBuf vanilla = new FriendlyByteBuf(Unpooled.buffer(shared.readableBytes())) {};
        try {
            ClientboundLevelChunkPacketData.extractChunkData(vanilla, chunk);
            helper.assertTrue(ByteBufUtil.equals(shared, vanilla),
                "SharedChunkSections diverged from vanilla (" + phase + "): shared="
                    + shared.readableBytes() + " vanilla=" + vanilla.readableBytes());
        } finally {
            vanilla.release();
            shared.release();
        }
    }

    @GameTest
    public void emptySectionCollisionParity(GameTestHelper helper) {
        if (!EmptySectionCollision.enabledByFlag()) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var base = helper.absolutePos(BlockPos.ZERO);

        // Build a diverse obstacle patch (slabs, fences, scaffolding, powder snow, pistons, full blocks)
        Block[] obstacles = {
            Blocks.STONE, Blocks.OAK_SLAB, Blocks.OAK_FENCE, Blocks.SCAFFOLDING,
            Blocks.POWDER_SNOW, Blocks.PISTON, Blocks.COBBLESTONE_WALL, Blocks.SOUL_SAND
        };
        for (int i = 0; i < obstacles.length; i++) {
            level.setBlock(base.offset(i, 1, 2), obstacles[i].defaultBlockState(), 3);
        }

        // 1. Verify 100-seed differential parity across air sections, obstacle sections, and chunk/section edges
        EmptySectionCollision.resetCounters();
        Random rng = new Random(26304L);
        for (int seed = 0; seed < 100; seed++) {
            double x = base.getX() + (rng.nextDouble() * 32.0 - 8.0);
            // Half high-altitude canonical air (Y=220..260), half near obstacles/section edges (baseY-4..baseY+18)
            double y = (seed < 50)
                ? (220.0 + rng.nextDouble() * 40.0)
                : (base.getY() - 2.0 + rng.nextDouble() * 20.0);
            double z = base.getZ() + (rng.nextDouble() * 32.0 - 8.0);
            double w = 0.3 + rng.nextDouble() * 1.5;
            double h = 0.5 + rng.nextDouble() * 2.0;
            AABB box = new AABB(x, y, z, x + w, y + h, z + w);
            boolean suffocating = (seed & 1) == 1;

            EmptySectionCollision.setRuntimeEnabled(false);
            List<AABB> ref = collectCollisionBoxes(level, box, suffocating);
            EmptySectionCollision.setRuntimeEnabled(true);
            List<AABB> cand = collectCollisionBoxes(level, box, suffocating);

            helper.assertTrue(ref.equals(cand),
                "BlockCollisions parity diverged at seed " + seed + " box=" + box
                    + " ref=" + ref.size() + " cand=" + cand.size());
        }
        helper.assertTrue(EmptySectionCollision.shortCircuited() >= 25,
            "Expected canonical air boxes to short-circuit: " + EmptySectionCollision.summary());

        // 2. Verify lazy mutation between construction and first iteration!
        BlockPos lazyPos = new BlockPos(base.getX() + 4, 244, base.getZ() + 4);
        AABB lazyBox = new AABB(lazyPos.getX() + 0.1, lazyPos.getY() + 0.1, lazyPos.getZ() + 0.1,
            lazyPos.getX() + 0.9, lazyPos.getY() + 0.9, lazyPos.getZ() + 0.9);
        EmptySectionCollision.setRuntimeEnabled(true);
        var lazyIter = new BlockCollisions<>(level, CollisionContext.empty(), lazyBox, false, (p, s) -> s);
        // Place a solid block AFTER constructing BlockCollisions and BEFORE calling hasNext()!
        level.setBlock(lazyPos, Blocks.STONE.defaultBlockState(), 3);
        try {
            helper.assertTrue(lazyIter.hasNext(),
                "Lazy mutation after BlockCollisions construction must still be observed");
        } finally {
            level.setBlock(lazyPos, Blocks.AIR.defaultBlockState(), 3);
        }

        // 3. Paired ABBA microbenchmark on 20,000 high-air collision queries
        AABB[] airBoxes = new AABB[1000];
        for (int i = 0; i < airBoxes.length; i++) {
            double bx = base.getX() + 2.2 + (i & 7) * 0.8;
            double bz = base.getZ() + 2.2 + ((i >> 3) & 7) * 0.8;
            airBoxes[i] = new AABB(bx, 226.1, bz, bx + 0.6, 227.9, bz + 0.6);
        }
        // Warmup
        for (int w = 0; w < 4; w++) {
            EmptySectionCollision.setRuntimeEnabled((w & 1) == 1);
            for (AABB b : airBoxes) collectCount(level, b);
        }
        long offNanos = 0L, onNanos = 0L;
        for (int p = 0; p < 8; p++) {
            boolean on = (p == 1 || p == 2 || p == 5 || p == 6);
            EmptySectionCollision.setRuntimeEnabled(on);
            long t0 = System.nanoTime();
            int total = 0;
            for (int r = 0; r < 5; r++) {
                for (AABB b : airBoxes) total += collectCount(level, b);
            }
            long dt = System.nanoTime() - t0;
            helper.assertTrue(total == 0, "Air boxes must have zero collisions");
            if (on) onNanos += dt;
            else offNanos += dt;
        }
        EmptySectionCollision.setRuntimeEnabled(true);
        double pctDelta = (onNanos / (double) offNanos - 1.0) * 100.0;
        writeEvidence("empty-section-collision-parity.txt", List.of(
            "PASS emptySectionCollisionParity (100 seeds + lazy mutation)",
            EmptySectionCollision.summary(),
            String.format(Locale.ROOT,
                "Air collision ABBA (20000 calls/arm): OFF=%.3fms ON=%.3fms (%+.2f%%)",
                offNanos / 1e6, onNanos / 1e6, pctDelta)));
        helper.succeed();
    }

    // Headless GameTest can advance 800 ticks in 142 ms. Use a wall deadline on every
    // asynchronous barrier. This outer cap guards the sequence if polling itself stalls.
    @GameTest(maxTicks = 60_000)
    public void sharedChunkLightAndNeighborEditParity(GameTestHelper helper) {
        helper.assertTrue(SharedChunkLight.isActive() == SharedChunkLight.enabledByFlag(),
            "Light cache must honor configuration and compatibility gates");
        if (!SharedChunkLight.isActive()) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var lightEngine = level.getLightEngine();
        var threaded = level.getChunkSource().getLightEngine();
        var base = helper.absolutePos(BlockPos.ZERO);
        var origin = ChunkPos.containing(base);
        // Offset by +32 chunks so sibling GameTests running in parallel cannot mutate our 3x3 ring's neighbors.
        var centerPos = new ChunkPos(origin.x() + 32, origin.z() + 32);

        // Collect center + 8 neighbor chunks (3x3 ring) and force-keep them loaded for the duration of the test.
        List<LevelChunk> ring = new ArrayList<>(9);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                level.setChunkForced(centerPos.x() + dx, centerPos.z() + dz, true);
                ring.add(level.getChunk(centerPos.x() + dx, centerPos.z() + dz));
            }
        }
        byte[][] preLightBytes = new byte[9][];
        byte[][] preSectionBytes = new byte[9][];
        int editY = Math.max(level.getMinY() + 16, base.getY() + 2);
        BlockPos glowPos = new BlockPos((centerPos.x() << 4) + 15, editY, (centerPos.z() << 4) + 15);
        BlockPos roofPos = new BlockPos((centerPos.x() << 4) + 15, editY + 6, (centerPos.z() << 4) + 15);
        BlockState[] savedBlocks = new BlockState[2];
        int[] stats = new int[2]; // [neighborLightChanged, neighborSectionsUnchanged]
        long[] staleBeforeEdit = new long[1];
        int[] originalLight = new int[2];
        long[] baseline = new long[2];
        BlockPos neighbor = glowPos.offset(1, 0, 0);
        var blockLight = net.minecraft.world.level.LightLayer.BLOCK;
        // The headless server advances test ticks independently of the light worker.
        // Record both clocks. A delayed main-thread observation is distinct from slow completion.
        class LightBarrier {
            long startNs, startTick;
            CompletableFuture<Long> future;
            final List<String> timings = new ArrayList<>();

            void start() {
                startTick = helper.getTick();
                startNs = System.nanoTime();
                future = flushLightAsync(threaded, ring).thenApply(ignored -> System.nanoTime())
                    .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS);
            }

            void poll() {
                threaded.tryScheduleUpdate();
                helper.assertTrue(future.isDone(), "Waiting for light barrier");
            }

            void check(String phase) {
                String sample = phase + " startedTick=" + startTick + " waitTicks=" + (helper.getTick()-startTick)
                    + " waitMicros=" + (System.nanoTime()-startNs)/1_000;
                helper.assertTrue(future.isDone() && !future.isCompletedExceptionally(), "Failed light barrier " + sample);
                long elapsed = future.join() - startNs;
                helper.assertTrue(elapsed >= 0 && elapsed <= 5_000_000_000L, "Late light barrier " + sample);
                timings.add(sample + " completionMicros=" + elapsed/1_000);
            }
        }
        LightBarrier barrier = new LightBarrier();

        helper.startSequence()
            .thenExecute(barrier::start)
            .thenWaitUntil(barrier::poll)
            .thenExecute(() -> {
                barrier.check("initial");
                SharedChunkLight.clearForTests();
                // 1. Warm all 9 chunks (miss + seal) and send to a 2nd recipient (hit), verifying bit-exact wire bytes
                for (int i = 0; i < ring.size(); i++) {
                    LevelChunk c = ring.get(i);
                    var pkt1 = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                    var pkt2 = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                    var refLight = new ClientboundLightUpdatePacketData(c.getPos(), lightEngine, null, null);

                    byte[] wire1 = encodeLightData(pkt1.lightData());
                    byte[] wire2 = encodeLightData(pkt2.lightData());
                    byte[] wireRef = encodeLightData(refLight);
                    helper.assertTrue(java.util.Arrays.equals(wire1, wireRef),
                        "Pre-edit cached light wire mismatch at " + c.getPos());
                    helper.assertTrue(java.util.Arrays.equals(wire2, wireRef),
                        "Pre-edit second-recipient light wire mismatch at " + c.getPos());

                    // Verify pre-encoded wire fast-path was used on untouched recipients
                    helper.assertTrue(SharedChunkLight.wireFastWrites() > 0,
                        "Expected pre-encoded wire fast-path on untouched recipients: " + SharedChunkLight.summary());

                    // Verify recipient isolation: mutating pkt1's BitSets AND raw byte[] section payloads must affect
                    // ONLY pkt1's serialized wire bytes and must never leak into pkt2, pkt3, or cached state.
                    pkt1.lightData().skyYMask().flip(0, 8);
                    pkt1.lightData().blockYMask().flip(0, 8);
                    List<byte[]> pkt1Sky = pkt1.lightData().skyUpdates();
                    if (!pkt1Sky.isEmpty()) {
                        pkt1Sky.get(0)[0] ^= (byte) 0x55;
                    }
                    List<byte[]> pkt1Block = pkt1.lightData().blockUpdates();
                    if (!pkt1Block.isEmpty()) {
                        pkt1Block.get(0)[0] ^= (byte) 0x33;
                    }
                    byte[] mutatedWire1 = encodeLightData(pkt1.lightData());
                    helper.assertTrue(!java.util.Arrays.equals(mutatedWire1, wireRef),
                        "Mutating recipient 1 BitSet/byte[] must be reflected when recipient 1 is encoded");

                    var pkt3 = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                    helper.assertTrue(java.util.Arrays.equals(encodeLightData(pkt3.lightData()), wireRef),
                        "BitSet/byte[] mutation on recipient 1 leaked into subsequent recipient at " + c.getPos());
                    if (!pkt1Sky.isEmpty()) {
                        byte[] pkt3Sky0 = pkt3.lightData().skyUpdates().get(0);
                        helper.assertTrue(pkt3Sky0 != pkt1Sky.get(0) && pkt3Sky0[0] != pkt1Sky.get(0)[0],
                            "skyUpdates byte[] must have true per-recipient array ownership at " + c.getPos());
                    }
                    helper.assertTrue(java.util.Arrays.stream(WireCachedLightData.class.getMethods())
                        .noneMatch(method -> method.getReturnType().isArray()),
                        "A recipient must not obtain the cache's backing wire array");
                    // A packet from the vanilla constructor has mutable lists, even for an empty layer.
                    // Modify one cached recipient and a reference identically, then re-encode both.
                    var edited = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null).lightData();
                    long fastWrites = SharedChunkLight.wireFastWrites();
                    for (var data : List.of(edited, refLight)) {
                        for (var updates : List.of(data.skyUpdates(), data.blockUpdates())) {
                            byte[] oldFirst = updates.isEmpty() ? null : updates.getFirst();
                            byte[] first = new byte[2048];
                            updates.add(0, first);
                            byte[] replacement = new byte[2048];
                            replacement[0] = 77;
                            helper.assertTrue(updates.set(0, replacement) == first, "List set must return old payload");
                            if (oldFirst != null) {
                                helper.assertTrue(updates.remove(1) == oldFirst, "Edits must preserve prior array identities");
                            }
                        }
                    }
                    helper.assertTrue(java.util.Arrays.equals(encodeLightData(edited), encodeLightData(refLight))
                        && SharedChunkLight.wireFastWrites() == fastWrites,
                        "List edits must encode via the original codec at " + c.getPos());
                    helper.assertTrue(java.util.Arrays.equals(encodeLightData(pkt2.lightData()), wireRef),
                        "List edits on another recipient leaked into recipient 2 at " + c.getPos());

                    preLightBytes[i] = wireRef;
                    preSectionBytes[i] = encodeSectionBytes(pkt2.chunkData());
                }
                helper.assertTrue(SharedChunkLight.hits() >= 18,
                    "Expected >=18 light cache hits across 9 chunks x 2 follow-up recipients: " + SharedChunkLight.summary());

                // 2. Mid-wave border block edit in center chunk (15, y, 15): place GLOWSTONE + opaque STONE roof
                savedBlocks[0] = level.getBlockState(glowPos);
                savedBlocks[1] = level.getBlockState(roofPos);
                originalLight[0] = level.getBrightness(blockLight, glowPos);
                originalLight[1] = level.getBrightness(blockLight, neighbor);
                staleBeforeEdit[0] = SharedChunkLight.staleInvalidations();
                baseline[0] = CowLightSectionSnapshot.totalSwaps();
                baseline[1] = CowLightSectionSnapshot.totalDirtySections();
                level.setBlock(glowPos, Blocks.GLOWSTONE.defaultBlockState(), 3);
                level.setBlock(roofPos, Blocks.STONE.defaultBlockState(), 3);
                barrier.start();
            })
            .thenWaitUntil(barrier::poll)
            .thenExecute(() -> {
                barrier.check("post-edit");
                helper.assertTrue(level.getBrightness(blockLight, glowPos) == 15
                    && level.getBrightness(blockLight, neighbor) == 14, "Glowstone did not light adjacent chunk");
                for (int i = 0; i < ring.size(); i++) {
                    LevelChunk c = ring.get(i);
                    var pkt = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                    var refLight = new ClientboundLightUpdatePacketData(c.getPos(), lightEngine, null, null);
                    byte[] candWire = encodeLightData(pkt.lightData());
                    byte[] refWire = encodeLightData(refLight);
                    helper.assertTrue(java.util.Arrays.equals(candWire, refWire),
                        "Post-edit light wire mismatch at " + c.getPos());

                    boolean isCenter = c.getPos().equals(centerPos);
                    if (!isCenter) {
                        if (!java.util.Arrays.equals(candWire, preLightBytes[i])) {
                            stats[0]++;
                        }
                        if (java.util.Arrays.equals(encodeSectionBytes(pkt.chunkData()), preSectionBytes[i])) {
                            stats[1]++;
                        }
                    } else {
                        helper.assertTrue(!java.util.Arrays.equals(candWire, preLightBytes[i]),
                            "Center chunk light must change after placing border glowstone");
                    }
                }
                helper.assertTrue(stats[0] >= 2,
                    "Expected border glowstone to propagate light into >=2 neighbor chunks, got " + stats[0]);
                helper.assertTrue(stats[1] == 8,
                    "All 8 unedited neighbor chunks must keep identical section bytes, got " + stats[1]);
                helper.assertTrue(SharedChunkLight.staleInvalidations() > staleBeforeEdit[0],
                    "Expected stale light invalidations after border edit: " + SharedChunkLight.summary());

                // 3. Revert edit and verify restoration parity
                level.setBlock(glowPos, savedBlocks[0], 3);
                level.setBlock(roofPos, savedBlocks[1], 3);
                barrier.start();
            })
            .thenWaitUntil(barrier::poll)
            .thenExecute(() -> {
                barrier.check("post-revert");
                helper.assertTrue(level.getBrightness(blockLight, glowPos) == originalLight[0]
                    && level.getBrightness(blockLight, neighbor) == originalLight[1], "Border light failed to return to baseline");
                for (LevelChunk c : ring) {
                    var pkt = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                    var refLight = new ClientboundLightUpdatePacketData(c.getPos(), lightEngine, null, null);
                    helper.assertTrue(java.util.Arrays.equals(encodeLightData(pkt.lightData()), encodeLightData(refLight)),
                        "Post-revert light wire mismatch at " + c.getPos());
                }
                // 4. Rapid concurrent light-worker invalidation stress test (8 border toggles with live packet builds)
                for (int step = 0; step < 8; step++) {
                    BlockPos p = new BlockPos((centerPos.x() << 4) + 15, editY + (step & 3), (centerPos.z() << 4) + 15);
                    level.setBlock(p, (step & 1) == 0 ? Blocks.GLOWSTONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 3);
                    threaded.tryScheduleUpdate();
                    for (LevelChunk c : ring) {
                        var livePkt = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                        encodeLightData(livePkt.lightData());
                    }
                }
                for (int dy = 0; dy < 4; dy++) {
                    BlockPos p = new BlockPos((centerPos.x() << 4) + 15, editY + dy, (centerPos.z() << 4) + 15);
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
                }
                barrier.start();
            })
            .thenWaitUntil(barrier::poll)
            .thenExecute(() -> {
                try {
                    barrier.check("post-stress");
                    for (LevelChunk c : ring) {
                        var pkt = new ClientboundLevelChunkWithLightPacket(c, lightEngine, null, null);
                        var refLight = new ClientboundLightUpdatePacketData(c.getPos(), lightEngine, null, null);
                        helper.assertTrue(java.util.Arrays.equals(encodeLightData(pkt.lightData()), encodeLightData(refLight)),
                            "Post-stress light wire mismatch at " + c.getPos());
                    }
                    {
                        boolean cow = dev.felle.optimizations.core.ExperimentalFlags.cowLightStorage();
                        var audit = (LevelLightAudit)(Object)lightEngine;
                        for (var engine : List.of(audit.lab$block(),audit.lab$sky())) {
                            var queues = (LightEngineAudit)(Object)engine;
                            helper.assertTrue((queues.lab$increase() instanceof NoShrinkLongArrayFIFOQueue)==cow
                                && (queues.lab$decrease() instanceof NoShrinkLongArrayFIFOQueue)==cow,
                                "Light engine queues must agree with the selected profile");
                        }
                        long swaps = CowLightSectionSnapshot.totalSwaps() - baseline[0];
                        long dirty = CowLightSectionSnapshot.totalDirtySections() - baseline[1];
                        helper.assertTrue(cow ? swaps>0 && dirty>0 : swaps==0 && dirty==0,"COW publication mismatch");
                        writeEvidence("cow-activation.txt", List.of("boundedQueues="+(cow ? 4 : 0)+" swaps="+swaps+" dirty="+dirty));
                    }
                    String originalSummary = SharedChunkLight.summary();
                    verifyLightRetirement(helper, ring.get(0));
                    writeEvidence("shared-chunk-light-parity.txt", List.of(
                        "PASS sharedChunkLightAndNeighborEditParity (3x3 ring, byte[] mutation isolation, border edit, 8-wave concurrent stress)",
                        "borderSource=15 neighbor=14 restored=" + java.util.Arrays.toString(originalLight),
                        String.join(System.lineSeparator(), barrier.timings),
                        "neighborLightChanged=" + stats[0] + " neighborSectionsUnchanged=" + stats[1],
                        originalSummary,
                        SharedChunkSections.isActive() ? SharedChunkSections.summary() : "SharedChunkSections=inactive"));
                } finally {
                    for (LevelChunk c : ring) {
                        level.setChunkForced(c.getPos().x(), c.getPos().z(), false);
                    }
                }
            })
            .thenSucceed();
    }

    private static void verifyLightRetirement(GameTestHelper helper, LevelChunk target) {
        var lightEngine = target.getLevel().getLightEngine();
        SharedChunkLight.clearForTests();
        var pos = target.getPos();
        int[] nestedCalls = {0};
        java.util.function.Supplier<ClientboundLightUpdatePacketData> factory = () -> {
            nestedCalls[0]++;
            return new ClientboundLightUpdatePacketData(pos, lightEngine, null, null);
        };
        var reference = new ClientboundLightUpdatePacketData(pos, lightEngine, null, null);
        var result = SharedChunkLight.getOrBuild(pos, lightEngine, null, null, () -> {
            var inner = SharedChunkLight.getOrBuild(pos, lightEngine, null, null, factory);
            helper.assertTrue(java.util.Arrays.equals(encodeLightData(inner), encodeLightData(reference)),
                "A nested light recipient must receive the original wire image");
            SharedChunkLight.onChunkUnload(target);
            return factory.get();
        });
        System.out.println("LIGHT_AFTER_UNLOAD calls=" + nestedCalls[0] + " entries=" + SharedChunkLight.entries()
            + " retained=" + SharedChunkLight.retainedBytes() + " seals=" + SharedChunkLight.seals());
        helper.assertTrue(nestedCalls[0] == 2 && java.util.Arrays.equals(encodeLightData(result), encodeLightData(reference))
                && SharedChunkLight.entries() == 0 && SharedChunkLight.retainedBytes() == 0,
            "Light snapshot republished after owner unload: " + SharedChunkLight.summary());
        RuntimeException originalFailure = new IllegalArgumentException("light snapshot sentinel");
        try {
            SharedChunkLight.getOrBuild(pos, lightEngine, null, null, () -> { throw originalFailure; });
            throw new AssertionError("Light builder failure lost");
        } catch (RuntimeException e) {
            helper.assertTrue(e == originalFailure, "Unexpected light builder failure");
        }
        var reloaded = SharedChunkLight.getOrBuild(pos, lightEngine, null, null, () -> {
            SharedChunkLight.onDataPackReloadStart();
            return factory.get();
        });
        helper.assertTrue(nestedCalls[0] == 3 && java.util.Arrays.equals(encodeLightData(reloaded), encodeLightData(reference))
            && SharedChunkLight.entries() == 0 && SharedChunkLight.retainedBytes() == 0,
            "Reload left a stale light snapshot");
        System.out.println("LIGHT_REENTRY calls=3 invalidations=2 failures=1 retained=0");
        SharedChunkLight.clearForTests();
    }

    @GameTest(maxTicks = 400)
    public void fastWorldgenBitExactParity(GameTestHelper helper) throws Exception {
        if (Boolean.getBoolean("fellesopt.fastClimate")
            || dev.felle.optimizations.core.ExperimentalFlags.fastWorldgen()) {
            ClimatePublicationTest.run();
        }
        if (!WorldgenOptimizations.fastPaletteCountEnabled()
            && !WorldgenOptimizations.fastMaterialRulesEnabled()
            && !WorldgenOptimizations.fastDoFillEnabled()) {
            helper.succeed();
            return;
        }
        if (WorldgenOptimizations.fastDoFillEnabled()) {
            writeEvidence("beardifier-parity.txt",List.of(BeardifierParity.run()));
        }
        var level = helper.getLevel();
        var base = helper.absolutePos(BlockPos.ZERO);
        var origin = ChunkPos.containing(base);

        long paletteBefore = WorldgenOptimizations.PALETTE_COUNTS_FAST.sum();
        long surfaceBefore = WorldgenOptimizations.MATERIAL_COMPILES.sum();
        long fillBefore = WorldgenOptimizations.DO_FILL_CHUNKS.sum();
        // Compare all four private fields on owned copies, including mixed fluid and ticking states.
        int sectionsVerified=0;
        try {
            var fields=java.util.stream.Stream.of("nonEmptyBlockCount","fluidCount","tickingBlockCount","tickingFluidCount")
                .map(name -> {
                    try {
                        var field=net.minecraft.world.level.chunk.LevelChunkSection.class.getDeclaredField(name);
                        field.setAccessible(true);
                        return field;
                    } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
                }).toList();
            Block[] mix={Blocks.AIR,Blocks.WATER,Blocks.LAVA,Blocks.STONE,Blocks.OAK_LEAVES,Blocks.WHEAT};
            for (int dz=-1;dz<=1;dz++) for (int dx=-1;dx<=1;dx++) {
                LevelChunk c=level.getChunk(origin.x()+dx,origin.z()+dz);
                for (var section:c.getSections()) {
                    var sec=section.copy();
                    if ((sectionsVerified&1)==0) {
                        for (int i=0;i<64;i++)
                            sec.setBlockState(i&15,(i>>4)&15,sectionsVerified&15,mix[i%mix.length].defaultBlockState(),false);
                    }
                    WorldgenOptimizations.setRuntimeEnabled(false);
                    sec.recalcBlockCounts();
                    short[] expected=new short[4];
                    for(int i=0;i<4;i++) expected[i]=fields.get(i).getShort(sec);
                    var originalOrder=new java.util.ArrayList<BlockState>();
                    sec.getStates().count((s,n)->originalOrder.add(s));
                    WorldgenOptimizations.setRuntimeEnabled(true);
                    long before=WorldgenOptimizations.PALETTE_COUNTS_FAST.sum();
                    sec.recalcBlockCounts();
                    if ((sectionsVerified&1)==0 && WorldgenOptimizations.fastPaletteCountEnabled())
                        helper.assertTrue(WorldgenOptimizations.PALETTE_COUNTS_FAST.sum()>before,"mixed recount inactive");
                    for(int i=0;i<4;i++) helper.assertTrue(fields.get(i).getShort(sec)==expected[i],"recount "+fields.get(i));
                    var observedOrder=new java.util.ArrayList<BlockState>();
                    sec.getStates().count((s,n)->{
                        if (observedOrder.isEmpty()) sec.getStates().count((nested,k)->{});
                        observedOrder.add(s);
                    });
                    helper.assertTrue(originalOrder.equals(observedOrder),"nested callback order");
                    sectionsVerified++;
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(true);
        }

        // 2. Verify WG-2 (MaterialRuleOptimizer) + WG-3 (FastDoFill) bit-exactness on 6 real Overworld chunks
        //    running doFill + buildSurface deterministically with identical seed, biomes, and RandomState.
        int chunksVerified = 0;
        long postProcessMarks = 0;
        long blocksVerified = 0L;
        try {
            var registries = level.registryAccess();
            var noiseSettingsHolder = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS)
                .getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD);
            var biomeParams = registries.lookupOrThrow(net.minecraft.core.registries.Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD);
            var biomeSource = net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(biomeParams);
            var gen = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(biomeSource, noiseSettingsHolder);
            var noiseLookup = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE);
            var randomState = net.minecraft.world.level.levelgen.RandomState.create(
                noiseLookup, 624003L, noiseSettingsHolder.value());
            var containerFactory = net.minecraft.world.level.chunk.PalettedContainerFactory.create(registries);
            var heightAccessor = net.minecraft.world.level.LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
            var noiseSettings = noiseSettingsHolder.value().noiseSettings().clampToHeightAccessor(heightAccessor);
            var materialRule = noiseSettingsHolder.value().materialRule().value();

            var createNoiseChunk = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "createNoiseChunk",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.StructureManager.class,
                net.minecraft.world.level.levelgen.blending.Blender.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.levelgen.NoiseSettings.class);
            createNoiseChunk.setAccessible(true);
            var doFill = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "doFill",
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.chunk.ChunkAccess.class);
            doFill.setAccessible(true);
            var buildSurface = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "buildSurface",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.biome.BiomeManager.class,
                java.util.Set.class,
                net.minecraft.world.level.levelgen.material.rule.MaterialRule.class);
            buildSurface.setAccessible(true);

            var biomeZoomSeed = net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(624003L);
            int[][] testCoords = { {48, 48}, {49, 48}, {50, 48}, {51, 48} };
            String packPin = System.getProperty("fellesopt.benchFourBitPack");
            var packTrial = packPin == null ? null : new PalettePackTiming(packPin);
            for (int[] xz : testCoords) {
                ChunkPos pos = new ChunkPos(xz[0], xz[1]);
                var refChunk = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                var candChunk = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                var biomeSetRef = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                var biomeSetCand = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                    level.structureManager(), refChunk).join();
                gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                    level.structureManager(), candChunk).join();
                refChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                candChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                for (var sec : refChunk.getSections()) sec.getBiomes().getAll(biomeSetRef::add);
                for (var sec : candChunk.getSections()) sec.getBiomes().getAll(biomeSetCand::add);
                var bmRef = new net.minecraft.world.level.biome.BiomeManager(refChunk, biomeZoomSeed);
                var bmCand = new net.minecraft.world.level.biome.BiomeManager(candChunk, biomeZoomSeed);

                WorldgenOptimizations.setRuntimeEnabled(false);
                var ncRef = createNoiseChunk.invoke(gen, refChunk, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                doFill.invoke(gen, ncRef, refChunk);
                buildSurface.invoke(gen, refChunk, ncRef, randomState, bmRef, biomeSetRef, materialRule);

                WorldgenOptimizations.setRuntimeEnabled(true);
                var ncCand = createNoiseChunk.invoke(gen, candChunk, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                doFill.invoke(gen, ncCand, candChunk);
                buildSurface.invoke(gen, candChunk, ncCand, randomState, bmCand, biomeSetCand, materialRule);

                // Bit-exact comparison of every single block and both WG heightmaps!
                var refSecs = refChunk.getSections();
                var candSecs = candChunk.getSections();
                helper.assertTrue(refSecs.length == candSecs.length, "Section count mismatch at " + pos);
                if (packTrial != null) packTrial.add(pos, refSecs);
                for (int s = 0; s < refSecs.length; s++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                BlockState a = refSecs[s].getBlockState(x, y, z);
                                BlockState b = candSecs[s].getBlockState(x, y, z);
                                if (a != b) {
                                    helper.fail("Worldgen block mismatch at " + pos + " sec=" + s
                                        + " (" + x + "," + y + "," + z + ") ref=" + a + " cand=" + b);
                                }
                                blocksVerified++;
                            }
                        }
                    }
                }
                for (var hmType : new net.minecraft.world.level.levelgen.Heightmap.Types[] {
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG,
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG
                }) {
                    var hmA = refChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                    var hmB = candChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                    helper.assertTrue(java.util.Arrays.equals(hmA, hmB),
                        "Heightmap " + hmType + " mismatch at " + pos);
                }
                // Fluids are ticked in list order after generation, so the order must match vanilla, not just the set.
                var ppRef = refChunk.getPostProcessing();
                var ppCand = candChunk.getPostProcessing();
                for (int s = 0; s < ppRef.length; s++) {
                    String a = String.valueOf(ppRef[s]), b = String.valueOf(ppCand[s]);
                    helper.assertTrue(a.equals(b), "Fluid post-processing order differs at " + pos + " section " + s);
                    postProcessMarks += ppRef[s] == null ? 0 : ppRef[s].size();
                }
                chunksVerified++;
            }
            // Fluid post-processing order needs chunks with aquifer fluids: sample until there are enough marks.
            for (int i = 0; i < 96 && postProcessMarks < 200; i++) {
                ChunkPos pos = new ChunkPos(i * 7 - 300, i * 11 + 40);
                var ref = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                var cand = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                WorldgenOptimizations.setRuntimeEnabled(false);
                doFill.invoke(gen, createNoiseChunk.invoke(gen, ref, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings), ref);
                WorldgenOptimizations.setRuntimeEnabled(true);
                doFill.invoke(gen, createNoiseChunk.invoke(gen, cand, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings), cand);
                var a = ref.getPostProcessing();
                var b = cand.getPostProcessing();
                for (int sec = 0; sec < a.length; sec++) {
                    helper.assertTrue(String.valueOf(a[sec]).equals(String.valueOf(b[sec])),
                        "Fluid post-processing order differs at " + pos + " section " + sec);
                    postProcessMarks += a[sec] == null ? 0 : a[sec].size();
                }
            }
            helper.assertTrue(postProcessMarks > 0, "No chunk with fluid post-processing marks was sampled");
            if (packTrial != null)
                writeEvidence("palette-pack.csv", packTrial.capture(containerFactory.blockStatesStrategy()));
        } catch (Throwable t) {
            WorldgenOptimizations.setRuntimeEnabled(true);
            throw new RuntimeException("fastWorldgenBitExactParity failed", t);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(true);
        }
        if (WorldgenOptimizations.fastPaletteCountEnabled())
            helper.assertTrue(WorldgenOptimizations.PALETTE_COUNTS_FAST.sum() > paletteBefore, "palette candidate never ran");
        if (WorldgenOptimizations.fastMaterialRulesEnabled())
            helper.assertTrue(WorldgenOptimizations.MATERIAL_COMPILES.sum() > surfaceBefore, "surface candidate never ran");
        if (WorldgenOptimizations.fastDoFillEnabled())
            helper.assertTrue(WorldgenOptimizations.DO_FILL_CHUNKS.sum() > fillBefore, "density candidate never ran");
        writeEvidence("fast-worldgen-parity.txt", List.of(
            "PASS fastWorldgenBitExactParity (0 block diffs, 0 heightmap diffs, 0 palette count diffs)",
            "paletteSectionsVerified=" + sectionsVerified + " overworldChunksVerified=" + chunksVerified
                + " blocksVerified=" + blocksVerified + " postProcessMarksVerified=" + postProcessMarks,
            WorldgenOptimizations.summary()));
        helper.succeed();
    }

    @GameTest(maxTicks = 4000)
    public void multiSeedMultiDimensionWorldgenParity(GameTestHelper helper) {
        if (DensityProgram.THROUGHPUT) {
            helper.assertTrue(DensityProgram.ENABLED && !DensityProgram.AUDIT,
                "Density throughput requires testDensityCompiler=true and testDensityAudit=false in a separate JVM");
            helper.assertTrue(Integer.getInteger("fellesopt.testStageRadius", -1) < 0,
                "Disable stage fingerprinting during density timings");
        }
        long initialPrograms = DensityProgram.CALLS.sum();
        long initialSavings = DensityProgram.PASSES_SAVED.sum();
        long initialMerged = DensityProgram.MERGED.sum();
        var level = helper.getLevel();
        var registries = level.registryAccess();
        var noiseLookup = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE);
        var noiseSettingsReg = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS);
        var multiNoiseReg = registries.lookupOrThrow(net.minecraft.core.registries.Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
        var biomeReg = registries.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
        var containerFactory = net.minecraft.world.level.chunk.PalettedContainerFactory.create(registries);

        long[] seeds = { 0L, 123456789L, -9876543210123L };
        int[][] coords = { {0, 0}, {-17, 23}, {45, -31} };
        long totalBlocks = 0;
        long totalBiomes = 0;
        int totalChunks = 0;
        Method createNoiseChunk, doFill;

        try {
            createNoiseChunk = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "createNoiseChunk",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.StructureManager.class,
                net.minecraft.world.level.levelgen.blending.Blender.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.levelgen.NoiseSettings.class);
            createNoiseChunk.setAccessible(true);
            doFill = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "doFill",
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.chunk.ChunkAccess.class);
            doFill.setAccessible(true);
            var buildSurface = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "buildSurface",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.biome.BiomeManager.class,
                java.util.Set.class,
                net.minecraft.world.level.levelgen.material.rule.MaterialRule.class);
            buildSurface.setAccessible(true);

            var dims = List.of(
                new Object[] { "overworld",
                    noiseSettingsReg.getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD),
                    net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(
                        multiNoiseReg.getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD)) },
                new Object[] { "nether",
                    noiseSettingsReg.getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.NETHER),
                    net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(
                        multiNoiseReg.getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.NETHER)) },
                new Object[] { "end",
                    noiseSettingsReg.getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.END),
                    net.minecraft.world.level.biome.TheEndBiomeSource.create(biomeReg) }
            );

            for (Object[] dim : dims) {
                String dimName = (String) dim[0];
                @SuppressWarnings("unchecked")
                var settingsHolder = (net.minecraft.core.Holder<net.minecraft.world.level.levelgen.NoiseGeneratorSettings>) dim[1];
                var biomeSource = (net.minecraft.world.level.biome.BiomeSource) dim[2];
                var gen = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(biomeSource, settingsHolder);
                var heightAccessor = net.minecraft.world.level.LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
                var noiseSettings = settingsHolder.value().noiseSettings().clampToHeightAccessor(heightAccessor);
                var materialRule = settingsHolder.value().materialRule().value();

                for (long seed : seeds) {
                    var randomState = net.minecraft.world.level.levelgen.RandomState.create(noiseLookup, seed, settingsHolder.value());
                    long zoomSeed = net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed);

                    for (int[] xz : coords) {
                        ChunkPos pos = new ChunkPos(xz[0], xz[1]);
                        var refChunk = new net.minecraft.world.level.chunk.ProtoChunk(
                            pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                        var candChunk = new net.minecraft.world.level.chunk.ProtoChunk(
                            pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);

                        WorldgenOptimizations.setRuntimeEnabled(false);
                        gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                            level.structureManager(), refChunk).join();
                        refChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                        var biomeSetRef = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                        for (var sec : refChunk.getSections()) sec.getBiomes().getAll(biomeSetRef::add);
                        var bmRef = new net.minecraft.world.level.biome.BiomeManager(refChunk, zoomSeed);
                        var ncRef = createNoiseChunk.invoke(gen, refChunk, level.structureManager(),
                            net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                        doFill.invoke(gen, ncRef, refChunk);
                        buildSurface.invoke(gen, refChunk, ncRef, randomState, bmRef, biomeSetRef, materialRule);

                        WorldgenOptimizations.setRuntimeEnabled(true);
                        gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                            level.structureManager(), candChunk).join();
                        candChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                        var biomeSetCand = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                        for (var sec : candChunk.getSections()) sec.getBiomes().getAll(biomeSetCand::add);
                        var bmCand = new net.minecraft.world.level.biome.BiomeManager(candChunk, zoomSeed);
                        var ncCand = createNoiseChunk.invoke(gen, candChunk, level.structureManager(),
                            net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                        doFill.invoke(gen, ncCand, candChunk);
                        buildSurface.invoke(gen, candChunk, ncCand, randomState, bmCand, biomeSetCand, materialRule);

                        var refSecs = refChunk.getSections();
                        var candSecs = candChunk.getSections();
                        helper.assertTrue(refSecs.length == candSecs.length, dimName + " section count mismatch");
                        for (int s = 0; s < refSecs.length; s++) {
                            for (int y = 0; y < 16; y++) {
                                for (int z = 0; z < 16; z++) {
                                    for (int x = 0; x < 16; x++) {
                                        BlockState a = refSecs[s].getBlockState(x, y, z);
                                        BlockState b = candSecs[s].getBlockState(x, y, z);
                                        if (a != b) {
                                            helper.fail("Block mismatch dim=" + dimName + " seed=" + seed + " " + pos
                                                + " sec=" + s + " (" + x + "," + y + "," + z + ") ref=" + a + " cand=" + b);
                                        }
                                        totalBlocks++;
                                    }
                                }
                            }
                            for (int by = 0; by < 4; by++) {
                                for (int bz = 0; bz < 4; bz++) {
                                    for (int bx = 0; bx < 4; bx++) {
                                        var ba = refSecs[s].getNoiseBiome(bx, by, bz);
                                        var bb = candSecs[s].getNoiseBiome(bx, by, bz);
                                        if (!ba.equals(bb)) {
                                            helper.fail("Biome mismatch dim=" + dimName + " seed=" + seed + " " + pos
                                                + " sec=" + s + " (" + bx + "," + by + "," + bz + ") ref=" + ba + " cand=" + bb);
                                        }
                                        totalBiomes++;
                                    }
                                }
                            }
                        }
                        for (var hmType : new net.minecraft.world.level.levelgen.Heightmap.Types[] {
                            net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG,
                            net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG
                        }) {
                            var hmA = refChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                            var hmB = candChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                            helper.assertTrue(java.util.Arrays.equals(hmA, hmB),
                                "Heightmap " + hmType + " mismatch dim=" + dimName + " seed=" + seed + " " + pos);
                        }
                        totalChunks++;
                    }
                }
            }
        } catch (Throwable t) {
            WorldgenOptimizations.setRuntimeEnabled(true);
            throw new RuntimeException("multiSeedMultiDimensionWorldgenParity failed", t);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(true);
        }

        if (DensityProgram.ENABLED) {
            long calls = DensityProgram.CALLS.sum() - initialPrograms;
            long saved = DensityProgram.PASSES_SAVED.sum() - initialSavings;
            long merged = DensityProgram.MERGED.sum() - initialMerged;
            writeEvidence("density-programs.txt", List.of("duringMultiSeed calls=" + calls + " passesAvoided=" + saved + " mergedCalls=" + merged,
                DensityProgram.summary(), DensityProgram.differential()));
            helper.assertTrue(calls > 0 && saved > 0, "No fused volume path in generated chunks: " + DensityProgram.summary());
        }
        writeEvidence("multi-seed-dim-worldgen-parity.txt", List.of(
            "PASS multiSeedMultiDimensionWorldgenParity (0 block diffs, 0 biome diffs, 0 heightmap diffs)",
            "dimensions=3 (overworld, nether, end) seeds=3 chunksVerified=" + totalChunks
                + " blocksVerified=" + totalBlocks + " biomesVerified=" + totalBiomes));
        if (DensityProgram.THROUGHPUT) {
            try {
                densityThroughput(helper, coords, createNoiseChunk, doFill);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Density fill fixture failed", error);
            }
        }
        helper.succeed();
    }

    /** Synchronous Overworld noise creation and fill only. Excludes biome setup, surface, lighting and FULL. */
    private static void densityThroughput(GameTestHelper helper, int[][] coords, Method createNoiseChunk, Method doFill)
            throws ReflectiveOperationException {
        final int warmup = 4, pairs = 8;
        final long seed = 123456789L;
        var level = helper.getLevel();
        var registries = level.registryAccess();
        var noise = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE);
        var settings = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS)
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        var biomes = net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(
            registries.lookupOrThrow(net.minecraft.core.registries.Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD));
        var generator = new NoiseBasedChunkGenerator(biomes, settings);
        var height = net.minecraft.world.level.LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
        var shape = settings.value().noiseSettings().clampToHeightAccessor(height);
        var containers = net.minecraft.world.level.chunk.PalettedContainerFactory.create(registries);
        // Biome creation can leave the calling thread. It must not populate either timed sampler cache.
        var biomeState = RandomState.create(noise, seed, settings.value());
        RandomState[] states = new RandomState[2];
        long[] intercepted = new long[2];
        for (int arm = 0; arm < 2; arm++) {
            var init = new DensityProgram.FillSample(arm == 1);
            states[arm] = ScopedValue.where(DensityProgram.FillSample.CURRENT, init)
                .call(() -> RandomState.create(noise, seed, settings.value()));
            intercepted[arm] = init.intercepts;
        }
        var report = new ArrayList<String>();
        report.add("phase,pair,first,seed,fillsPerArm,blocksCompared,offNs,onNs,offInterceptsTotal,onInterceptsTotal,"
            + "offWrappers,offCalls,onWrappers,onCalls,onValues,onMerged,onPassesAvoided,offNoiseFillsPerSec,onNoiseFillsPerSec");
        for (int round = 0; round < warmup + pairs; round++) {
            ProtoChunk[][] chunks = new ProtoChunk[2][coords.length];
            for (int i = 0; i < coords.length; i++) {
                var pos = new ChunkPos(coords[i][0], coords[i][1]);
                for (int arm = 0; arm < 2; arm++) {
                    var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, containers, null);
                    generator.createBiomes(biomeState, Blender.empty(), level.structureManager(), chunk).join();
                    chunk.setPersistedStatus(ChunkStatus.BIOMES);
                    chunks[arm][i] = chunk;
                }
            }
            var off = new DensityProgram.FillSample(false);
            var on = new DensityProgram.FillSample(true);
            long[] nanos = new long[2];
            for (int step = 0; step < 2; step++) {
                int arm = (round + step) & 1;
                var sample = arm == 0 ? off : on;
                helper.assertTrue(WorldgenOptimizations.isRuntimeEnabled(), "Other worldgen hooks must stay identical");
                nanos[arm] = ScopedValue.where(DensityProgram.FillSample.CURRENT, sample).<Long, ReflectiveOperationException>call(() -> {
                    long start = System.nanoTime();
                    for (ProtoChunk chunk : chunks[arm]) {
                        var nc = createNoiseChunk.invoke(generator, chunk, level.structureManager(), Blender.empty(),
                            states[arm], shape);
                        doFill.invoke(generator, nc, chunk);
                    }
                    return System.nanoTime() - start;
                });
                intercepted[arm] += sample.intercepts;
            }
            helper.assertTrue(nanos[0] > 0 && nanos[1] > 0 && intercepted[0] > 0 && intercepted[1] > 0,
                "Missing timing or compile hook activity on a fixture owner");
            helper.assertTrue(off.wrappers == 0 && off.calls == 0, "Control retained a compiled wrapper");
            helper.assertTrue(on.wrappers == on.calls && on.calls > 0 && on.values > 0 && on.passesAvoided > 0,
                "Missing or falling back density kernels in round " + round);
            long blocks = 0;
            for (int i = 0; i < coords.length; i++) {
                var a = chunks[0][i].getSections();
                var b = chunks[1][i].getSections();
                helper.assertTrue(a.length == b.length && a.length > 0, "Mismatched section counts");
                for (int section = 0; section < a.length; section++) {
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        if (a[section].getBlockState(x, y, z) != b[section].getBlockState(x, y, z)) {
                            helper.fail("Density mismatch at " + chunks[0][i].getPos() + " section " + section
                                + " local " + x + "," + y + "," + z + " round " + round);
                        }
                        blocks++;
                    }
                }
            }
            report.add((round < warmup ? "warmup," + (round + 1) : "measure," + (round - warmup + 1))
                + ((round & 1) == 0 ? ",off," : ",on,") + seed + "," + coords.length + "," + blocks
                + "," + nanos[0] + "," + nanos[1] + "," + intercepted[0] + "," + intercepted[1]
                + "," + off.wrappers + "," + off.calls + "," + on.wrappers + "," + on.calls + "," + on.values + "," + on.merged
                + "," + on.passesAvoided + "," + (coords.length * 1.0e9 / nanos[0]) + "," + (coords.length * 1.0e9 / nanos[1]));
        }
        writeEvidence("density-throughput.csv", report);
    }

    @GameTest(maxTicks = 6000)
    public void extendedConcurrentWorldgenAndSaveReloadParity(GameTestHelper helper) {
        var level = helper.getLevel();
        var registries = level.registryAccess();
        var noiseLookup = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE);
        var noiseSettingsReg = registries.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS);
        var multiNoiseReg = registries.lookupOrThrow(net.minecraft.core.registries.Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
        var containerFactory = net.minecraft.world.level.chunk.PalettedContainerFactory.create(registries);

        var settingsHolder = noiseSettingsReg.getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD);
        var biomeSource = net.minecraft.world.level.biome.MultiNoiseBiomeSource.createFromPreset(
            multiNoiseReg.getOrThrow(net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists.OVERWORLD));
        var gen = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(biomeSource, settingsHolder);
        var heightAccessor = net.minecraft.world.level.LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
        var noiseSettings = settingsHolder.value().noiseSettings().clampToHeightAccessor(heightAccessor);
        var materialRule = settingsHolder.value().materialRule().value();
        long seed = 20261208L;
        var randomState = net.minecraft.world.level.levelgen.RandomState.create(noiseLookup, seed, settingsHolder.value());
        long zoomSeed = net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed);

        // 64 chunks across 4 distant 4x4 regions to hit diverse biomes, boundaries, caves, and aquifers.
        int[][] origins = { {0, 0}, {120, -80}, {-200, 150}, {320, 240} };
        List<ChunkPos> positions = new ArrayList<>(64);
        for (int[] o : origins) {
            for (int dx = 0; dx < 4; dx++) {
                for (int dz = 0; dz < 4; dz++) {
                    positions.add(new ChunkPos(o[0] + dx, o[1] + dz));
                }
            }
        }

        long totalBlocks = 0;
        long totalBiomes = 0;
        int multiBiomeChunks = 0;
        int nbtRoundTrips = 0;
        int concurrentTieDiffs = 0;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            var createNoiseChunk = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "createNoiseChunk",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.StructureManager.class,
                net.minecraft.world.level.levelgen.blending.Blender.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.levelgen.NoiseSettings.class);
            createNoiseChunk.setAccessible(true);
            var doFill = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "doFill",
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.chunk.ChunkAccess.class);
            doFill.setAccessible(true);
            var buildSurface = net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class.getDeclaredMethod(
                "buildSurface",
                net.minecraft.world.level.chunk.ChunkAccess.class,
                net.minecraft.world.level.levelgen.NoiseChunk.class,
                net.minecraft.world.level.levelgen.RandomState.class,
                net.minecraft.world.level.biome.BiomeManager.class,
                java.util.Set.class,
                net.minecraft.world.level.levelgen.material.rule.MaterialRule.class);
            buildSurface.setAccessible(true);

            // 1. Pre-create NoiseChunks on the server thread (avoiding ServerChunkCache main-thread deadlock when
            //    StructureManager queries neighbor chunks), then run createBiomes + doFill + buildSurface
            //    concurrently across 4 worker threads!
            WorldgenOptimizations.setRuntimeEnabled(true);
            var prepared = new ArrayList<Object[]>(positions.size());
            for (ChunkPos pos : positions) {
                var chunk = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                var nc = createNoiseChunk.invoke(gen, chunk, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                prepared.add(new Object[] { chunk, nc });
            }
            List<CompletableFuture<net.minecraft.world.level.chunk.ProtoChunk>> futures = new ArrayList<>(positions.size());
            for (Object[] pair : prepared) {
                var chunk = (net.minecraft.world.level.chunk.ProtoChunk) pair[0];
                var nc = pair[1];
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                            level.structureManager(), chunk).join();
                        chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                        var biomeSet = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                        for (var sec : chunk.getSections()) sec.getBiomes().getAll(biomeSet::add);
                        var bm = new net.minecraft.world.level.biome.BiomeManager(chunk, zoomSeed);
                        doFill.invoke(gen, nc, chunk);
                        buildSurface.invoke(gen, chunk, nc, randomState, bm, biomeSet, materialRule);
                        chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.TERRAIN);
                        return chunk;
                    } catch (Throwable t) {
                        throw new RuntimeException(t);
                    }
                }, pool));
            }
            List<net.minecraft.world.level.chunk.ProtoChunk> candChunks = new ArrayList<>(positions.size());
            for (var f : futures) candChunks.add(f.join());

            // 2. Compare every chunk bit-identically against single-threaded vanilla reference + NBT save/reload round-trip.
            WorldgenOptimizations.setRuntimeEnabled(false);
            for (int i = 0; i < positions.size(); i++) {
                ChunkPos pos = positions.get(i);
                var candChunk = candChunks.get(i);
                var refChunk = new net.minecraft.world.level.chunk.ProtoChunk(
                    pos, net.minecraft.world.level.chunk.UpgradeData.EMPTY, heightAccessor, containerFactory, null);
                gen.createBiomes(randomState, net.minecraft.world.level.levelgen.blending.Blender.empty(),
                    level.structureManager(), refChunk).join();
                refChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
                var biomeSetRef = new java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>>();
                for (var sec : refChunk.getSections()) sec.getBiomes().getAll(biomeSetRef::add);
                if (biomeSetRef.size() > 1) multiBiomeChunks++;
                var bmRef = new net.minecraft.world.level.biome.BiomeManager(refChunk, zoomSeed);
                var ncRef = createNoiseChunk.invoke(gen, refChunk, level.structureManager(),
                    net.minecraft.world.level.levelgen.blending.Blender.empty(), randomState, noiseSettings);
                doFill.invoke(gen, ncRef, refChunk);
                buildSurface.invoke(gen, refChunk, ncRef, randomState, bmRef, biomeSetRef, materialRule);
                refChunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.TERRAIN);

                var refSecs = refChunk.getSections();
                var candSecs = candChunk.getSections();
                helper.assertTrue(refSecs.length == candSecs.length, "Concurrent parity section count mismatch at " + pos);
                for (int s = 0; s < refSecs.length; s++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                BlockState a = refSecs[s].getBlockState(x, y, z);
                                BlockState b = candSecs[s].getBlockState(x, y, z);
                                if (a != b) {
                                    helper.fail("Concurrent block mismatch at " + pos + " sec=" + s
                                        + " (" + x + "," + y + "," + z + ") ref=" + a + " cand=" + b);
                                }
                                totalBlocks++;
                            }
                        }
                    }
                    for (int by = 0; by < 4; by++) {
                        for (int bz = 0; bz < 4; bz++) {
                            for (int bx = 0; bx < 4; bx++) {
                                var ba = refSecs[s].getNoiseBiome(bx, by, bz);
                                var bb = candSecs[s].getNoiseBiome(bx, by, bz);
                                if (!ba.equals(bb)) {
                                    if (concurrentTieDiffs < 5) {
                                        System.out.println("[PARITY-BIOME-DIFF] " + pos + " sec=" + s
                                            + " (" + bx + "," + by + "," + bz + ") ref=" + ba.getRegisteredName()
                                            + " cand=" + bb.getRegisteredName());
                                    }
                                    concurrentTieDiffs++;
                                }
                                totalBiomes++;
                            }
                        }
                    }
                }
                for (var hmType : new net.minecraft.world.level.levelgen.Heightmap.Types[] {
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG,
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG
                }) {
                    var hmA = refChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                    var hmB = candChunk.getOrCreateHeightmapUnprimed(hmType).getRawData();
                    helper.assertTrue(java.util.Arrays.equals(hmA, hmB),
                        "Concurrent heightmap " + hmType + " mismatch at " + pos);
                }

                // 3. Save & reload NBT round-trip on every 4th chunk (16 chunks) verifying WG-18 single-value sections!
                if ((i & 3) == 0) {
                    var savedCand = net.minecraft.world.level.chunk.storage.SerializableChunkData.copyOf(level, candChunk).write();
                    var parsedCand = net.minecraft.world.level.chunk.storage.SerializableChunkData.parse(heightAccessor, containerFactory, savedCand);
                    helper.assertTrue(parsedCand != null, "Parsed SerializableChunkData was null at " + pos);
                    var reloaded = parsedCand.read(level, level.getPoiManager(),
                        new net.minecraft.world.level.chunk.storage.RegionStorageInfo("parity", level.dimension(), "chunk"), pos);
                    var relSecs = reloaded.getSections();
                    for (int s = 0; s < refSecs.length; s++) {
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                for (int x = 0; x < 16; x++) {
                                    if (refSecs[s].getBlockState(x, y, z) != relSecs[s].getBlockState(x, y, z)) {
                                        helper.fail("Save/reload block mismatch at " + pos + " sec=" + s
                                            + " (" + x + "," + y + "," + z + ")");
                                    }
                                }
                            }
                        }
                    }
                    nbtRoundTrips++;
                }
            }
        } catch (Throwable t) {
            WorldgenOptimizations.setRuntimeEnabled(true);
            throw new RuntimeException("extendedConcurrentWorldgenAndSaveReloadParity failed", t);
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(true);
            pool.shutdownNow();
        }

        // Vanilla RTree ThreadLocal lastResult tie-breaks on exact overlapping parameter boundaries are expected to
        // be ultra-rare (< 0.01% of 98,304 biome quarts); fail if more than 16 quarts out of 98,304 differ.
        helper.assertTrue(concurrentTieDiffs <= 16,
            "Too many concurrent biome diffs (" + concurrentTieDiffs + " / " + totalBiomes + ")");

        writeEvidence("extended-concurrent-save-reload-parity.txt", List.of(
            "PASS extendedConcurrentWorldgenAndSaveReloadParity (0 block diffs, 0 heightmap diffs, 0 NBT reload diffs)",
            "chunksVerified=" + positions.size() + " multiBiomeChunks=" + multiBiomeChunks
                + " nbtRoundTrips=" + nbtRoundTrips + " blocksVerified=" + totalBlocks
                + " biomesVerified=" + totalBiomes + " concurrentRTreeTieDiffs=" + concurrentTieDiffs));
        helper.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void advancementTriggerIndexParity(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var player = helper.makeMockServerPlayerInLevel();
        try {
            var advancements = player.getAdvancements();
            var advMgr = server.getAdvancements();
            var diamondAdv = advMgr.get(Identifier.withDefaultNamespace("story/mine_diamond"));
            var stoneAdv = advMgr.get(Identifier.withDefaultNamespace("story/mine_stone"));
            var recipeAdv = advMgr.get(Identifier.withDefaultNamespace("recipes/tools/diamond_pickaxe"));
            helper.assertTrue(diamondAdv != null && stoneAdv != null && recipeAdv != null,
                "Expected vanilla story/recipe advancements to exist");

            long invBefore = dev.felle.optimizations.sim.AdvancementTriggerIndex.inventoryIndexedCalls();
            long recBefore = dev.felle.optimizations.sim.AdvancementTriggerIndex.recipeIndexedCalls();

            // 1. Single-item InventoryChangeTrigger: empty stack must not award, diamond must award, cobblestone must not award diamond
            player.getInventory().setItem(0, ItemStack.EMPTY);
            net.minecraft.advancements.triggers.CriteriaTriggers.INVENTORY_CHANGED.trigger(player, player.getInventory(), ItemStack.EMPTY);
            helper.assertTrue(!advancements.getOrStartProgress(diamondAdv).isDone(),
                "Empty stack must not award story/mine_diamond");

            ItemStack diamond = new ItemStack(Items.DIAMOND);
            player.getInventory().setItem(0, diamond);
            net.minecraft.advancements.triggers.CriteriaTriggers.INVENTORY_CHANGED.trigger(player, player.getInventory(), diamond);
            helper.assertTrue(advancements.getOrStartProgress(diamondAdv).isDone(),
                "Diamond pickup must award story/mine_diamond through indexed path");
            helper.assertTrue(!advancements.getOrStartProgress(stoneAdv).isDone(),
                "Diamond pickup must not award unrelated story/mine_stone");

            // 2. Revoke and re-award must invalidate/rebuild index cleanly
            for (String crit : diamondAdv.value().criteria().keySet()) {
                advancements.revoke(diamondAdv, crit);
            }
            helper.assertTrue(!advancements.getOrStartProgress(diamondAdv).isDone(), "Revoke must clear progress");
            net.minecraft.advancements.triggers.CriteriaTriggers.INVENTORY_CHANGED.trigger(player, player.getInventory(), diamond);
            helper.assertTrue(advancements.getOrStartProgress(diamondAdv).isDone(),
                "Re-trigger after revoke must award story/mine_diamond again");

            // 3. RecipeUnlockedTrigger: matching recipe awards, non-matching does not, revoke+re-trigger awards again
            for (String crit : recipeAdv.value().criteria().keySet()) {
                advancements.revoke(recipeAdv, crit);
            }
            var pickaxeKey = ResourceKey.create(Registries.RECIPE, Identifier.withDefaultNamespace("diamond_pickaxe"));
            var swordKey = ResourceKey.create(Registries.RECIPE, Identifier.withDefaultNamespace("diamond_sword"));
            var pickaxeRecipe = server.getRecipeManager().byKey(pickaxeKey).orElseThrow();
            var swordRecipe = server.getRecipeManager().byKey(swordKey).orElseThrow();
            net.minecraft.advancements.triggers.CriteriaTriggers.RECIPE_UNLOCKED.trigger(player, swordRecipe);
            helper.assertTrue(!advancements.getOrStartProgress(recipeAdv).isDone(),
                "Unrelated recipe unlock must not award recipes/tools/diamond_pickaxe");
            net.minecraft.advancements.triggers.CriteriaTriggers.RECIPE_UNLOCKED.trigger(player, pickaxeRecipe);
            helper.assertTrue(advancements.getOrStartProgress(recipeAdv).isDone(),
                "Matching recipe unlock must award recipes/tools/diamond_pickaxe through indexed path");
            for (String crit : recipeAdv.value().criteria().keySet()) {
                advancements.revoke(recipeAdv, crit);
            }
            net.minecraft.advancements.triggers.CriteriaTriggers.RECIPE_UNLOCKED.trigger(player, pickaxeRecipe);
            helper.assertTrue(advancements.getOrStartProgress(recipeAdv).isDone(),
                "Re-trigger after revoke must award recipes/tools/diamond_pickaxe again");

            long invDelta = dev.felle.optimizations.sim.AdvancementTriggerIndex.inventoryIndexedCalls() - invBefore;
            long recDelta = dev.felle.optimizations.sim.AdvancementTriggerIndex.recipeIndexedCalls() - recBefore;
            helper.assertTrue(invDelta >= 3 && recDelta >= 3,
                "Expected indexed advancement triggers to execute (inv=" + invDelta + ", rec=" + recDelta + ")");
            writeEvidence("advancement-trigger-index-parity.txt", List.of(
                "PASS advancementTriggerIndexParity (invCalls=" + invDelta + ", recipeCalls=" + recDelta
                    + ", lazySkips=" + dev.felle.optimizations.sim.AdvancementTriggerIndex.lazyContextSkips() + ")"));
        } finally {
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }

    @GameTest
    @SuppressWarnings("removal")
    public void fastPoseAndBlockTraverseParity(GameTestHelper helper) {
        // 1. Verify BlockGetter.forEachBlockIntersectedBetween matches exact block visits, order, and step index
        //    across zero-move, same-cell move, boundary crossing, diagonal move, and early abort.
        net.minecraft.world.phys.Vec3[] pairs = {
            new net.minecraft.world.phys.Vec3(10.2, 64.1, 10.2), new net.minecraft.world.phys.Vec3(10.25, 64.15, 10.25),
            new net.minecraft.world.phys.Vec3(10.4, 64.2, 10.4), new net.minecraft.world.phys.Vec3(10.35, 64.18, 10.45),
            new net.minecraft.world.phys.Vec3(10.2, 64.1, 10.2), new net.minecraft.world.phys.Vec3(11.8, 64.9, 10.7),
            new net.minecraft.world.phys.Vec3(-3.3, 64.1, -5.7), new net.minecraft.world.phys.Vec3(-3.35, 64.15, -5.68),
        };
        for (int i = 0; i < pairs.length; i += 2) {
            var from = pairs[i];
            var to = pairs[i + 1];
            var endBox = new AABB(to.x - 0.3, to.y, to.z - 0.3, to.x + 0.3, to.y + 1.8, to.z + 0.3).deflate(1.0E-5);
            var visited = new ArrayList<String>();
            boolean ok = net.minecraft.world.level.BlockGetter.forEachBlockIntersectedBetween(from, to, endBox, (pos, step) -> {
                visited.add(pos.getX() + "," + pos.getY() + "," + pos.getZ() + "@" + step);
                return true;
            });
            helper.assertTrue(ok && !visited.isEmpty(), "forEachBlockIntersectedBetween must visit blocks for case " + i);
            // Verify early-stop returns false immediately on first block
            int[] stopCount = {0};
            boolean stopped = net.minecraft.world.level.BlockGetter.forEachBlockIntersectedBetween(from, to, endBox, (pos, step) -> {
                stopCount[0]++;
                return false;
            });
            helper.assertTrue(!stopped && stopCount[0] == 1, "Early-stop must return false after 1 visit");
        }

        // 2. Verify FastPlayerPoseMixin sets exact poses in open air, 1.5-block ceiling (CROUCHING), and 1-block tunnel (SWIMMING).
        var level = helper.getLevel();
        var server = level.getServer();
        var player = helper.makeMockServerPlayerInLevel();
        try {
            BlockPos base = helper.absolutePos(new BlockPos(2, 2, 2));
            // Clear 3x4x3 area
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = 0; dy <= 3; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        level.setBlock(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
            level.setBlock(base.below(), Blocks.STONE.defaultBlockState(), 3);
            player.setPos(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            Method updatePose = net.minecraft.world.entity.player.Player.class.getDeclaredMethod("updatePlayerPose");
            updatePose.setAccessible(true);

            // Open air -> STANDING
            updatePose.invoke(player);
            helper.assertTrue(player.getPose() == net.minecraft.world.entity.Pose.STANDING,
                "Expected STANDING in open air, got " + player.getPose());

            // 1.5-block ceiling (block at y+2 with slab at y+1? Put solid block at y+2 -> only 2 blocks headroom fits;
            // put upper slab at y+1 -> 1.5m headroom fits CROUCHING (1.5m) wait: block at y+1.5 via bottom slab at y+1?
            // Bottom slab at y+1 gives 1.0..1.5 blocked -> only 1.0m headroom -> SWIMMING!
            // Top slab at y+1 gives 1.5..2.0 blocked -> 1.5m headroom -> CROUCHING!)
            level.setBlock(base.above(1), Blocks.STONE_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP), 3);
            updatePose.invoke(player);
            helper.assertTrue(player.getPose() == net.minecraft.world.entity.Pose.CROUCHING,
                "Expected CROUCHING under 1.5m ceiling, got " + player.getPose());

            // Full block at y+1 -> 1.0m tunnel -> SWIMMING
            level.setBlock(base.above(1), Blocks.STONE.defaultBlockState(), 3);
            updatePose.invoke(player);
            helper.assertTrue(player.getPose() == net.minecraft.world.entity.Pose.SWIMMING,
                "Expected SWIMMING under 1.0m ceiling, got " + player.getPose());

            // Restore open air -> back to STANDING
            level.setBlock(base.above(1), Blocks.AIR.defaultBlockState(), 3);
            updatePose.invoke(player);
            helper.assertTrue(player.getPose() == net.minecraft.world.entity.Pose.STANDING,
                "Expected STANDING again after removing ceiling, got " + player.getPose());
            writeEvidence("fast-pose-traverse-parity.txt", List.of("PASS fastPoseAndBlockTraverseParity"));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Failed to invoke updatePlayerPose", e);
        } finally {
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }

    private static CompletableFuture<Void> flushLightAsync(
        net.minecraft.server.level.ThreadedLevelLightEngine threaded, List<LevelChunk> ring
    ) {
        threaded.tryScheduleUpdate();
        CompletableFuture<?>[] waits = new CompletableFuture<?>[ring.size()];
        for (int i = 0; i < ring.size(); i++) {
            ChunkPos p = ring.get(i).getPos();
            waits[i] = threaded.waitForPendingTasks(p.x(), p.z());
        }
        return CompletableFuture.allOf(waits);
    }

    private static byte[] encodeLightData(ClientboundLightUpdatePacketData data) {
        var buf = Unpooled.buffer();
        try {
            ClientboundLightUpdatePacketData.STREAM_CODEC.encode(buf, data);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } finally {
            buf.release();
        }
    }

    private static byte[] encodeSectionBytes(ClientboundLevelChunkPacketData data) {
        var buf = data.getReadBuffer();
        try {
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } finally {
            buf.release();
        }
    }

    private static List<AABB> collectCollisionBoxes(ServerLevel level, AABB box, boolean suffocating) {
        List<AABB> out = new ArrayList<>();
        var it = new BlockCollisions<>(level, CollisionContext.empty(), box, suffocating, (pos, shape) -> shape);
        while (it.hasNext()) {
            VoxelShape s = it.next();
            out.addAll(s.toAabbs());
        }
        return out;
    }

    private static int collectCount(ServerLevel level, AABB box) {
        int c = 0;
        var it = new BlockCollisions<>(level, CollisionContext.empty(), box, false, (pos, shape) -> shape);
        while (it.hasNext()) {
            it.next();
            c++;
        }
        return c;
    }
}
