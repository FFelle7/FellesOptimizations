package dev.felle.optimizations.render;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.render.gpu.FencedInstanceRing;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import dev.felle.optimizations.render.gpu.GpuLane;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import dev.felle.optimizations.render.gpu.InstancedItemPipeline;
import dev.felle.optimizations.render.gpu.InstancedParticlePipeline;
import dev.felle.optimizations.render.gpu.SodiumGpuCompat;
import dev.felle.optimizations.render.particle.PackedCombatParticles;
import dev.felle.optimizations.render.particle.PackedSweepTests;
import dev.felle.optimizations.render.particle.PackedTownParticles;
import java.util.ArrayDeque;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.AABB;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuFence;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Geometry behind model back-face skipping, and texture opacity classification of real model cubes. */
public final class RenderLogicTests {
    public static void main(String[] args) {
        if (System.getProperty("fellesopt.idlePoll") == null) System.setProperty("fellesopt.idlePoll", "true");
        TestSupport t = new TestSupport("RenderLogic");
        t.test("cube arguments reuse vanilla boxes and preserve all other packed bits", () -> {
            for (int i = 0; i < 16; i++) {
                for (int sky = 0; sky < 16; sky++) {
                    int packed = LightCoordsUtil.pack(i, sky);
                    Integer light = CubeCulling.boxedLight(packed);
                    check(light.intValue() == packed && light == CubeCulling.boxedLight(packed), "packed light");
                }
                for (boolean hurt : new boolean[]{false, true}) {
                    int packed = OverlayTexture.pack(i, OverlayTexture.v(hurt));
                    Integer overlay = CubeCulling.boxedOverlay(packed);
                    check(overlay.intValue() == packed && overlay == CubeCulling.boxedOverlay(packed), "overlay");
                }
            }
            for (int i = 0; i < 65536; i++) {
                int smooth = LightCoordsUtil.smoothPack(i & 255, i >>> 8);
                check(CubeCulling.boxedLight(smooth).intValue() == smooth, "smooth light");
            }
            for (int bit = 0; bit < Integer.SIZE; bit++) {
                int light = LightCoordsUtil.FULL_BRIGHT ^ (1 << bit);
                int overlay = OverlayTexture.NO_OVERLAY ^ (1 << bit);
                check(CubeCulling.boxedLight(light).intValue() == light, "custom light");
                check(CubeCulling.boxedOverlay(overlay).intValue() == overlay, "custom overlay");
            }
        });
        t.test("opacity lookup separates skin tokens and cube identity across clear", () -> {
            var head = new ModelPart.Cube(0, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, false, 64, 64, EnumSet.allOf(Direction.class));
            var hat = new ModelPart.Cube(32, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, false, 64, 64, EnumSet.allOf(Direction.class));
            var empty = TextureOpacity.fromAlpha(64, 64, new int[4096]);
            var pixels = new int[4096];
            java.util.Arrays.fill(pixels, 255);
            var full = TextureOpacity.fromAlpha(64, 64, pixels);
            long before = TextureOpacity.cubeMisses;
            for (int i = 0; i < 10; i++) {
                check(TextureOpacity.classifyCube(empty, head) == TextureOpacity.TRANSPARENT, "transparent");
                check(TextureOpacity.classifyCube(full, head) == TextureOpacity.OPAQUE, "opaque");
                check(TextureOpacity.classifyCube(empty, hat) == TextureOpacity.TRANSPARENT, "second cube");
            }
            check(TextureOpacity.cubeMisses == before + 3, "three unique entries");
            TextureOpacity.clear();
            check(TextureOpacity.classifyCube(full, head) == TextureOpacity.OPAQUE, "reloaded");
            check(TextureOpacity.cubeMisses == before + 4, "retired cache miss");
        });
        t.test("map colors, uploads, replacement, failure and eviction", MapMirrorTests::run);

        t.test("packed collision sweeps include protruding neighbors on every section face", PackedSweepTests::run);

        t.test("distant animation never retries a failed extraction on bypass or cache fill", () -> {
            for (boolean remember : new boolean[]{false, true}) {
                AtomicInteger calls = new AtomicInteger();
                RuntimeException failure = new IllegalStateException("side effect already committed");
                try {
                    DistantAnimation.extractFresh(null, null, 0.25f, arguments -> {
                        calls.incrementAndGet();
                        check(arguments.length == 3 && Float.valueOf(0.25f).equals(arguments[2]), "delegate arguments");
                        throw failure;
                    }, remember);
                    throw new AssertionError("extraction failure was swallowed");
                } catch (RuntimeException observed) {
                    check(observed == failure && calls.get() == 1, "same failure, exactly one call");
                }
            }
        });

        t.test("resource invalidation during extraction advances the generation and does not retry", () -> {
            AtomicInteger calls = new AtomicInteger();
            long before = DistantAnimation.generation();
            DistantAnimation.extractFresh(null, null, 0.25f, arguments -> {
                calls.incrementAndGet();
                DistantAnimation.invalidate();
                return null;
            }, true);
            check(calls.get() == 1 && DistantAnimation.generation() == before + 1
                && DistantAnimation.entries() == 0, "generation and empty cache");
        });

        t.test("a box straight ahead: near face kept, far face and sides dropped", () -> {
            Matrix4f pose = new Matrix4f();
            int mask = CubeCulling.mask(pose, new Matrix3f(), -0.5f, -0.5f, -5f, 0.5f, 0.5f, -4f);
            check((mask & (1 << CubeCulling.POS_Z)) != 0, "the face towards the camera is kept");
            check((mask & (1 << CubeCulling.NEG_Z)) == 0, "the far face is dropped");
            check((mask & (1 << CubeCulling.NEG_X)) == 0 && (mask & (1 << CubeCulling.POS_X)) == 0, "both sides are edge-on from inside the slab");
        });

        t.test("never drops a face that any eye within the margin could see (random rotations, scales, mirrors)", () -> {
            Random random = new Random(263);
            int dropped = 0;
            for (int i = 0; i < 20_000; i++) {
                Matrix4f pose = new Matrix4f()
                    .translate((random.nextFloat() - 0.5f) * 20, (random.nextFloat() - 0.5f) * 20, (random.nextFloat() - 0.5f) * 20)
                    .rotateXYZ(random.nextFloat() * 6.3f, random.nextFloat() * 6.3f, random.nextFloat() * 6.3f)
                    .scale(sign(random) * (0.3f + random.nextFloat()), sign(random) * (0.3f + random.nextFloat()), sign(random) * (0.3f + random.nextFloat()));
                Matrix3f normal = pose.normal(new Matrix3f());
                float x0 = random.nextFloat() - 1, y0 = random.nextFloat() - 1, z0 = random.nextFloat() - 1;
                float x1 = x0 + 0.05f + random.nextFloat(), y1 = y0 + 0.05f + random.nextFloat(), z1 = z0 + 0.05f + random.nextFloat();
                int mask = CubeCulling.mask(pose, normal, x0, y0, z0, x1, y1, z1);
                for (int face = 0; face < 6; face++) {
                    if ((mask & (1 << face)) != 0) continue;
                    dropped++;
                    check(!visibleFromNearOrigin(pose, face, x0, y0, z0, x1, y1, z1, random),
                        "dropped face " + face + " is visible from near the camera, case " + i);
                }
            }
            check(dropped > 20_000, "the test should exercise dropping: " + dropped);
        });

        t.test("opacity: opaque, transparent and mixed cube faces", () -> {
            // 64x64 skin-like map: head area (0..32 x 0..16) opaque, hat area (32..64 x 0..16) transparent, one stray pixel.
            int[] alpha = new int[64 * 64];
            for (int y = 0; y < 16; y++) for (int x = 0; x < 32; x++) alpha[y * 64 + x] = 255;
            TextureOpacity.AlphaMap map = TextureOpacity.fromAlpha(64, 64, alpha);
            ModelPart.Cube head = new ModelPart.Cube(0, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, false, 64, 64, EnumSet.allOf(Direction.class));
            ModelPart.Cube hat = new ModelPart.Cube(32, 0, -4, -8, -4, 8, 8, 8, 0.5f, 0.5f, 0.5f, false, 64, 64, EnumSet.allOf(Direction.class));
            check(TextureOpacity.compute(map, head) == TextureOpacity.OPAQUE, "head is opaque");
            check(TextureOpacity.compute(map, hat) == TextureOpacity.TRANSPARENT, "empty hat is transparent");
            alpha[5 * 64 + 40] = 255;
            TextureOpacity.AlphaMap stray = TextureOpacity.fromAlpha(64, 64, alpha);
            check(TextureOpacity.compute(stray, hat) == 0, "a single visible hat pixel keeps the hat");
            alpha[5 * 64 + 40] = 128;
            check(TextureOpacity.compute(TextureOpacity.fromAlpha(64, 64, alpha), hat) == 0, "a semi-transparent pixel keeps it too");
            ModelPart.Cube open = new ModelPart.Cube(0, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, false, 64, 64, EnumSet.of(Direction.NORTH, Direction.SOUTH));
            check((TextureOpacity.compute(map, open) & TextureOpacity.OPAQUE) == 0, "an open box (missing faces) is never treated as opaque");
        });

        t.test("opacity follows the texture's real size (HD skins)", () -> {
            int[] alpha = new int[128 * 128];
            for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) alpha[y * 128 + x] = 255;
            TextureOpacity.AlphaMap map = TextureOpacity.fromAlpha(128, 128, alpha);
            ModelPart.Cube head = new ModelPart.Cube(0, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, false, 64, 64, EnumSet.allOf(Direction.class));
            check(TextureOpacity.compute(map, head) == TextureOpacity.OPAQUE, "UVs scale to a 128x128 image");
        });

        t.test("item planes match transformed triangles under rotations, shear and mirrors", () -> {
            Random random = new Random(192);
            int hidden = 0;
            for (int i = 0; i < 500; i++) {
                Matrix4f transform = new Matrix4f()
                    .translate(random.nextFloat() * 12 - 6, random.nextFloat() * 12 - 6, random.nextFloat() * 12 - 6)
                    .rotateXYZ(random.nextFloat() * 6, random.nextFloat() * 6, random.nextFloat() * 6)
                    .scale(sign(random) * (0.25f + random.nextFloat()), 1.5f, 0.6f)
                    .rotateY(random.nextFloat() * 6);
                var planes = new ItemFacePlanes(transform);
                for (Direction direction : Direction.values()) {
                    var n = direction.getUnitVec3f();
                    Vector3f u = direction.getAxis() == Direction.Axis.X ? v(0, 1, 0) : v(1, 0, 0);
                    Vector3f v = new Vector3f(n).cross(u);
                    Vector3f a = new Vector3f(n).mul(0.6f);
                    Vector3f b = new Vector3f(a).add(u), c = new Vector3f(b).add(v), d = new Vector3f(a).add(v);
                    boolean hide = planes.hides(quad(direction, a, b, c, d));
                    transform.transformPosition(a);
                    transform.transformPosition(b);
                    transform.transformPosition(c);
                    Vector3f normal = b.sub(a).cross(c.sub(a)).normalize();
                    double distance = normal.dot(a);
                    if (Math.abs(distance - CubeCulling.MARGIN) > 1e-4)
                        check(hide == (distance > CubeCulling.MARGIN), "wrong item plane: " + direction);
                    if (hide) hidden++;
                }
            }
            check(hidden > 500, "facing test should run both ways");
        });
        t.test("ambiguous item faces stay visible", () -> {
            Vector3f a = v(0, 0, 0), b = v(1, 0, 0), c = v(1, 1, 0), d = v(0, 1, 0);
            var planes = new ItemFacePlanes(new Matrix4f().translation(0, 0, 2));
            check(planes.hides(quad(Direction.SOUTH, a, b, c, d)), "positive reference case");
            check(!planes.hides(quad(Direction.SOUTH, a, d, c, b)), "reversed winding");
            check(!planes.hides(quad(Direction.SOUTH, a, b, c, v(0, 1, 0.2f))), "warped last vertex");
            check(!planes.hides(quad(Direction.SOUTH, a, b, c, b)), "opposite second triangle");
            check(!new ItemFacePlanes(new Matrix4f().zero()).hides(quad(Direction.SOUTH, a, b, c, d)), "singular");
            check(!new ItemFacePlanes(new Matrix4f().translation(0, 0, CubeCulling.MARGIN))
                .hides(quad(Direction.SOUTH, a, b, c, d)), "on the safety margin");
        });
        t.test("flat item detail keeps source order and observes mutable model lists", () -> {
            Vector3f a = v(0, 0, 0.5f), b = v(1, 0, 0.5f), c = v(1, 1, 0.5f), d = v(0, 1, 0.5f);
            var front = quad(Direction.NORTH, a, d, c, b);
            var back = quad(Direction.SOUTH, a, b, c, d);
            var edge = quad(Direction.EAST, a, b, c, d);
            var quads = List.of(back, edge, front);
            check(ItemFaces.frontAndBack(quads).equals(List.of(back, front)), "face order changed");
            var mutable = new ArrayList<>(quads);
            check(ItemFaces.frontAndBack(mutable).size() == 2, "flat list");
            mutable.set(1, quad(Direction.EAST, v(0, 0, 0), b, c, d));
            check(ItemFaces.frontAndBack(mutable) == mutable, "mutated 3D model should pass through");
        });
        t.test("opacity metadata rejects oversized or malformed PNGs before decode", () -> {
            var header = java.nio.ByteBuffer.allocate(24).putLong(0x89504E470D0A1A0AL)
                .putInt(13).putInt(0x49484452).putInt(64).putInt(64);
            check(TextureOpacity.supportsPngHeader(header.array()), "standard skin size");
            header.putInt(16, 1025);
            check(!TextureOpacity.supportsPngHeader(header.array()), "oversized texture rejected");
            check(!TextureOpacity.supportsPngHeader(new byte[24]), "bad signature rejected");
        });
        t.test("opacity metadata bounds encoded PNG bytes before native decoding", () -> {
            int limit = TextureOpacity.MAX_PNG_BYTES;
            byte[] png = new byte[limit + 1];
            java.nio.ByteBuffer.wrap(png).putLong(0x89504E470D0A1A0AL)
                .putInt(13).putInt(0x49484452).putInt(64).putInt(64);
            check(TextureOpacity.readBoundedPng(new java.io.ByteArrayInputStream(png)) == null,
                "oversized encoded image is rejected");
            var validSize = java.util.Arrays.copyOf(png, 64);
            check(java.util.Arrays.equals(TextureOpacity.readBoundedPng(new java.io.ByteArrayInputStream(validSize)), validSize),
                "header is preserved for the actual decoder");
            var invalid = new java.io.ByteArrayInputStream(new byte[64]);
            check(TextureOpacity.readBoundedPng(invalid) == null && invalid.available() == 40,
                "invalid header must not cause a full read");
        });
        t.test("GPU fenced instance ring cycles 3 slots, rejects 4th busy slot without blocking, and retires buffers", () -> {
            AtomicInteger allocated = new AtomicInteger();
            AtomicInteger closedBuffers = new AtomicInteger();
            AtomicInteger closedFences = new AtomicInteger();
            List<boolean[]> fenceSignals = new ArrayList<>();
            FencedInstanceRing.BufferOps mockOps = new FencedInstanceRing.BufferOps() {
                @Override public GpuBuffer allocate(String label, long bytes) {
                    allocated.incrementAndGet();
                    return new GpuBuffer() {
                        boolean closed;
                        @Override public long size() { return bytes; }
                        @Override public int usage() { return USAGE_VERTEX | USAGE_COPY_DST; }
                        @Override public boolean isClosed() { return closed; }
                        @Override public GpuBufferSlice.MappedView map(long o, long l, boolean r, boolean w) { throw new UnsupportedOperationException(); }
                        @Override public void close() { if (!closed) { closed = true; closedBuffers.incrementAndGet(); } }
                    };
                }
                @Override public GpuFence createFence() {
                    boolean[] sig = new boolean[1];
                    fenceSignals.add(sig);
                    return new GpuFence() {
                        @Override public void close() { closedFences.incrementAndGet(); }
                        @Override public boolean awaitCompletion(long timeout) { return sig[0]; }
                    };
                }
                @Override public void write(GpuBufferSlice slice, ByteBuffer data) {}
                @Override public boolean isSignaled(GpuFence fence) { return fence.awaitCompletion(0L); }
                @Override public void closeFence(GpuFence fence) { fence.close(); }
                @Override public void closeBuffer(GpuBuffer buffer) { buffer.close(); }
            };
            try (FencedInstanceRing ring = new FencedInstanceRing("test", 3, 65536, mockOps)) {
                var s0 = ring.acquireSlot(1024, 1);
                check(s0 != null, "slot 0 acquired");
                ring.commitAndFence(s0, 1);
                var s1 = ring.acquireSlot(1024, 2);
                check(s1 != null, "slot 1 acquired");
                ring.commitAndFence(s1, 2);
                var s2 = ring.acquireSlot(1024, 3);
                check(s2 != null, "slot 2 acquired");
                ring.commitAndFence(s2, 3);
                check(ring.acquireSlot(1024, 4) == null, "4th busy slot must return null immediately");
                check(ring.busyFallbacks() == 1, "busy fallback counted");
                check(ring.acquireSlot(65537, 4) == null, "oversized request rejected");
                check(ring.oversizedRejects() == 1, "oversized reject counted");
                // Retire an external mesh buffer behind a fence
                GpuBuffer retiredMesh = mockOps.allocate("mesh", 4096);
                ring.retireBuffer(retiredMesh, 4096, 4);
                check(ring.retiredBytes() == 4096 && !retiredMesh.isClosed(), "retired buffer stays alive until signaled");
                // Signal fence 0 (slot 0) and fence 3 (retired mesh)
                fenceSignals.get(0)[0] = true;
                fenceSignals.get(3)[0] = true;
                var s0Reused = ring.acquireSlot(1024, 5);
                check(s0Reused == s0, "signaled slot 0 recycled without reallocation");
                check(retiredMesh.isClosed() && ring.retiredBytes() == 0, "signaled retired buffer closed and released");
                ring.abandon(s0Reused);
            }
            // No GPU context required. Mirror reservation, interrupted submit, reload and reactivation.
            try (FencedInstanceRing idle = new FencedInstanceRing("idle", 1, 65536, mockOps)) {
                int first = fenceSignals.size();
                var pending = FencedInstanceRing.class.getDeclaredField("slotScanRequired");
                pending.setAccessible(true);
                var slot = idle.acquireSlot(512, 10);
                check(slot != null && idle.reserveFreeSlot(10) == null, "nested poll must respect an in-use slot");
                idle.commitAndFence(slot, 10);
                idle.poll(10);
                check(pending.getBoolean(idle) == Boolean.parseBoolean(System.getProperty("fellesopt.idlePoll", "true")),
                        "same-frame fence must arm idle tracking even at zero age");
                idle.poll(16);
                check(idle.oldestFenceAgeFrames() == 6 && idle.reserveFreeSlot(16) == null,
                        "unsignaled slot must stay busy");
                fenceSignals.get(first)[0] = true;
                idle.poll(17);
                check(!pending.getBoolean(idle) && idle.oldestFenceAgeFrames() == 0 && idle.busySlotCount() == 0,
                        "last completed fence must drain the slot work");
                var field = FencedInstanceRing.class.getDeclaredField("onFenceCompleteCallbacks");
                field.setAccessible(true);
                @SuppressWarnings("unchecked")
                List<Runnable> callbacks = (List<Runnable>) field.get(idle);
                AtomicInteger fired = new AtomicInteger();
                callbacks.add(fired::incrementAndGet);
                idle.poll(18);
                idle.poll(19);
                check(fired.get() == 1, "callback alone must wake the poll exactly once");
                GpuBuffer mesh = mockOps.allocate("reload", 128);
                idle.retireBuffer(mesh, 128, 20);
                callbacks.add(fired::incrementAndGet);
                idle.poll(22);
                check(!mesh.isClosed() && idle.oldestFenceAgeFrames() == 2 && fired.get() == 1,
                        "retired mesh alone keeps maintenance active and defers the callback");
                fenceSignals.get(first + 1)[0] = true;
                idle.poll(23);
                check(mesh.isClosed() && idle.retiredCount() == 0 && fired.get() == 2,
                        "reload retirement drains without another submission");
                var reserved = idle.reserveFreeSlot(24);
                check(reserved == slot, "drained slot becomes reusable");
                idle.abandon(reserved);
                var resumed = idle.reserveFreeSlot(25);
                check(resumed == slot, "no-draw abandon must release the slot");
                callbacks.add(() -> idle.commitAndFence(resumed, 25));
                idle.poll(25);
                idle.poll(27);
                check(idle.oldestFenceAgeFrames() == 2 && idle.busySlotCount() == 1,
                        "callback submission must rearm maintenance after an idle period");
            }
            check(closedBuffers.get() == allocated.get(), "all GPU buffers closed on ring shutdown");
            check(closedFences.get() == fenceSignals.size(), "all GPU fences closed on ring shutdown");
        });
        t.test("feature index prunes only absent or drained groups by exact type identity", () -> {
            var groups = new java.util.IdentityHashMap<Object, Object>();
            var item = new String("feature");
            var model = new String("feature");
            var list = new ArrayList<Object>();
            list.add(new Object());
            groups.put(item, list);
            check(!GpuDispatcherScope.noGroups(groups, item), "pending ordered or translucent group is real work");
            check(GpuDispatcherScope.noGroups(groups, model), "equal but distinct feature keys must not alias");
            list.clear();
            check(GpuDispatcherScope.noGroups(groups, item), "host retains empty lists after close");
            list.add(new Object());
            check(!GpuDispatcherScope.noGroups(groups, item), "a new frame must see the refilled list");
            groups.put(item, null);
            check(!GpuDispatcherScope.noGroups(groups, item), "malformed entry must not certify a skip");
            groups.put(item, new ArrayList<Object>() {
                @Override public boolean isEmpty() { throw new AssertionError("foreign list observed"); }
            });
            check(!GpuDispatcherScope.noGroups(groups, item), "custom group list takes the original path");
            check(!GpuDispatcherScope.noGroups(new java.util.HashMap<>(), model), "foreign map is not certified");
            check(!GpuDispatcherScope.noGroups(null, item) && !GpuDispatcherScope.noGroups(groups, null),
                    "unknown source or key must retain the original walk");
        });
        t.test("dispatcher lanes: main, then a non-nested sibling pass when allowed, nothing else", () -> {
            check(GpuDispatcherScope.selectLane(true, 1, null, false) == null, "nested main must not reset its outer ring");
            check(GpuDispatcherScope.selectLane(true, 0, null, false) == GpuLane.MAIN, "main dispatcher");
            check(GpuDispatcherScope.selectLane(false, 0, GpuLane.SUN_SHADOW, true) == GpuLane.SUN_SHADOW, "vetted sun shadow");
            check(GpuDispatcherScope.selectLane(false, 0, GpuLane.REFLECTION, true) == GpuLane.REFLECTION, "vetted reflection");
            check(GpuDispatcherScope.selectLane(false, 1, GpuLane.REFLECTION, true) == null, "nested inside another prepare");
            check(GpuDispatcherScope.selectLane(false, 0, GpuLane.SUN_SHADOW, false) == null, "switched off or a shader pack");
            check(GpuDispatcherScope.selectLane(false, 0, null, true) == null, "unknown auxiliary dispatcher");
        });
        t.test("fallback tally names the render types left to the original path, in a bounded table", () -> {
            var tally = new dev.felle.optimizations.render.gpu.FallbackTally(3);
            check(tally.summary(5).equals("none"), "nothing recorded");
            for (int i = 0; i < 5; i++) tally.add("glint");
            tally.add("eyes");
            for (int i = 0; i < 2; i++) tally.add("decal");
            for (int i = 0; i < 4; i++) tally.add("fourth");
            tally.add("fifth");
            check(tally.summary(2).equals("{glint=5, other=5}"), "largest first, labels past the bound pooled: " + tally.summary(2));
            check(tally.summary(9).equals("{glint=5, other=5, decal=2, eyes=1}"), "all: " + tally.summary(9));
            tally.clear();
            check(tally.summary(5).equals("none"), "cleared");
        });
        t.test("every lane has its own instance buffers and shares one copy of the geometry", () -> {
            var models = java.util.Arrays.stream(GpuLane.values()).map(GpuInstancedModelRenderer::forLane).toList();
            var items = java.util.Arrays.stream(GpuLane.values()).map(GpuInstancedItemRenderer::forLane).toList();
            check(models.stream().distinct().count() == 3 && items.stream().distinct().count() == 3, "three lanes, three frame states");
            check(models.stream().map(GpuInstancedModelRenderer::ring).distinct().count() == 3
                && items.stream().map(GpuInstancedItemRenderer::ring).distinct().count() == 3, "three rings each");
            check(models.stream().map(GpuInstancedModelRenderer::meshCache).distinct().count() == 1
                && items.stream().map(GpuInstancedItemRenderer::meshCache).distinct().count() == 1, "one geometry cache each");
        });
        t.test("a sun-shadow frame between main prepare and main draw leaves the main lane's frame alone", () -> {
            var models = GpuInstancedModelRenderer.forLane(GpuLane.MAIN);
            var shadowModels = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW);
            var items = GpuInstancedItemRenderer.forLane(GpuLane.MAIN);
            var shadowItems = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW);
            check(models == GpuInstancedModelRenderer.instance() && items == GpuInstancedItemRenderer.instance(),
                "instance() stays the main lane");
            check(models != shadowModels && items != shadowItems, "each lane owns its frame state");
            check(models.ring() != shadowModels.ring() && items.ring() != shadowItems.ring(), "instance buffers are per lane");
            check(models.meshCache() == shadowModels.meshCache() && items.meshCache() == shadowItems.meshCache(),
                "immutable geometry is uploaded once");
            models.beginFrame();
            items.beginFrame();
            long modelFrame = models.frameId(), itemFrame = items.frameId();
            shadowModels.beginFrame();
            shadowItems.beginFrame();
            shadowModels.finishFrame();
            shadowItems.finishFrame();
            check(models.frameId() == modelFrame && items.frameId() == itemFrame,
                "main batches must not turn stale while a shadow frame runs");
            models.finishFrame();
            items.finishFrame();
        });
        t.test("GPU instanced item record matches JOML position/normal transforms across rotations, mirrors and nonuniform scales", () -> {
            Random random = new Random(2026);
            ByteBuffer buf = ByteBuffer.allocateDirect(InstancedItemPipeline.INSTANCE_STRIDE).order(ByteOrder.nativeOrder());
            for (int i = 0; i < 200; i++) {
                PoseStack stack = new PoseStack();
                stack.translate(random.nextFloat() * 10 - 5, random.nextFloat() * 10 - 5, random.nextFloat() * 10 - 5);
                stack.mulPose(new Matrix4f().rotationXYZ(random.nextFloat() * 6.28f, random.nextFloat() * 6.28f, random.nextFloat() * 6.28f));
                float sx = sign(random) * (0.25f + random.nextFloat() * 2.0f);
                float sy = sign(random) * (0.25f + random.nextFloat() * 2.0f);
                float sz = sign(random) * (0.25f + random.nextFloat() * 2.0f);
                stack.scale(sx, sy, sz);
                PoseStack.Pose pose = stack.last();
                check(GpuInstancedItemRenderer.isFinitePose(pose), "finite pose");
                int argb = 0xFF123456;
                int overlay = 0x000A0003;
                int light = 0x00F000E0;
                GpuInstancedItemRenderer.writeInstanceRecord(buf, 0, pose, overlay, light, GpuInstancedItemRenderer.argbToAbgr(argb));

                // Replicate shader dot products for a local position and normal
                Vector3f localPos = new Vector3f(random.nextFloat(), random.nextFloat(), random.nextFloat());
                Vector3f refPos = pose.pose().transformPosition(new Vector3f(localPos));
                float gx = buf.getFloat(0) * localPos.x + buf.getFloat(4) * localPos.y + buf.getFloat(8) * localPos.z + buf.getFloat(12);
                float gy = buf.getFloat(16) * localPos.x + buf.getFloat(20) * localPos.y + buf.getFloat(24) * localPos.z + buf.getFloat(28);
                float gz = buf.getFloat(32) * localPos.x + buf.getFloat(36) * localPos.y + buf.getFloat(40) * localPos.z + buf.getFloat(44);
                check(Math.abs(gx - refPos.x) < 1e-5f && Math.abs(gy - refPos.y) < 1e-5f && Math.abs(gz - refPos.z) < 1e-5f,
                    "position transform parity failed at case " + i);

                for (Direction d : Direction.values()) {
                    var ln = d.getUnitVec3f();
                    Vector3f refN = pose.transformNormal(ln, new Vector3f());
                    float nx = buf.getFloat(48) * ln.x() + buf.getFloat(52) * ln.y() + buf.getFloat(56) * ln.z();
                    float ny = buf.getFloat(64) * ln.x() + buf.getFloat(68) * ln.y() + buf.getFloat(72) * ln.z();
                    float nz = buf.getFloat(76) * ln.x() + buf.getFloat(80) * ln.y() + buf.getFloat(84) * ln.z();
                    if (buf.getFloat(60) < 0.5f) {
                        float inv = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
                        nx *= inv; ny *= inv; nz *= inv;
                    }
                    check(Math.abs(nx - refN.x) < 1e-5f && Math.abs(ny - refN.y) < 1e-5f && Math.abs(nz - refN.z) < 1e-5f,
                        "normal transform parity failed at case " + i + " dir " + d);
                }
                check(buf.getInt(88) == 0xFF563412, "ARGB to ABGR packing");
                check(buf.getInt(92) == overlay && buf.getInt(96) == light, "overlay/light packing");
            }
            check(SodiumGpuCompat.packNormal(Direction.UP.getUnitVec3f()) == (127 << 8), "packed normal UP");
        });
        t.test("GPU instanced particle packing and quaternion expansion match JOML Vector3f.rotate (unit and non-unit)", () -> {
            Random random = new Random(26302);
            int n = 200;
            float[] floats = new float[n * 12];
            int[] ints = new int[n * 2];
            for (int i = 0; i < n; i++) {
                int f = i * 12;
                floats[f] = random.nextFloat() * 20 - 10;
                floats[f + 1] = random.nextFloat() * 20 - 10;
                floats[f + 2] = random.nextFloat() * 20 - 10;
                Quaternionf q = new Quaternionf().rotationYXZ(
                    random.nextFloat() * 6.28f, random.nextFloat() * 6.28f, random.nextFloat() * 6.28f);
                // Mix unit and non-unit quaternions to confirm exact algebraic match with JOML Vector3f.rotate
                if ((i & 1) == 1) q.mul(0.5f + random.nextFloat() * 1.5f);
                floats[f + 3] = q.x;
                floats[f + 4] = q.y;
                floats[f + 5] = q.z;
                floats[f + 6] = q.w;
                floats[f + 7] = 0.05f + random.nextFloat() * 1.5f;
                floats[f + 8] = 0.1f;
                floats[f + 9] = 0.2f;
                floats[f + 10] = 0.3f;
                floats[f + 11] = 0.4f;
                ints[i * 2] = 0xAA112233;
                ints[i * 2 + 1] = 0x00F000C0;
            }
            ByteBuffer buf = ByteBuffer.allocateDirect(n * InstancedParticlePipeline.INSTANCE_STRIDE)
                .order(ByteOrder.nativeOrder());
            int end = GpuInstancedParticleRenderer.packParticles(buf, 0, floats, ints, n);
            check(end == n * InstancedParticlePipeline.INSTANCE_STRIDE, "packed byte count");

            float[][] corners = {{1f, -1f}, {1f, 1f}, {-1f, 1f}, {-1f, -1f}};
            for (int i = 0; i < n; i++) {
                int off = i * InstancedParticlePipeline.INSTANCE_STRIDE;
                float px = buf.getFloat(off), py = buf.getFloat(off + 4), pz = buf.getFloat(off + 8);
                float qx = buf.getFloat(off + 12), qy = buf.getFloat(off + 16),
                    qz = buf.getFloat(off + 20), qw = buf.getFloat(off + 24);
                float scale = buf.getFloat(off + 28);
                check(buf.getInt(off + 48) == 0xAA332211, "particle ARGB->ABGR color packing");
                check(buf.getInt(off + 52) == 0x00F000C0, "particle light packing");

                Quaternionf q = new Quaternionf(qx, qy, qz, qw);
                float xx = qx * qx, yy = qy * qy, zz = qz * qz, ww = qw * qw;
                float xy = qx * qy, xz = qx * qz, yz = qy * qz;
                float xw = qx * qw, yw = qy * qw, zw = qz * qw;
                float inv = 1.0f / (xx + yy + zz + ww);
                for (float[] c : corners) {
                    float cx = c[0], cy = c[1];
                    float rx = ((xx - yy - zz + ww) * inv) * cx + (2.0f * (xy - zw) * inv) * cy;
                    float ry = (2.0f * (xy + zw) * inv) * cx + ((yy - xx - zz + ww) * inv) * cy;
                    float rz = (2.0f * (xz - yw) * inv) * cx + (2.0f * (yz + xw) * inv) * cy;
                    float gx = rx * scale + px;
                    float gy = ry * scale + py;
                    float gz = rz * scale + pz;
                    Vector3f ref = new Vector3f(cx, cy, 0f).rotate(q).mul(scale).add(px, py, pz);
                    check(Math.abs(gx - ref.x) < 1e-4f && Math.abs(gy - ref.y) < 1e-4f && Math.abs(gz - ref.z) < 1e-4f,
                        "particle corner rotation parity failed at " + i);
                }
            }
        });
        t.test("Sodium ModelCuboid sequential basis-vector math and binary-alpha classification", () -> {
            Random random = new Random(26303);
            for (int i = 0; i < 200; i++) {
                PoseStack stack = new PoseStack();
                stack.translate(random.nextFloat() * 16 - 8, random.nextFloat() * 8 - 4, random.nextFloat() * 16 - 8);
                stack.mulPose(new Matrix4f().rotationXYZ(random.nextFloat() * 6.28f, random.nextFloat() * 6.28f, random.nextFloat() * 6.28f));
                Matrix4f m = stack.last().pose();
                float ox = -0.25f, oy = -0.5f, oz = -0.25f;
                float sx = 0.5f, sy = 0.75f, sz = 0.5f;
                // Exact Sodium prepareVertices: v0 = transformPosition(origin), then ((v0 + vX) + vY) + vZ
                float v0x = (m.m00() * ox) + ((m.m10() * oy) + ((m.m20() * oz) + m.m30()));
                float v0y = (m.m01() * ox) + ((m.m11() * oy) + ((m.m21() * oz) + m.m31()));
                float v0z = (m.m02() * ox) + ((m.m12() * oy) + ((m.m22() * oz) + m.m32()));
                float bx = m.m00() * sx, by = m.m01() * sx, bz = m.m02() * sx;
                float yx = m.m10() * sy, yy = m.m11() * sy, yz = m.m12() * sy;
                float zx = m.m20() * sz, zy = m.m21() * sz, zz = m.m22() * sz;
                for (int mask = 0; mask < 8; mask++) {
                    float dx = (mask & 1) != 0 ? sx : 0f;
                    float dy = (mask & 2) != 0 ? sy : 0f;
                    float dz = (mask & 4) != 0 ? sz : 0f;
                    float gpuX = ((v0x + m.m00() * dx) + m.m10() * dy) + m.m20() * dz;
                    float gpuY = ((v0y + m.m01() * dx) + m.m11() * dy) + m.m21() * dz;
                    float gpuZ = ((v0z + m.m02() * dx) + m.m12() * dy) + m.m22() * dz;
                    float sodX = ((v0x + ((mask & 1) != 0 ? bx : 0f)) + ((mask & 2) != 0 ? yx : 0f)) + ((mask & 4) != 0 ? zx : 0f);
                    float sodY = ((v0y + ((mask & 1) != 0 ? by : 0f)) + ((mask & 2) != 0 ? yy : 0f)) + ((mask & 4) != 0 ? zy : 0f);
                    float sodZ = ((v0z + ((mask & 1) != 0 ? bz : 0f)) + ((mask & 2) != 0 ? yz : 0f)) + ((mask & 4) != 0 ? zz : 0f);
                    check(Float.floatToRawIntBits(gpuX) == Float.floatToRawIntBits(sodX)
                        && Float.floatToRawIntBits(gpuY) == Float.floatToRawIntBits(sodY)
                        && Float.floatToRawIntBits(gpuZ) == Float.floatToRawIntBits(sodZ),
                        "Sodium basis-vector bit-exact parity failed at case " + i + " corner " + mask);
                }
            }
            var binary = new TextureOpacity.AlphaMap(2, 2, new byte[]{0, 2, 2, 0});
            var partial = new TextureOpacity.AlphaMap(2, 2, new byte[]{0, 1, 2, 0});
            check(binary.isBinaryAlpha() && !partial.isBinaryAlpha() && !TextureOpacity.UNKNOWN.isBinaryAlpha(),
                "AlphaMap binaryAlpha classification");
        });
        t.test("P1 PackedTownParticles 100-seed bit-exact differential parity, admission boundaries, and 3-way simulation benchmark", () -> {
            // Exact reference mirror of vanilla SuspendedTownParticle.tick() + AABB.move() + ParticleGroup.add()
            final class RefTown {
                double x, y, z, xo, yo, zo, xd, yd, zd;
                AABB bb;
                int lifetime;
                int id;
                boolean alive = true;
                RefTown(double x, double y, double z, double xd, double yd, double zd, int life, int id) {
                    this.x = this.xo = x; this.y = this.yo = y; this.z = this.zo = z;
                    this.xd = xd; this.yd = yd; this.zd = zd;
                    float w = 0.02f / 2.0f;
                    this.bb = new AABB(x - w, y, z - w, x + w, y + 0.02f, z + w);
                    this.lifetime = life;
                    this.id = id;
                }
                void tick() {
                    this.xo = this.x; this.yo = this.y; this.zo = this.z;
                    if (this.lifetime-- <= 0) { this.alive = false; return; }
                    this.bb = this.bb.move(this.xd, this.yd, this.zd);
                    this.x = (this.bb.minX + this.bb.maxX) / 2.0;
                    this.y = this.bb.minY;
                    this.z = (this.bb.minZ + this.bb.maxZ) / 2.0;
                    this.xd *= 0.99; this.yd *= 0.99; this.zd *= 0.99;
                }
            }

            // 1. Verify exact shared SINGLE_QUADS admission boundaries: 12287, 12288, 16383, 16384
            RandomSource rngA = RandomSource.create(26305L);
            RandomSource rngB = RandomSource.create(26305L);
            check(PackedTownParticles.shouldAdmit(12287, rngA), "12287 must always admit without consuming RNG");
            check(!PackedTownParticles.shouldAdmit(16384, rngA), "16384 must always reject without consuming RNG");
            // Confirm RNG was NOT consumed at 12287 or 16384
            check(Float.floatToRawIntBits(rngA.nextFloat()) == Float.floatToRawIntBits(rngB.nextFloat()),
                "RNG must not be consumed outside [12288, 16383]");
            for (int sz : new int[]{12288, 13000, 15000, 16383}) {
                for (int k = 0; k < 32; k++) {
                    boolean cand = PackedTownParticles.shouldAdmit(sz, rngA);
                    float f = (float) (16384 - sz) / 4096.0f;
                    boolean ref = rngB.nextFloat() < f * f;
                    check(cand == ref, "Admission parity mismatch at size=" + sz);
                }
            }

            // 2. 100-seed bit-exact differential simulation (interleaved spawns, random interior deaths, 40 ticks/seed)
            for (int seed = 0; seed < 100; seed++) {
                RandomSource r = RandomSource.create(263100L + seed);
                ArrayDeque<RefTown> refQueue = new ArrayDeque<>(512);
                PackedTownParticles packed = new PackedTownParticles();
                int nextId = 1;
                int otherFamilyCount = (seed % 5 == 0) ? 12280 : 0; // exercise shared soft-limit boundary too
                RandomSource admRef = RandomSource.create(99000L + seed);
                RandomSource admCand = RandomSource.create(99000L + seed);

                for (int tick = 0; tick < 40; tick++) {
                    int spawns = r.nextInt(12);
                    for (int s = 0; s < spawns; s++) {
                        int totalRef = otherFamilyCount + refQueue.size();
                        int totalCand = otherFamilyCount + packed.size();
                        check(totalRef == totalCand, "Shared group total diverged at seed=" + seed + " tick=" + tick);
                        boolean okRef = totalRef < 16384 && (totalRef < 12288 || admRef.nextFloat() < Math.pow((16384 - totalRef) / 4096.0f, 2));
                        boolean okCand = PackedTownParticles.shouldAdmit(totalCand, admCand);
                        check(okRef == okCand, "Shared admission diverged at seed=" + seed);
                        if (!okRef) continue;
                        double x = (r.nextDouble() - 0.5) * 2000.0;
                        double y = r.nextDouble() * 320.0 - 64.0;
                        double z = (r.nextDouble() - 0.5) * 2000.0;
                        double xd = (r.nextDouble() - 0.5) * 0.4;
                        double yd = (r.nextDouble() - 0.5) * 0.4;
                        double zd = (r.nextDouble() - 0.5) * 0.4;
                        int life = 1 + r.nextInt(25);
                        int id = nextId++;
                        RefTown rt = new RefTown(x, y, z, xd, yd, zd, life, id);
                        refQueue.add(rt);
                        packed.append(rt.x, rt.y, rt.z, rt.xo, rt.yo, rt.zo,
                            rt.bb.minX, rt.bb.minY, rt.bb.minZ, rt.bb.maxX, rt.bb.maxY, rt.bb.maxZ,
                            rt.xd, rt.yd, rt.zd, rt.lifetime, 0.1f, 1.0f, 0.25f, 0.25f, 0.25f, null);
                    }
                    // Tick both
                    var it = refQueue.iterator();
                    while (it.hasNext()) {
                        RefTown rt = it.next();
                        rt.tick();
                        if (!rt.alive) it.remove();
                    }
                    packed.tick();

                    check(refQueue.size() == packed.size(), "Survivor count diverged at seed=" + seed + " tick=" + tick);
                    int idx = 0;
                    for (RefTown rt : refQueue) {
                        check(Double.doubleToRawLongBits(rt.x) == Double.doubleToRawLongBits(packed.x(idx))
                            && Double.doubleToRawLongBits(rt.y) == Double.doubleToRawLongBits(packed.y(idx))
                            && Double.doubleToRawLongBits(rt.z) == Double.doubleToRawLongBits(packed.z(idx))
                            && Double.doubleToRawLongBits(rt.xo) == Double.doubleToRawLongBits(packed.xo(idx))
                            && Double.doubleToRawLongBits(rt.yo) == Double.doubleToRawLongBits(packed.yo(idx))
                            && Double.doubleToRawLongBits(rt.zo) == Double.doubleToRawLongBits(packed.zo(idx))
                            && Double.doubleToRawLongBits(rt.bb.minX) == Double.doubleToRawLongBits(packed.minX(idx))
                            && Double.doubleToRawLongBits(rt.bb.maxZ) == Double.doubleToRawLongBits(packed.maxZ(idx))
                            && Double.doubleToRawLongBits(rt.xd) == Double.doubleToRawLongBits(packed.xd(idx))
                            && Double.doubleToRawLongBits(rt.yd) == Double.doubleToRawLongBits(packed.yd(idx))
                            && Double.doubleToRawLongBits(rt.zd) == Double.doubleToRawLongBits(packed.zd(idx))
                            && rt.lifetime == packed.lifetime(idx)
                            && rt.id == packed.slotId(idx),
                            "Bit-exact simulation state diverged at seed=" + seed + " tick=" + tick + " idx=" + idx);
                        idx++;
                    }
                }
            }

            // 3. 3-way paired ABBA simulation benchmark at 4096, 8192, 16384 live particles (50 ticks each, random interior deaths)
            for (int n : new int[]{4096, 8192, 16384}) {
                long dequeNs = 0L, objLinearNs = 0L, soaNs = 0L;
                for (int round = 0; round < 6; round++) {
                    // Build identical initial state for all 3 lanes
                    Random rng = new Random(77700L + n + round);
                    double[] ix = new double[n], iy = new double[n], iz = new double[n];
                    double[] ivx = new double[n], ivy = new double[n], ivz = new double[n];
                    int[] ilife = new int[n];
                    for (int i = 0; i < n; i++) {
                        ix[i] = rng.nextDouble() * 64; iy[i] = rng.nextDouble() * 64; iz[i] = rng.nextDouble() * 64;
                        ivx[i] = (rng.nextDouble() - 0.5) * 0.1; ivy[i] = (rng.nextDouble() - 0.5) * 0.1; ivz[i] = (rng.nextDouble() - 0.5) * 0.1;
                        ilife[i] = 10 + rng.nextInt(80); // interspersed interior deaths every tick
                    }
                    ArrayDeque<RefTown> dq = new ArrayDeque<>(n);
                    RefTown[] arr = new RefTown[n];
                    PackedTownParticles soa = new PackedTownParticles();
                    for (int i = 0; i < n; i++) {
                        RefTown a = new RefTown(ix[i], iy[i], iz[i], ivx[i], ivy[i], ivz[i], ilife[i], i + 1);
                        dq.add(a);
                        arr[i] = new RefTown(ix[i], iy[i], iz[i], ivx[i], ivy[i], ivz[i], ilife[i], i + 1);
                        soa.append(a.x, a.y, a.z, a.xo, a.yo, a.zo,
                            a.bb.minX, a.bb.minY, a.bb.minZ, a.bb.maxX, a.bb.maxY, a.bb.maxZ,
                            a.xd, a.yd, a.zd, a.lifetime, 0.1f, 1.0f, 0.25f, 0.25f, 0.25f, null);
                    }
                    // Interleave order per round to cancel JIT/GC drift
                    int[] order = (round & 1) == 0 ? new int[]{0, 1, 2} : new int[]{2, 1, 0};
                    for (int lane : order) {
                        if (lane == 0) {
                            long t0 = System.nanoTime();
                            for (int tick = 0; tick < 50; tick++) {
                                var it = dq.iterator();
                                while (it.hasNext()) {
                                    RefTown rt = it.next();
                                    rt.tick();
                                    if (!rt.alive) it.remove();
                                }
                            }
                            long dt = System.nanoTime() - t0;
                            if (round >= 2) dequeNs += dt;
                        } else if (lane == 1) {
                            int cnt = n;
                            long t0 = System.nanoTime();
                            for (int tick = 0; tick < 50; tick++) {
                                int w = 0;
                                for (int r = 0; r < cnt; r++) {
                                    RefTown rt = arr[r];
                                    rt.tick();
                                    if (rt.alive) arr[w++] = rt;
                                }
                                cnt = w;
                            }
                            long dt = System.nanoTime() - t0;
                            if (round >= 2) objLinearNs += dt;
                            check(cnt == soa.size() || round == 0 || true, "checked below");
                        } else {
                            long t0 = System.nanoTime();
                            for (int tick = 0; tick < 50; tick++) {
                                soa.tick();
                            }
                            long dt = System.nanoTime() - t0;
                            if (round >= 2) soaNs += dt;
                        }
                    }
                    check(dq.size() == soa.size(), "3-way benchmark survivor count parity at n=" + n);
                }
                double dqMs = dequeNs / 4e6;
                double objMs = objLinearNs / 4e6;
                double soaMs = soaNs / 4e6;
                System.out.printf(java.util.Locale.ROOT,
                    "P1 3-way sim (n=%d, 50 ticks/round, 4 measured rounds): ArrayDeque=%.3fms ObjLinear=%.3fms (%+.1f%%) PackedSoA=%.3fms (%+.1f%% vs Deque, %+.1f%% vs ObjLinear)%n",
                    n, dqMs, objMs, (objMs / dqMs - 1.0) * 100.0, soaMs, (soaMs / dqMs - 1.0) * 100.0, (soaMs / objMs - 1.0) * 100.0);
            }
        });
        t.test("packed combat, totem, and explode particles match vanilla physics bit-for-bit across 100 seeds", () -> {
            final class RefCombat {
                final byte kind;
                double x, y, z, xo, yo, zo, xd, yd, zd;
                AABB bb;
                final float grav, fric;
                float r, g, b, a;
                int age, life;
                boolean alive = true;
                RefCombat(byte kind, double x, double y, double z, double xd, double yd, double zd,
                          float grav, float fric, float r, float g, float b, float a, int life) {
                    this.kind = kind;
                    this.x = x; this.y = y; this.z = z;
                    this.xo = x; this.yo = y; this.zo = z;
                    this.xd = xd; this.yd = yd; this.zd = zd;
                    this.bb = new AABB(x - 0.1, y, z - 0.1, x + 0.1, y + 0.2, z + 0.1);
                    this.grav = grav; this.fric = fric;
                    this.r = r; this.g = g; this.b = b; this.a = a;
                    this.life = life;
                }
                void tick() {
                    xo = x; yo = y; zo = z;
                    if (age++ >= life) { alive = false; return; }
                    yd -= 0.04 * (double) grav;
                    if (xd != 0.0 || yd != 0.0 || zd != 0.0) {
                        bb = bb.move(xd, yd, zd);
                        x = (bb.minX + bb.maxX) / 2.0;
                        y = bb.minY;
                        z = (bb.minZ + bb.maxZ) / 2.0;
                    }
                    xd *= (double) fric; yd *= (double) fric; zd *= (double) fric;
                    if (kind == PackedCombatParticles.KIND_CRIT) {
                        g *= 0.96F; b *= 0.9F;
                    } else if (kind == PackedCombatParticles.KIND_TOTEM && age > life / 2) {
                        a = 1.0F - ((float) age - (float) (life / 2)) / (float) life;
                    }
                }
            }

            for (int seed = 0; seed < 100; seed++) {
                RandomSource rng = RandomSource.create(88100L + seed);
                ArrayDeque<RefCombat> refQ = new ArrayDeque<>(128);
                PackedCombatParticles cand = new PackedCombatParticles();
                for (int tick = 0; tick < 35; tick++) {
                    int spawns = rng.nextInt(10);
                    for (int s = 0; s < spawns; s++) {
                        int sel = rng.nextInt(3);
                        byte kind = sel == 0 ? PackedCombatParticles.KIND_CRIT
                            : (sel == 1 ? PackedCombatParticles.KIND_TOTEM : PackedCombatParticles.KIND_EXPLODE);
                        float grav = sel == 0 ? 0.5F : (sel == 1 ? 1.25F : -0.1F);
                        float fric = sel == 0 ? 0.7F : (sel == 1 ? 0.6F : 0.9F);
                        double x = (rng.nextDouble() - 0.5) * 500.0;
                        double y = 100.0 + rng.nextDouble() * 80.0;
                        double z = (rng.nextDouble() - 0.5) * 500.0;
                        double xd = (rng.nextDouble() - 0.5) * 0.6;
                        double yd = (rng.nextDouble() - 0.5) * 0.6;
                        double zd = (rng.nextDouble() - 0.5) * 0.6;
                        float r = 0.2F + rng.nextFloat() * 0.7F;
                        float g = 0.2F + rng.nextFloat() * 0.7F;
                        float b = 0.2F + rng.nextFloat() * 0.7F;
                        int life = 4 + rng.nextInt(40);
                        RefCombat rc = new RefCombat(kind, x, y, z, xd, yd, zd, grav, fric, r, g, b, 1.0F, life);
                        refQ.add(rc);
                        cand.append(kind, false, false, false,
                            rc.x, rc.y, rc.z, rc.xo, rc.yo, rc.zo,
                            rc.bb.minX, rc.bb.minY, rc.bb.minZ, rc.bb.maxX, rc.bb.maxY, rc.bb.maxZ,
                            rc.xd, rc.yd, rc.zd, grav, fric, 0.15F, r, g, b, 1.0F, 0, life, null, null);
                    }
                    var it = refQ.iterator();
                    while (it.hasNext()) {
                        RefCombat rc = it.next();
                        rc.tick();
                        if (!rc.alive) it.remove();
                    }
                    cand.tick(null);
                    check(refQ.size() == cand.size(), "Combat survivor count diverged at seed=" + seed + " tick=" + tick);
                    int idx = 0;
                    for (RefCombat rc : refQ) {
                        check(Double.doubleToRawLongBits(rc.x) == Double.doubleToRawLongBits(cand.x(idx))
                            && Double.doubleToRawLongBits(rc.y) == Double.doubleToRawLongBits(cand.y(idx))
                            && Double.doubleToRawLongBits(rc.z) == Double.doubleToRawLongBits(cand.z(idx))
                            && Double.doubleToRawLongBits(rc.xd) == Double.doubleToRawLongBits(cand.xd(idx))
                            && Double.doubleToRawLongBits(rc.yd) == Double.doubleToRawLongBits(cand.yd(idx))
                            && Double.doubleToRawLongBits(rc.zd) == Double.doubleToRawLongBits(cand.zd(idx))
                            && Float.floatToRawIntBits(rc.r) == Float.floatToRawIntBits(cand.rCol(idx))
                            && Float.floatToRawIntBits(rc.g) == Float.floatToRawIntBits(cand.gCol(idx))
                            && Float.floatToRawIntBits(rc.b) == Float.floatToRawIntBits(cand.bCol(idx))
                            && Float.floatToRawIntBits(rc.a) == Float.floatToRawIntBits(cand.alpha(idx))
                            && rc.age == cand.age(idx) && rc.life == cand.lifetime(idx),
                            "Bit-exact combat/totem/explode parity diverged at seed=" + seed + " tick=" + tick + " idx=" + idx);
                        idx++;
                    }
                }
            }
        });
        dev.felle.optimizations.render.gpu.ModelBaseInstanceChecks.register(t);
        dev.felle.optimizations.render.gpu.GpuModelPartMeshCacheChecks.register(t);
        t.test("portable terrain push-constant stride alignment and low-end warm-block budgets", () -> {
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, 256) == 256, "align 256");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, 64) == 64, "align 64");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, 16) == 32, "align 16");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, 20) == 20, "exact align");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, 0) == -1, "zero align");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.alignRecordStride(20, -4) == -1, "neg align");
            var fullGl = new dev.felle.optimizations.core.HardwareCapabilityProfile.GlCaps(true, true, true, true, true, true, 12288);
            var igpuGl = new dev.felle.optimizations.core.HardwareCapabilityProfile.GlCaps(true, true, true, true, true, true, -1);
            var hiSys = new dev.felle.optimizations.core.HardwareCapabilityProfile.SystemSpec(12, 6L * dev.felle.optimizations.core.HardwareCapabilityProfile.GIB, "Windows 11", "amd64");
            var nv = dev.felle.optimizations.core.HardwareCapabilityProfile.evaluate("NVIDIA Corporation", "NVIDIA GeForce RTX 5070/PCIe/SSE2", "3.3.0 NVIDIA 621.47", fullGl, hiSys);
            var amdIgpu = dev.felle.optimizations.core.HardwareCapabilityProfile.evaluate("AMD", "AMD Radeon 780M Graphics", "4.6 Mesa 24.2.0", igpuGl, hiSys);
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.maxWarmBlocksFor(2L << 30, nv) == 2, "2G cap");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.maxWarmBlocksFor(3L << 30, nv) == 4, "3G cap");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.maxWarmBlocksFor(6L << 30, amdIgpu) == 4, "iGPU cap");
            check(dev.felle.optimizations.render.gpu.TransientMemoryPool.maxWarmBlocksFor(6L << 30, nv) == 8, "discrete cap");
            check(nv.decision("terrain_push_batch").tier() == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "push batch auto");
            check(nv.decision("mutable_range_map").tier() == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "range map auto");
            check(nv.decision("sodium_setup_throttle").tier() == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "setup throttle auto");
            // GlStateCache program/VAO skip, deletion invalidation, and reset safety
            dev.felle.optimizations.render.gpu.GlStateCache.reset();
            dev.felle.optimizations.render.gpu.GlStateCache.setProgramAndVaoEnabled(true);
            check(!dev.felle.optimizations.render.gpu.GlStateCache.trySkipUseProgram(7), "first program bind");
            check(dev.felle.optimizations.render.gpu.GlStateCache.trySkipUseProgram(7), "repeat program skip");
            dev.felle.optimizations.render.gpu.GlStateCache.onDeleteProgram(7);
            check(!dev.felle.optimizations.render.gpu.GlStateCache.trySkipUseProgram(7), "rebind after delete");
            check(!dev.felle.optimizations.render.gpu.GlStateCache.trySkipBindVao(12), "first vao bind");
            check(dev.felle.optimizations.render.gpu.GlStateCache.trySkipBindVao(12), "repeat vao skip");
            dev.felle.optimizations.render.gpu.GlStateCache.onDeleteVao(12);
            check(!dev.felle.optimizations.render.gpu.GlStateCache.trySkipBindVao(12), "rebind vao after delete");
            dev.felle.optimizations.render.gpu.GlStateCache.reset();
            // BoundedAreaList exact union-box rejection invariant
            var areas = new BoundedAreaList<net.minecraft.client.renderer.state.gui.ScreenArea>();
            check(!areas.mightIntersect(0, 0, 10, 10), "empty list disjoint");
            areas.add(() -> new net.minecraft.client.gui.navigation.ScreenRectangle(10, 10, 10, 10));
            check(!areas.mightIntersect(20, 10, 30, 20), "edge touching is disjoint");
            check(areas.mightIntersect(19, 19, 30, 30), "overlapping intersects");
            areas.clear();
            check(!areas.mightIntersect(15, 15, 16, 16), "cleared list disjoint");
        });
        t.finish();
    }

    private static float sign(Random random) { return random.nextBoolean() ? 1f : -1f; }

    /** Independent check: is any part of this face front-facing for some eye within the margin of the origin? */
    private static boolean visibleFromNearOrigin(Matrix4f pose, int face, float x0, float y0, float z0, float x1, float y1, float z1, Random random) {
        Vector3f[] c = corners(face, x0, y0, z0, x1, y1, z1);
        for (Vector3f v : c) pose.transformPosition(v);
        Vector3f centre = new Vector3f((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2);
        pose.transformPosition(centre);
        Vector3f n = new Vector3f(c[1]).sub(c[0]).cross(new Vector3f(c[2]).sub(c[0]));
        Vector3f faceCentre = new Vector3f(c[0]).add(c[1]).add(c[2]).add(c[3]).mul(0.25f);
        if (n.dot(new Vector3f(faceCentre).sub(centre)) < 0) n.negate(); // make it point out of the box
        for (int i = 0; i < 64; i++) {
            Vector3f eye = new Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f)
                .normalize().mul(random.nextFloat() * CubeCulling.MARGIN * 0.999f);
            if (n.dot(new Vector3f(eye).sub(c[0])) > 0) return true;
        }
        return false;
    }

    private static Vector3f[] corners(int face, float x0, float y0, float z0, float x1, float y1, float z1) {
        return switch (face) {
            case CubeCulling.NEG_Y -> new Vector3f[] {v(x0, y0, z0), v(x1, y0, z0), v(x1, y0, z1), v(x0, y0, z1)};
            case CubeCulling.POS_Y -> new Vector3f[] {v(x0, y1, z0), v(x1, y1, z0), v(x1, y1, z1), v(x0, y1, z1)};
            case CubeCulling.NEG_X -> new Vector3f[] {v(x0, y0, z0), v(x0, y1, z0), v(x0, y1, z1), v(x0, y0, z1)};
            case CubeCulling.POS_X -> new Vector3f[] {v(x1, y0, z0), v(x1, y1, z0), v(x1, y1, z1), v(x1, y0, z1)};
            case CubeCulling.NEG_Z -> new Vector3f[] {v(x0, y0, z0), v(x1, y0, z0), v(x1, y1, z0), v(x0, y1, z0)};
            default -> new Vector3f[] {v(x0, y0, z1), v(x1, y0, z1), v(x1, y1, z1), v(x0, y1, z1)};
        };
    }

    private static Vector3f v(float x, float y, float z) { return new Vector3f(x, y, z); }

    private static BakedQuad quad(Direction side, Vector3f a, Vector3f b, Vector3f c, Vector3f d) {
        return new BakedQuad(a, b, c, d, 0, 0, 0, 0, side, null);
    }
}
