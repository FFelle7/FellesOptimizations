package dev.felle.optimizations.render.gpu;

import static dev.felle.optimizations.TestSupport.check;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3f;

/** Real model and item uploads, LRU and fenced queue. No rendering device or transformed class required. */
public final class GpuModelPartMeshCacheChecks {
    private GpuModelPartMeshCacheChecks() {}

    public static void main(String[] args) {
        TestSupport t = new TestSupport("GpuModelPartMeshCache");
        register(t);
        t.finish();
    }

    private static final class Buffer implements GpuBuffer {
        final long bytes;
        final int usage;
        int closes;
        Buffer(long bytes, int usage) { this.bytes = bytes; this.usage = usage; }
        @Override public long size() { return bytes; }
        @Override public int usage() { return usage; }
        @Override public boolean isClosed() { return closes != 0; }
        @Override public GpuBufferSlice.MappedView map(long offset, long size, boolean read, boolean write) {
            throw new AssertionError("Unexpected map");
        }
        @Override public void close() { check(++closes == 1, "Duplicate buffer close"); }
    }

    private static final class InjectedFailure extends RuntimeException {}

    private static final class Fixture implements GpuModelPartMeshCache.MeshSource, GpuItemMeshCache.BufferFactory,
            FencedInstanceRing.BufferOps, AutoCloseable {
        final FencedInstanceRing ring = new FencedInstanceRing("mesh-test", 2, 1024, this);
        final GpuModelPartMeshCache cache = new GpuModelPartMeshCache(ring, this);
        final GpuItemMeshCache items = new GpuItemMeshCache(ring, this);
        final List<Buffer> allocated = new ArrayList<>();
        final ModelPart.Cube face = new ModelPart.Cube(0, 0, 0, 0, 0, 1, 1, 1,
                0, 0, 0, false, 16, 16, EnumSet.of(Direction.NORTH));
        int quads, fences, closedFences, failFenceNumber;
        boolean signal, failIndex, failFence, failVertex;
        boolean nullFence, failClose, failAfterClose, failAllocate, failWrite;

        @Override public List<ModelPart.Cube> cubes(ModelPart part) {
            return Collections.nCopies(quads, face);
        }
        Buffer buffer(int bytes, int usage) {
            var result = new Buffer(bytes, usage | GpuBuffer.USAGE_COPY_DST);
            allocated.add(result);
            return result;
        }
        @Override public GpuBuffer vertexBuffer(ByteBuffer data) {
            if (failVertex) throw new InjectedFailure();
            check(data.remaining() == quads * 144, "Vertex stride");
            return buffer(data.remaining(), GpuBuffer.USAGE_VERTEX);
        }
        @Override public GpuBuffer indexBuffer(ByteBuffer data) {
            if (failIndex) throw new InjectedFailure();
            check(data.order() == ByteOrder.nativeOrder() && data.remaining() % 12 == 0, "Index layout");
            var view = data.asShortBuffer();
            int[] offsets = {0, 1, 2, 2, 3, 0};
            for (int q = 0; view.hasRemaining(); q++) {
                for (int offset : offsets) check(Short.toUnsignedInt(view.get()) == q * 4 + offset, "Index changed");
            }
            return buffer(data.remaining(), GpuBuffer.USAGE_INDEX);
        }
        @Override public GpuBuffer create(java.util.function.Supplier<String> label, int usage, ByteBuffer data) {
            if ((usage & GpuBuffer.USAGE_INDEX) != 0) return indexBuffer(data);
            if (failVertex) throw new InjectedFailure();
            check(data.remaining() == quads * 96 && (usage & GpuBuffer.USAGE_VERTEX) != 0, "Item stride");
            return buffer(data.remaining(), usage);
        }
        @Override public GpuFence createFence() {
            if (nullFence) return null;
            if (failFence || fences + 1 == failFenceNumber) throw new InjectedFailure();
            fences++;
            return new GpuFence() {
                @Override public boolean awaitCompletion(long timeout) { return signal; }
                @Override public void close() { closedFences++; }
            };
        }
        @Override public boolean isSignaled(GpuFence fence) { return fence.awaitCompletion(0L); }
        @Override public void closeFence(GpuFence fence) { fence.close(); }
        @Override public void closeBuffer(GpuBuffer buffer) {
            if (failClose) throw new InjectedFailure();
            buffer.close();
            if (failAfterClose) throw new InjectedFailure();
        }
        @Override public GpuBuffer allocate(String label, long bytes) {
            if (failAllocate) throw new InjectedFailure();
            return buffer(Math.toIntExact(bytes), GpuBuffer.USAGE_VERTEX);
        }
        @Override public void write(GpuBufferSlice slice, ByteBuffer data) {
            if (failWrite) throw new InjectedFailure();
            throw new AssertionError("Unexpected ring write");
        }
        @Override public void close() {
            cache.close();
            items.close();
            ring.close();
            check(cache.staticGpuBytes() == 0 && items.staticGpuBytes() == 0
                    && ring.totalReservedBytes() == 0, "Leaked byte charge");
            check(fences == closedFences, "Leaked fence");
            for (Buffer buffer : allocated) check(buffer.closes == 1, "Leaked buffer");
        }
        GpuModelPartMeshCache.MeshEntry add(int count, long frame, boolean mayEvict) {
            quads = count;
            return cache.getOrBuild(new ModelPart(List.of(), Map.of()), frame, mayEvict);
        }
        GpuItemMeshCache.MeshEntry item(int count, long frame, boolean mayEvict) {
            quads = count;
            var quad = new BakedQuad(new Vector3f(), new Vector3f(1, 0, 0), new Vector3f(1, 1, 0),
                    new Vector3f(0, 1, 0), 0, 0, 0, 0, Direction.NORTH, null);
            return items.uploadValidated(List.copyOf(Collections.nCopies(count, quad)),
                    null, null, List.of(), frame, mayEvict, null);
        }
        void fail(int count) {
            try {
                add(count, 2, true);
                throw new AssertionError("Injected failure did not propagate");
            } catch (InjectedFailure expected) {
                // Preserve caller-owned error handling.
            }
        }
        void populate() {
            for (int i = 0; i < 6; i++) check(add(4000, 1, true) != null, "Seed mesh");
            check(cache.staticGpuBytes() == 24000L * 144 + 4000L * 12, "Seed footprint");
        }
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Injected failure did not propagate");
        } catch (InjectedFailure expected) {
            // The caller must retain ownership on failure.
        }
    }

    public static void register(TestSupport t) {
        t.test("recovering an interrupted frame keeps the next extraction pending until its own finish", () -> {
            try (var f = new Fixture()) {
                var renderer = new GpuInstancedParticleRenderer(f.ring);
                renderer.beginFrame();
                var slot = GpuInstancedParticleRenderer.class.getDeclaredField("activeSlot");
                slot.setAccessible(true);
                slot.set(renderer, f.ring.reserveFreeSlot(1));
                var state = new QuadParticleRenderState();
                DirectPackedParticleBridge.register(state, null, null, null, null, null, 0f);
                var pending = DirectPackedParticleBridge.get(state);
                try {
                    renderer.beginFrame();
                    check(pending != null && DirectPackedParticleBridge.get(state) == pending
                            && f.ring.busySlotCount() == 0, "New extraction cleared during previous slot cleanup");
                } finally {
                    renderer.finishFrame();
                }
                check(DirectPackedParticleBridge.get(state) == null, "Pending extraction escaped frame");
            }
        });
        t.test("ordinary model batches carry their mesh generation even with base instance disabled", () -> {
            try (var f = new Fixture()) {
                var mesh = f.add(1, 1, true);
                var draw = new GpuInstancedModelRenderer.DrawSlice(null, null, mesh, 0, 1);
                var batch = new GpuInstancedModelRenderer.PreparedBatch(1, List.of(draw), 1);
                check(batch.baseGeneration == 0 && batch.meshGeneration == f.cache.generation(), "Missing generation");
                f.cache.invalidateGeneration(2);
                check(batch.meshGeneration != f.cache.generation(), "Stale batch still current");
            }
        });
        t.test("ordered and mixed-phase particle groups cannot use a single GPU pipeline", () -> {
            var state = new QuadParticleRenderState();
            var solid = new QuadParticleFeatureRenderer.Submit(state, false);
            var translucent = new QuadParticleFeatureRenderer.Submit(state, true);
            check(!GpuInstancedParticleRenderer.canBatch(List.of(), false)
                    && !GpuInstancedParticleRenderer.canBatch(List.of(solid), true)
                    && !GpuInstancedParticleRenderer.canBatch(List.of(translucent, solid), false)
                    && !GpuInstancedParticleRenderer.canBatch(List.of(solid, solid, translucent), false),
                    "Admitted unsupported particle group");
            check(GpuInstancedParticleRenderer.canBatch(List.of(solid, solid), false)
                    && GpuInstancedParticleRenderer.canBatch(List.of(translucent), false), "Rejected uniform group");
            var pipeline = new CompiledRenderPipeline() {
                boolean closed;
                @Override public boolean isClosed() { return closed; }
                @Override public void close() { closed = true; }
            };
            check(!GpuInstancedParticleRenderer.usable(null) && GpuInstancedParticleRenderer.usable(pipeline),
                    "Missing pipeline admitted");
            pipeline.close();
            check(!GpuInstancedParticleRenderer.usable(pipeline), "Closed pipeline admitted");
        });
        t.test("partial particle quad upload releases its candidate and failed frame writes cannot draw", () -> {
            try (var f = new Fixture()) {
                var vertex = f.buffer(64, GpuBuffer.USAGE_VERTEX);
                expectFailure(() -> GpuInstancedParticleRenderer.completeQuad(vertex, () -> { throw new InjectedFailure(); }));
                check(vertex.closes == 1, "Leaked unpublished particle vertices");
                var renderer = new GpuInstancedParticleRenderer(f.ring);
                renderer.beginFrame();
                var slot = GpuInstancedParticleRenderer.class.getDeclaredField("activeSlot");
                var count = GpuInstancedParticleRenderer.class.getDeclaredField("frameParticleCount");
                var uploaded = GpuInstancedParticleRenderer.class.getDeclaredField("frameUploaded");
                slot.setAccessible(true);
                count.setAccessible(true);
                uploaded.setAccessible(true);
                slot.set(renderer, f.ring.reserveFreeSlot(1));
                count.setInt(renderer, 1);
                f.failWrite = true;
                expectFailure(renderer::uploadFrame);
                check(renderer.disabledByError() && !uploaded.getBoolean(renderer) && !renderer.uploadFrame()
                        && renderer.instanceBytesUploaded() == 0 && f.ring.busySlotCount() == 0
                        && f.fences == 0, "Failed particle upload published or retried");
                renderer.finishFrame();
            }
        });
        t.test("a resize fault after closing the old handle cannot revive it for a smaller request", () -> {
            try (var f = new Fixture(); var ring = new FencedInstanceRing("resize", 1, 65536, f)) {
                var first = ring.acquireSlot(128, 1);
                var original = first.buffer();
                ring.abandon(first);
                f.failAfterClose = true;
                expectFailure(() -> ring.acquireSlot(32768, 2));
                f.failAfterClose = false;
                check(original.isClosed() && ring.activeBufferBytes() == 0 && ring.busySlotCount() == 0,
                        "Closed buffer still resident");
                var second = ring.acquireSlot(128, 3);
                check(second.buffer() != original && !second.buffer().isClosed(), "Reused a closed buffer");
                ring.abandon(second);
            }
        });
        t.test("failed draw fence leaves the slot busy through a retry and until completion", () -> {
            try (var f = new Fixture()) {
                var slot = f.ring.acquireSlot(128, 1);
                var other = f.ring.reserveFreeSlot(1);
                f.failFence = true;
                expectFailure(() -> f.ring.commitAndFence(slot, 1));
                check(f.ring.busySlotCount() == 2 && f.ring.reserveFreeSlot(2) == null
                        && !f.ring.ensureSlotCapacity(slot, 128), "Unfenced slot reused");
                try {
                    f.ring.abandon(slot);
                    throw new AssertionError("Submitted slot abandoned");
                } catch (IllegalStateException expected) {
                    check(f.ring.busySlotCount() == 2, "Abandon lost ownership");
                }
                f.failFence = false;
                f.ring.commitAndFence(slot, 1);
                check(f.ring.reserveFreeSlot(3) == null && f.fences == 1, "Early reuse after retry");
                f.signal = true;
                check(f.ring.reserveFreeSlot(4) == slot && f.closedFences == 1, "Retry never drained");
                f.ring.abandon(other);
                f.ring.abandon(slot);
            }
        });
        t.test("missing fences cannot publish a submission or retire a live buffer", () -> {
            try (var f = new Fixture()) {
                var slot = f.ring.acquireSlot(128, 1);
                var mesh = f.add(1, 1, true);
                f.nullFence = true;
                try {
                    f.ring.commitAndFence(slot, 1);
                    throw new AssertionError("Null submission fence accepted");
                } catch (NullPointerException expected) {
                    check(f.ring.busySlotCount() == 1, "Unprotected slot released");
                }
                try {
                    f.cache.invalidateGeneration(2);
                    throw new AssertionError("Null retirement fence accepted");
                } catch (NullPointerException expected) {
                    f.ring.poll(3);
                    check(f.cache.entries() == 1 && !mesh.vertexBuffer.isClosed()
                            && f.ring.retiredCount() == 0, "Missing fence treated as completion");
                }
                f.nullFence = false;
                f.ring.commitAndFence(slot, 1);
                f.cache.invalidateGeneration(4);
            }
        });
        t.test("allocation and retirement cleanup retries preserve charges and never reclose a fence", () -> {
            try (var f = new Fixture()) {
                f.failAllocate = true;
                expectFailure(() -> f.ring.acquireSlot(128, 1));
                check(f.ring.busySlotCount() == 0 && f.ring.activeBufferBytes() == 0, "Leaked reservation");
                var mesh = f.add(1, 1, true);
                f.cache.invalidateGeneration(2);
                f.signal = f.failClose = true;
                expectFailure(() -> f.ring.poll(3));
                check(f.ring.retiredBytes() == 144 && !mesh.vertexBuffer.isClosed()
                        && f.closedFences == 1, "Lost buffer or fence");
                f.failClose = false;
                f.ring.poll(4);
                check(f.ring.retiredBytes() == 0 && mesh.vertexBuffer.isClosed()
                        && f.closedFences == 1, "Retry reused a closed fence");
            }
        });
        t.test("auxiliary model cache hits cannot remove a pending main-frame pin", () -> {
            try (var f = new Fixture()) {
                var mesh = f.add(4000, 1, true);
                for (int i = 1; i < 6; i++) check(f.add(4000, 1, true) != null, "Seed mesh");
                check(f.cache.getOrBuild(mesh.part, 23, false) == mesh, "Auxiliary model lookup");
                check(f.add(4700, 1, true) == null && f.cache.evictions() == 0, "Main pin lost");
            }
        });
        t.test("item index growth fits the exact hard limit and auxiliary hits preserve pinned meshes", () -> {
            try (var f = new Fixture()) {
                var mesh = f.item(4000, 1, true);
                for (int i = 1; i < 6; i++) check(f.item(4000, 1, true) != null, "Seed item");
                check(f.item(7744, 1, true) != null && f.items.evictions() == 0
                        && f.items.staticGpuBytes() == GpuItemMeshCache.MAX_STATIC_GPU_BYTES
                        && f.ring.retiredBytes() == 4096L * 12, "Item index growth double charged");
                check(f.items.getOrBuild(mesh.sourceKey, true, 23, false, null) == mesh, "Auxiliary item lookup");
                check(f.item(1, 1, true) == null && f.item(1, 2, false) == null && f.items.evictions() == 0,
                        "Overwrote main pin or evicted from an auxiliary lane");
                f.failFence = true;
                expectFailure(() -> f.item(1, 2, true));
                check(f.items.entryCount() == 7 && f.items.evictions() == 0
                        && f.items.staticGpuBytes() == GpuItemMeshCache.MAX_STATIC_GPU_BYTES, "Lost unfenced item");
                f.failFence = false;
                check(f.item(1, 2, true) != null && f.items.evictions() == 1, "Item eviction retry failed");
            }
        });
        t.test("item index allocation and fence faults retain the published buffer and release the candidate", () -> {
            try (var f = new Fixture()) {
                var mesh = f.item(1, 1, true);
                var old = f.items.sharedIndexBuffer();
                f.failIndex = true;
                expectFailure(() -> f.item(65, 2, true));
                f.failIndex = false;
                f.failFence = true;
                expectFailure(() -> f.item(65, 3, true));
                f.signal = true;
                f.ring.poll(4);
                check(!old.isClosed() && f.items.sharedIndexBuffer() == old && f.fences == 0
                        && f.items.staticGpuBytes() == 96 + 64 * 12 && f.allocated.getLast().closes == 1,
                        "Published a partial replacement or lost the old index buffer");
                check(f.items.getOrBuild(mesh.sourceKey, true, 4, true, null) == mesh, "Original mesh missing");
                f.failFence = false;
                check(f.item(65, 5, true) != null && f.fences == 1, "Cannot retry index replacement");
                f.ring.poll(6);
                check(old.isClosed() && !f.items.sharedIndexBuffer().isClosed(), "Wrong item buffer retired");
            }
        });
        t.test("partial item reload blocks stale lookups and transfers each mesh exactly once", () -> {
            try (var f = new Fixture()) {
                var first = f.item(1, 1, true);
                var second = f.item(2, 1, true);
                var third = f.item(3, 1, true);
                f.failFenceNumber = 2;
                expectFailure(() -> f.items.invalidateGeneration(2));
                check(first.retired && !second.retired && !third.retired && f.items.entryCount() == 2
                        && f.items.staticGpuBytes() == 5 * 96 + 64 * 12 && f.ring.retiredBytes() == 96,
                        "Partial transfer lost its charge");
                var reason = new GpuItemMeshCache.RejectReason[1];
                check(f.items.getOrBuild(second.sourceKey, true, 3, true, reason) == null
                        && reason[0] == GpuItemMeshCache.RejectReason.STALE_GENERATION
                        && f.items.getOrBuild(third.sourceKey, true, 3, false, reason) == null,
                        "Stale item returned during interrupted reload");
                f.signal = true;
                f.ring.poll(3);
                check(first.vertexBuffer.isClosed() && !second.vertexBuffer.isClosed()
                        && !third.vertexBuffer.isClosed(), "Unexpected buffer release");
                f.failFenceNumber = 0;
                f.items.invalidateGeneration(4);
                f.ring.poll(5);
                check(f.fences == 3 && second.vertexBuffer.isClosed() && third.vertexBuffer.isClosed()
                        && f.items.entryCount() == 0 && f.items.staticGpuBytes() == 64 * 12,
                        "Reload retry did not retain only the shared indices");
            }
        });
        t.test("net growth fits although charging the entire replacement again would reject", () -> {
            try (var f = new Fixture()) {
                f.populate();
                check(f.add(4200, 2, false) != null && f.cache.evictions() == 0, "Unnecessary fallback");
                check(f.cache.staticGpuBytes() == 28200L * 144 + 8000L * 12, "Double charge");
                check(f.ring.retiredBytes() == 48000 && f.fences == 1, "Old IBO not fenced once");
            }
        });
        t.test("VBO alone fits but growth requires an unpinned main-lane eviction", () -> {
            try (var f = new Fixture()) {
                f.populate();
                long live = f.cache.staticGpuBytes();
                var previous = f.cache.sharedQuadIbo();
                check(live + 4700L * 144 <= GpuModelPartMeshCache.MAX_STATIC_GPU_BYTES, "Bad fixture");
                check(f.add(4700, 1, true) == null && f.add(4700, 2, false) == null, "Pinned or auxiliary bypass");
                check(f.cache.staticGpuBytes() == live && f.cache.entries() == 6 && f.cache.evictions() == 0
                        && f.allocated.size() == 7 && f.fences == 0, "Speculative allocation or retirement");
                check(f.add(4700, 2, true) != null && f.cache.evictions() == 1, "Wrong eviction count");
                check(f.cache.staticGpuBytes() == 24700L * 144 + 8000L * 12
                        && f.cache.peakStaticGpuBytes() <= GpuModelPartMeshCache.MAX_STATIC_GPU_BYTES, "Budget exceeded");
                check(f.ring.retiredBytes() == 4000L * (144 + 12), "Retirement footprint");
                f.ring.poll(3);
                check(!previous.isClosed() && !f.cache.sharedQuadIbo().isClosed(), "Premature release");
                f.signal = true;
                f.ring.poll(4);
                check(previous.isClosed() && !f.cache.sharedQuadIbo().isClosed() && f.ring.retiredBytes() == 0,
                        "Retired the active IBO");
            }
        });
        t.test("failed replacement preserves a usable old index buffer and a retry fences it once", () -> {
            try (var f = new Fixture()) {
                var entry = f.add(1, 1, true);
                var old = f.cache.sharedQuadIbo();
                long live = 144 + 256 * 12;
                f.failIndex = true;
                f.fail(257);
                f.signal = true;
                f.ring.poll(3);
                check(f.cache.sharedQuadIbo() == old && !old.isClosed() && f.fences == 0, "Stale published handle");
                check(f.cache.staticGpuBytes() == live && f.cache.peakStaticGpuBytes() == live
                        && f.cache.uploads() == 1 && f.cache.entries() == 1, "Partial publication");
                check(f.cache.getOrBuild(entry.part, 3, false) == entry, "Old mesh lost");
                f.failIndex = false;
                check(f.add(257, 4, true) != null && f.cache.staticGpuBytes() == 258L * 144 + 512L * 12,
                        "Retry accounting");
                f.ring.poll(5);
                check(f.fences == 1 && old.isClosed() && !f.cache.sharedQuadIbo().isClosed(), "Retry lifetime");
            }
        });
        t.test("failed fence releases the unpublished candidate and retains the original", () -> {
            try (var f = new Fixture()) {
                f.add(1, 1, true);
                var old = f.cache.sharedQuadIbo();
                long live = f.cache.staticGpuBytes();
                f.failFence = true;
                f.fail(257);
                check(f.cache.sharedQuadIbo() == old && !old.isClosed() && f.allocated.getLast().closes == 1,
                        "Wrong buffer released");
                check(f.cache.staticGpuBytes() == live && f.ring.retiredBytes() == 0, "Changed ownership");
                f.failFence = false;
                check(f.add(257, 3, true) != null && f.fences == 1, "Cannot retry");
            }
        });
        t.test("failed eviction fence leaves the VBO resident", () -> {
            try (var f = new Fixture()) {
                f.populate();
                long live = f.cache.staticGpuBytes();
                f.failFence = true;
                f.fail(4700);
                check(f.cache.entries() == 6 && f.cache.staticGpuBytes() == live && f.cache.evictions() == 0,
                        "Unowned mesh");
            }
        });
        t.test("partial reload transfers only fenced meshes and retry retires the rest exactly once", () -> {
            try (var f = new Fixture()) {
                var first = f.add(1, 1, true);
                var second = f.add(2, 1, true);
                var third = f.add(3, 1, true);
                var indices = f.cache.sharedQuadIbo();
                f.failFenceNumber = 2;
                try {
                    f.cache.invalidateGeneration(2);
                    throw new AssertionError("Expected failure on second retirement");
                } catch (InjectedFailure expected) {
                    // The ring owns the first mesh only.
                }
                check(f.fences == 1 && f.ring.retiredBytes() == 144 && f.cache.entries() == 2
                        && f.cache.staticGpuBytes() == 5L * 144 + 256L * 12, "Partial retirement accounting");
                check(f.cache.getOrBuild(second.part, 3, true) == null
                        && f.cache.getOrBuild(third.part, 3, false) == null && f.cache.uploads() == 3,
                        "A failed reload reused or replaced an unfenced mesh");
                f.signal = true;
                f.ring.poll(3);
                check(first.vertexBuffer.isClosed() && !second.vertexBuffer.isClosed()
                        && !third.vertexBuffer.isClosed(), "Wrong mesh retired");
                f.failFenceNumber = 0;
                f.cache.invalidateGeneration(4);
                check(f.fences == 3 && f.ring.retiredBytes() == 5L * 144 && f.cache.entries() == 0
                        && f.cache.staticGpuBytes() == 256L * 12, "Retry retired a mesh twice");
                f.ring.poll(5);
                check(second.vertexBuffer.isClosed() && third.vertexBuffer.isClosed() && !indices.isClosed(),
                        "Retry lost an owner");
                f.quads = 2;
                var fresh = f.cache.getOrBuild(second.part, 5, true);
                check(fresh != null && fresh != second && fresh.generation == f.cache.generation()
                        && f.cache.sharedQuadIbo() == indices, "Fresh generation cannot rebuild");
            }
        });
        t.test("VBO failure after growth leaves only the new IBO charged and available", () -> {
            try (var f = new Fixture()) {
                f.add(6000, 1, true);
                f.failVertex = true;
                f.fail(10000);
                var active = f.cache.sharedQuadIbo();
                check(active.size() == 120000 && f.cache.staticGpuBytes() == 6000L * 144 + 120000
                        && f.cache.entries() == 1 && f.ring.retiredBytes() == 72000, "Clamped IBO charge");
                f.failVertex = false;
                check(f.add(10000, 3, false) != null && f.cache.sharedQuadIbo() == active && f.fences == 1,
                        "Redundant upload");
                f.cache.invalidateGeneration(4);
                check(f.cache.entries() == 0 && f.cache.staticGpuBytes() == 120000, "Generation charge");
            }
        });
    }
}
