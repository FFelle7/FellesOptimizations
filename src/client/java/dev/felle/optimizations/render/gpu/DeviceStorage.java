package dev.felle.optimizations.render.gpu;

import dev.felle.optimizations.core.StorageCompatibility;
import dev.felle.optimizations.core.StorageSession;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.MixinGate;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Opt-in for the verified 26.3 client. Only change the exclusion passed to BufferStorage.create.
 * The engine still owns feature detection, mapping, synchronization and retirement.
 */
public final class DeviceStorage {
    private static final String GL_PACKAGE = "com.mojang.renderpearl.backend.opengl.";
    private static final String MIXINS = "dev.felle.optimizations.mixin.render.storage.";
    private static final String PERSISTENT = GL_PACKAGE + "GlTransientMemory$PersistentMapping";
    private static final String FALLBACK = GL_PACKAGE + "GlTransientMemory$Fallback";
    private static final boolean REQUESTED = StorageCompatibility.requested();
    private static final boolean ALLOWED = StorageCompatibility.allowedForProbe();
    private static final boolean PERMITTED = ALLOWED && StorageCompatibility.permitted();
    private static final RendererPermit RENDERER = new RendererPermit();
    private static int attempts, persistent, fallback, failures;
    private static boolean eligible, selected;
    private static StorageSession session;
    private static String protection = "inactive";
    private static String allocator = "unobserved";
    private static String reason = !ALLOWED ? "disabled by configuration"
            : !PERMITTED ? StorageCompatibility.reason() : "selector not observed";

    private DeviceStorage() {}

    public static boolean requested() { return REQUESTED; }
    public static boolean permitted() { return PERMITTED; }

    // Only the synchronized device callbacks below mutate this one-shot permit.
    // A renderer reads one volatile value, including between preparation and draw.
    static final class RendererPermit {
        private static final int WAITING = 0, LIVE = 1, REVOKED = 2;
        private volatile int state = WAITING;

        void observeEncoder(boolean qualified) {
            state = state == WAITING && qualified ? LIVE : REVOKED;
        }

        void revoke() { state = REVOKED; }
        boolean live() { return state == LIVE; }
    }

    static boolean rendererLive() { return RENDERER.live(); }

    private static boolean matches(String name, String hash) throws Exception {
        try (var in = DeviceStorage.class.getResourceAsStream("/com/mojang/renderpearl/backend/opengl/" + name + ".class")) {
            return in != null && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(in.readAllBytes())).equals(hash);
        }
    }

    private static boolean sourcesMatch() throws Exception {
        return matches("GlDevice", "4e9a9f823a39b6c7eadd36c24c42d1a7775d646d398dbf9201e10d00aaeda5bc")
                && matches("GlHeuristics", "97616fb840f3efece82dc7fdb3dea7c156eed86fcc8765b8adccd8fa7db895a3")
                && matches("BufferStorage", "7a9b07b9824f0f65e97e17269b32603467ac7032ac2b4894f7a4cb8156ee075c")
                && matches("GlTransientMemory", "5315d4d065efbee042cd4ddf31474d69b939e56bbc7e662e923ee63d7ab2b73a")
                && matches("GlCommandEncoder", "e116a62ea85ba841c9c1136284be37230c18ad2c77ac4381c6e314a861a47e00")
                && matches("GlTransientMemory$PersistentMapping", "5c9c7274bafab2a95bd8a2c9279ca002ab75a8ff7b618d5806f796b54a372af2");
    }

    // The mixin config is optional. Verify both null checks and the observer before changing the choice.
    private static boolean guardsApplied() throws ClassNotFoundException {
        String encoder = GL_PACKAGE + "GlCommandEncoder";
        ClassLoader loader = DeviceStorage.class.getClassLoader();
        Class.forName(encoder, false, loader);
        Class.forName(PERSISTENT, false, loader);
        var decisions = MixinGate.decisions();
        return "applied".equals(decisions.get(MIXINS + "DeviceStorageMixin@" + GL_PACKAGE + "GlDevice"))
                && "applied".equals(decisions.get(MIXINS + "StorageMapMixin@" + PERSISTENT))
                && "applied".equals(decisions.get(MIXINS + "StorageFenceMixin@" + encoder))
                && "applied".equals(decisions.get(MIXINS + "StorageEncoderMixin@" + encoder));
    }

    // Keep LWJGL linkage off the ordinary startup and diagnostics paths.
    private static final class Context {
        private static boolean matches(boolean explicitOptIn) {
            var profile = HardwareProbe.captureIfAbsent();
            if (profile == null) return false;
            var caps = profile.glCaps();
            if (!caps.arbBufferStorage() || !caps.arbDirectStateAccess() || !caps.arbSync()) return false;
            if (profile.vendor() != dev.felle.optimizations.core.HardwareCapabilityProfile.GpuVendor.NVIDIA) return false;
            var tier = profile.decision("nvidia_persistent_storage").tier();
            if (tier == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO) {
                return true; // Explicitly physically qualified GPU+driver+OS
            }
            return explicitOptIn
                && tier == dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.EXPERIMENTAL;
        }
    }

    public static synchronized boolean select(boolean excluded) {
        return select(excluded, null);
    }

    public static synchronized boolean select(boolean excluded, Object device) {
        ++attempts;
        try {
            if (attempts != 1 || !"unobserved".equals(allocator)) {
                RENDERER.revoke();
                ++failures;
                reason = "unexpected second device or early encoder";
            } else if (!PERMITTED) {
                reason = StorageCompatibility.reason();
            } else if (!excluded) {
                reason = "no stock exclusion";
            } else if (!Context.matches(REQUESTED)) {
                reason = REQUESTED ? "unsupported driver, renderer or extensions" : "opt-in required on this GPU";
            } else if (!sourcesMatch()) {
                reason = "unexpected renderer source";
            } else if (!guardsApplied()) {
                reason = "storage guards not applied";
            } else if (device == null || Boot.crashGuard() == null || Boot.safeMode()
                    || !Boot.crashGuard().ownsStartupMarker()) {
                reason = "missing storage owner or startup protection";
            } else {
                try {
                    session = StorageSession.acquire(Boot.crashGuard().marker(), device);
                } catch (java.io.IOException | RuntimeException blocked) {
                    protection = "blocked";
                    reason = StorageSession.blockReason(blocked);
                    org.slf4j.LoggerFactory.getLogger("FellesOptimizations").warn(
                            "Using stock storage. Check {} only with all clients closed ({}). Keep the experiment off after a crash.",
                            StorageSession.FILE, reason);
                    return excluded;
                }
                protection = "active";
                eligible = selected = true;
                reason = "";
                return false;
            }
        } catch (Exception | LinkageError failure) {
            RENDERER.revoke();
            ++failures;
            reason = "storage preflight failed: " + failure.getClass().getName();
        }
        return excluded;
    }

    /** Observe the actual allocator exactly at encoder construction. No per-submit telemetry. */
    public static synchronized void encoder(Object memory) {
        boolean duplicate = !"unobserved".equals(allocator);
        String type = memory == null ? "" : memory.getClass().getName();
        RENDERER.observeEncoder(!duplicate && selected && session != null && attempts == 1 && failures == 0
                && "active".equals(protection) && PERSISTENT.equals(type));
        if (PERSISTENT.equals(type)) {
            ++persistent;
            allocator = "persistent";
            if (selected && !duplicate) {
                org.slf4j.LoggerFactory.getLogger("FellesOptimizations")
                        .info("FellesOptimizations selected persistent OpenGL storage");
            }
        } else if (FALLBACK.equals(type)) {
            ++fallback;
            allocator = "fallback";
        } else {
            allocator = "unknown";
        }
        if (duplicate || "unknown".equals(allocator) || (selected && !"persistent".equals(allocator))) {
            ++failures;
            reason = duplicate ? "multiple encoders" : "unexpected allocator: " + allocator;
        }
    }

    /** Called only on a null GL result. Never switch allocator or reuse memory after a failed submission. */
    public static synchronized void nullResult(String operation) {
        if (!selected) return;
        submissionFailed(operation + " returned null");
        throw new IllegalStateException(reason);
    }

    /** Retain the original engine exception and block automatic reuse on the next launch. */
    public static synchronized void submissionFailed(String message) {
        if (!selected) return;
        RENDERER.revoke();
        ++failures;
        reason = message;
        if (session != null) {
            session.finish(null, false);
            session = null;
            protection = "unclean";
        }
    }

    public static synchronized void contextDestroyed(Object device, boolean success) {
        RENDERER.revoke();
        if (session != null) session.contextDestroyed(device, success);
    }

    /** Called only on normal return from GlDevice.close, after the encoder and SDL teardown. */
    public static synchronized void deviceClosed(Object device) {
        GlStateCache.reset();
        RENDERER.revoke();
        if (session == null) return;
        boolean clean = session.finish(device, failures == 0 && attempts == 1
                && persistent == 1 && fallback == 0 && selected);
        session = null;
        protection = clean ? "clean" : "unclean";
        if (!clean) {
            ++failures;
            if (reason.isEmpty()) reason = "storage shutdown not verified";
            org.slf4j.LoggerFactory.getLogger("FellesOptimizations").warn(
                    "Storage session did not close cleanly. Check {} with all clients closed.", StorageSession.FILE);
        }
    }

    /** The new buffer has never been submitted. No current-binding lookup or retry. */
    public static void nullMapping(int handle) {
        try {
            nullResult("Transient mapping");
        } catch (IllegalStateException failure) {
            throw releaseUnowned(failure, handle,
                    () -> com.mojang.renderpearl.backend.opengl.GlStateManager._glBindBuffer(
                            org.lwjgl.opengl.GL33C.GL_ARRAY_BUFFER, 0),
                    com.mojang.renderpearl.backend.opengl.GlStateManager::_glDeleteBuffers);
        }
    }

    static IllegalStateException releaseUnowned(IllegalStateException failure, int handle,
                                                Runnable unbind, IntConsumer delete) {
        try {
            unbind.run();
        } catch (RuntimeException | LinkageError error) {
            failure.addSuppressed(error);
        }
        // OpenGL names are unsigned. A negative Java int can be a valid name.
        if (handle != 0) {
            try {
                delete.accept(handle);
            } catch (RuntimeException | LinkageError error) {
                failure.addSuppressed(error);
            }
        }
        return failure;
    }

    public static synchronized Map<String, Object> health() {
        return Map.ofEntries(Map.entry("requested", REQUESTED), Map.entry("permitted", PERMITTED),
                Map.entry("eligible", eligible), Map.entry("selected", selected),
                Map.entry("attempts", attempts), Map.entry("persistent", persistent), Map.entry("fallback", fallback),
                Map.entry("failures", failures), Map.entry("allocator", allocator), Map.entry("reason", reason),
                Map.entry("protection", protection), Map.entry("rendererLive", RENDERER.live()));
    }
}
