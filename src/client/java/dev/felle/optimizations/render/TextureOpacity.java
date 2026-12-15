package dev.felle.optimizations.render;

import dev.felle.optimizations.FellesOptimizationsClient;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import dev.felle.optimizations.mixin.render.modelcontext.OpacityResourceManagerAccessor;
import dev.felle.optimizations.mixin.render.modelcontext.TextureManagerAccessor;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.platform.NativeImage;

/**
 * Which model cubes are completely opaque or completely transparent in a given texture. Render thread only.
 *
 * <p>Pixels come from downloaded player skins (vanilla keeps them as {@link DynamicTexture}s under {@code skins/}) or
 * from the texture's PNG in the resource packs. Anything else (other dynamic textures, animated textures, atlases, very
 * large images, read failures) is "unknown", and unknown never allows skipping anything. Cleared on resource reload.
 */
public final class TextureOpacity {
    public static final int OPAQUE = 1, TRANSPARENT = 2;
    private static final int MAX_SIZE = 1024;
    static final int MAX_PNG_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PENDING = 8;
    // At most eight 1 MiB results can wait for the owner, leaving eight MiB for published results.
    private static final long MAX_ALPHA_BYTES = 8L * 1024 * 1024;
    private static final int MAX_TEXTURES = 4096, MAX_CUBES = 32768;
    private static final AtomicLong NEXT_TOKEN = new AtomicLong();
    private static long alphaBytes;
    public static long evictions;
    public static final AlphaMap UNKNOWN = new AlphaMap(0, 0, new byte[0]);
    private static final Map<Identifier, Cached> MAPS = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<Identifier, Pending> PENDING = new LinkedHashMap<>();
    private static final ThreadPoolExecutor PREPARER = createPreparer();
    private static final Map<CubeKey, Integer> CUBES = new LinkedHashMap<>(16, 0.75f, true);
    private static boolean reloadPending;
    private static CompletableFuture<?> reloadCompletion;
    public static long texturesRead, texturesUnknown, hits, misses, deferred;

    private TextureOpacity() {}

    /** Per-texel alpha class: 0 = fully transparent, 2 = fully opaque, 1 = anything in between. */
    public static final class AlphaMap {
        final long token = NEXT_TOKEN.incrementAndGet();
        final int width, height;
        final byte[] classes;
        final boolean binaryAlpha;
        AlphaMap(int width, int height, byte[] classes) {
            this.width = width;
            this.height = height;
            this.classes = classes;
            boolean bin = classes.length > 0;
            for (int i = 0; i < classes.length; i++) {
                if (classes[i] == 1) { bin = false; break; }
            }
            this.binaryAlpha = bin;
        }
        public boolean isBinaryAlpha() { return binaryAlpha; }
    }

    /** True when {@code id} has been classified and every texel is either alpha=0 or alpha=255 (no partial alpha). */
    public static boolean isBinaryAlpha(Identifier id) {
        if (id == null) return false;
        AlphaMap m = mapFor(id);
        return m != UNKNOWN && m.binaryAlpha;
    }

    /** A token lets the model retain one classification without retaining the old texture or alpha image. */
    private static final class CubeKey {
        private long token;
        private ModelPart.Cube cube;
        private CubeKey(long token, ModelPart.Cube cube) {
            this.token = token;
            this.cube = cube;
        }

        @Override public int hashCode() { return 31 * Long.hashCode(token) + cube.hashCode(); }
        @Override public boolean equals(Object other) {
            return other instanceof CubeKey key && token == key.token && cube.equals(key.cube);
        }
    }

    // Render-thread lookup only. Never insert this scratch key into the LRU or leave a model attached.
    private static final CubeKey PROBE = new CubeKey(0, null);
    public static long cubeHits, cubeMisses;
    static int classifyCube(AlphaMap map, ModelPart.Cube cube) {
        Integer flags;
        PROBE.token = map.token;
        PROBE.cube = cube;
        try {
            flags = CUBES.get(PROBE);
        } finally {
            PROBE.cube = null;
        }
        if (flags != null) {
            cubeHits++;
            return flags;
        }
        cubeMisses++;
        flags = compute(map, cube);
        CUBES.put(new CubeKey(map.token, cube), flags);
        if (CUBES.size() > MAX_CUBES) {
            CUBES.remove(CUBES.keySet().iterator().next());
            evictions++;
        }
        return flags;
    }

    private record Cached(WeakReference<AbstractTexture> texture, AlphaMap map) {}
    private record Pending(WeakReference<AbstractTexture> texture, Future<AlphaMap> result) {}

    private static ThreadPoolExecutor createPreparer() {
        var executor = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_PENDING), job -> {
            Thread worker = new Thread(job, "FellesOptimizations-TextureMetadata");
            worker.setDaemon(true);
            return worker;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    public static void clear() {
        for (Pending request : PENDING.values()) request.result.cancel(false);
        PENDING.clear();
        PREPARER.purge();
        MAPS.clear();
        CUBES.clear();
        alphaBytes = 0;
    }

    public static void shutdown() {
        clear();
        reloadCompletion = null;
        PREPARER.shutdownNow();
    }

    public static void beginReload() {
        reloadPending = true;
        reloadCompletion = null;
        clear();
    }

    public static void trackReloadCompletion(CompletableFuture<?> done) {
        reloadCompletion = done;
    }

    public static String cacheSummary() {
        return MAPS.size() + " textures, " + alphaBytes + " alpha bytes, " + PENDING.size() + " pending, "
            + hits + " hits, " + misses + " misses, " + deferred + " deferred, " + evictions + " evictions";
    }

    /** Per-cube one-entry cache, added to {@code ModelPart.Cube} by a mixin; avoids a map lookup on the hot path. */
    public interface CubeCache {
        long fellesopt$opacityToken();
        int fellesopt$opacityFlags();
        void fellesopt$setOpacity(long token, int flags);
    }

    /** {@link #OPAQUE}, {@link #TRANSPARENT} or 0 for this cube drawn with the texture behind {@code map}. */
    public static int cubeFlags(AlphaMap map, ModelPart.Cube cube) {
        if (map == UNKNOWN) return 0;
        CubeCache cache = (CubeCache) cube;
        if (cache.fellesopt$opacityToken() == map.token) return cache.fellesopt$opacityFlags();
        int flags = classifyCube(map, cube);
        cache.fellesopt$setOpacity(map.token, flags);
        return flags;
    }

    /** The alpha map for a texture, or {@link #UNKNOWN}. */
    public static AlphaMap mapFor(Identifier texture) {
        if (reloadPending) {
            if (reloadCompletion == null || !reloadCompletion.isDone() || reloadCompletion.isCompletedExceptionally()) return UNKNOWN;
            reloadCompletion = null;
            reloadPending = false;
        }
        return texture == null ? UNKNOWN : map(texture);
    }

    static int compute(AlphaMap map, ModelPart.Cube cube) {
        ModelPart.Polygon[] polygons = cube.polygons;
        if (polygons.length == 0) return 0;
        boolean opaque = polygons.length == 6, transparent = true;
        for (ModelPart.Polygon polygon : polygons) {
            int face = faceClass(map, polygon);
            if (face != 2) opaque = false;
            if (face != 0) transparent = false;
            if (!opaque && !transparent) return 0;
        }
        return (opaque ? OPAQUE : 0) | (transparent ? TRANSPARENT : 0);
    }

    /** 0 when every texel the face samples is transparent, 2 when every one is opaque, 1 otherwise (or degenerate). */
    static int faceClass(AlphaMap map, ModelPart.Polygon polygon) {
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE, minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        for (ModelPart.Vertex v : polygon.vertices()) {
            minU = Math.min(minU, v.u()); maxU = Math.max(maxU, v.u());
            minV = Math.min(minV, v.v()); maxV = Math.max(maxV, v.v());
        }
        return rectClass(map, minU, minV, maxU, maxV);
    }

    /** Class of the texel rectangle covered by normalized UVs, or 1 when it is empty or leaves the image. */
    static int rectClass(AlphaMap map, float minU, float minV, float maxU, float maxV) {
        int x0 = Math.round(minU * map.width), x1 = Math.round(maxU * map.width);
        int y0 = Math.round(minV * map.height), y1 = Math.round(maxV * map.height);
        if (x1 <= x0 || y1 <= y0 || x0 < 0 || y0 < 0 || x1 > map.width || y1 > map.height) return 1;
        int first = map.classes[y0 * map.width + x0];
        if (first == 1) return 1;
        for (int y = y0; y < y1; y++) {
            int row = y * map.width;
            for (int x = x0; x < x1; x++) {
                if (map.classes[row + x] != first) return 1;
            }
        }
        return first;
    }

    private static AlphaMap map(Identifier id) {
        Minecraft mc = Minecraft.getInstance();
        // getTexture() can register and decode an absent texture synchronously on the render thread.
        AbstractTexture texture = ((TextureManagerAccessor) mc.getTextureManager()).fellesopt$textures().get(id);
        Cached cached = MAPS.get(id);
        if (cached != null) {
            if (texture != null && cached.texture.get() == texture) {
                hits++;
                return cached.map;
            }
            MAPS.remove(id);
            alphaBytes -= cached.map.classes.length;
        }
        Pending request = PENDING.get(id);
        if (request != null) {
            if (texture == null || request.texture.get() != texture) {
                request.result.cancel(false);
                PENDING.remove(id);
                PREPARER.purge();
            } else if (request.result.isDone()) {
                PENDING.remove(id);
                return remember(id, texture, consume(request.result));
            } else {
                return UNKNOWN;
            }
        }
        if (texture == null) return UNKNOWN; // vanilla may register it later while preparing the original draw
        misses++;
        if (texture.getClass() == DynamicTexture.class && id.getNamespace().equals("minecraft") && id.getPath().startsWith("skins/")) {
            NativeImage pixels = ((DynamicTexture) texture).getPixels();
            return remember(id, texture, pixels == null ? UNKNOWN : fromImage(pixels));
        }
        if (texture.getClass() != SimpleTexture.class) return remember(id, texture, UNKNOWN);
        if (PENDING.size() >= MAX_PENDING) {
            reapFinished();
            if (PENDING.size() >= MAX_PENDING) {
                deferred++;
                return UNKNOWN;
            }
        }
        var resources = mc.getResourceManager();
        if (resources.getClass() != ReloadableResourceManager.class) return UNKNOWN;
        // Pin the current delegate. A racing close can fail the old job, but it cannot redirect it to a new pack set.
        ResourceManager snapshot = ((OpacityResourceManagerAccessor) resources).fellesopt$resourceGeneration();
        Identifier resourceId = ((SimpleTexture) texture).resourceId();
        try {
            PENDING.put(id, new Pending(new WeakReference<>(texture), PREPARER.submit(() -> prepare(snapshot, resourceId))));
        } catch (RejectedExecutionException full) {
            deferred++;
        }
        return UNKNOWN;
    }

    private static void reapFinished() {
        var requests = PENDING.entrySet().iterator();
        while (requests.hasNext()) {
            var entry = requests.next();
            Pending request = entry.getValue();
            if (!request.result.isDone()) continue;
            requests.remove();
            AbstractTexture texture = request.texture.get();
            if (texture != null) remember(entry.getKey(), texture, consume(request.result));
        }
    }

    private static AlphaMap consume(Future<AlphaMap> result) {
        try {
            return result.get(); // owner consumes completed tasks only
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return UNKNOWN;
        } catch (ExecutionException | java.util.concurrent.CancellationException failure) {
            return UNKNOWN;
        }
    }

    private static AlphaMap remember(Identifier id, AbstractTexture texture, AlphaMap map) {
        Cached previous = MAPS.put(id, new Cached(new WeakReference<>(texture), map));
        if (previous != null) alphaBytes -= previous.map.classes.length;
        alphaBytes += map.classes.length;
        while (alphaBytes > MAX_ALPHA_BYTES || MAPS.size() > MAX_TEXTURES) {
            var entries = MAPS.values().iterator();
            alphaBytes -= entries.next().map.classes.length;
            entries.remove();
            evictions++;
        }
        if (map == UNKNOWN) texturesUnknown++;
        else texturesRead++;
        return map;
    }

    private static AlphaMap prepare(ResourceManager resources, Identifier id) {
        try {
            if (resources.getResource(id.withPath(p -> p + ".mcmeta")).isPresent()) return UNKNOWN;
            var resource = resources.getResource(id);
            if (resource.isEmpty()) return UNKNOWN;
            try (var in = new BufferedInputStream(resource.get().open())) {
                byte[] png = readBoundedPng(in);
                if (png == null) return UNKNOWN;
                try (NativeImage image = NativeImage.read(png)) {
                    return fromImage(image);
                }
            }
        } catch (IOException | RuntimeException failure) {
            FellesOptimizationsClient.LOG.debug("Could not read opacity metadata for {}", id, failure);
            return UNKNOWN;
        }
    }

    static byte[] readBoundedPng(InputStream in) throws IOException {
        byte[] header = in.readNBytes(24);
        if (!supportsPngHeader(header)) return null;
        byte[] remainder = in.readNBytes(MAX_PNG_BYTES - header.length + 1);
        if (remainder.length > MAX_PNG_BYTES - header.length) return null;
        byte[] image = new byte[header.length + remainder.length];
        System.arraycopy(header, 0, image, 0, header.length);
        System.arraycopy(remainder, 0, image, header.length, remainder.length);
        return image;
    }

    static boolean supportsPngHeader(byte[] header) {
        if (header.length != 24) return false;
        ByteBuffer bytes = ByteBuffer.wrap(header);
        if (bytes.getLong() != 0x89504E470D0A1A0AL || bytes.getInt() != 13 || bytes.getInt() != 0x49484452) return false;
        int width = bytes.getInt(), height = bytes.getInt();
        return width > 0 && height > 0 && width <= MAX_SIZE && height <= MAX_SIZE;
    }

    static AlphaMap fromImage(NativeImage image) {
        int w = image.getWidth(), h = image.getHeight();
        if (w <= 0 || h <= 0 || w > MAX_SIZE || h > MAX_SIZE) return UNKNOWN;
        byte[] classes = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int a = image.getPixel(x, y) >>> 24;
                classes[y * w + x] = (byte) (a == 0 ? 0 : a == 255 ? 2 : 1);
            }
        }
        return new AlphaMap(w, h, classes);
    }

    /** For tests: builds a map from raw alpha values (row-major). */
    static AlphaMap fromAlpha(int width, int height, int[] alpha) {
        byte[] classes = new byte[width * height];
        for (int i = 0; i < classes.length; i++) classes[i] = (byte) (alpha[i] == 0 ? 0 : alpha[i] == 255 ? 2 : 1);
        return new AlphaMap(width, height, classes);
    }
}
