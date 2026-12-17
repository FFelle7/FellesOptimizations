package dev.felle.optimizations.core;

import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/**
 * Runtime build provenance: computes exact loaded JAR paths and SHA-256 digests for FellesOptimizations
 * and FellesVisuals (when present) plus applied mixin counts so benchmarks can hard-verify the running build.
 */
public final class BuildProvenance {
    private static final AtomicInteger APPLIED_MIXINS = new AtomicInteger();
    private static volatile String cachedSummary;
    private static volatile String cachedFoSha = "unknown";
    private static volatile String cachedFvSha = "absent";

    private BuildProvenance() {}

    public static void recordAppliedMixin() {
        APPLIED_MIXINS.incrementAndGet();
    }

    public static int appliedMixins() {
        return APPLIED_MIXINS.get();
    }

    public static String foSha256() {
        ensureComputed();
        return cachedFoSha;
    }

    public static String fvSha256() {
        ensureComputed();
        return cachedFvSha;
    }

    public static String summary() {
        ensureComputed();
        return cachedSummary + " mixins_applied=" + APPLIED_MIXINS.get()
            + " heap_max_mib=" + Runtime.getRuntime().maxMemory() / (1024 * 1024);
    }

    private static void ensureComputed() {
        if (cachedSummary != null) return;
        synchronized (BuildProvenance.class) {
            if (cachedSummary != null) return;
            Path foPath = resolveModJar("fellesoptimizations");
            if (foPath == null) foPath = resolveCodeSource(BuildProvenance.class);
            String foSha = foPath != null ? sha256(foPath) : "unknown";
            String foLoc = foPath != null ? foPath.toAbsolutePath().toString() : "unknown";

            Path fvPath = resolveModJar("fellesvisuals");
            // Fabric provider IDs in a combined build resolve to the very same archive.
            // Reuse only a digest computed during this invocation, never a previous session.
            String fvSha = fvPath == null ? "absent" : fvPath.equals(foPath) ? foSha : sha256(fvPath);
            String fvLoc = fvPath != null ? fvPath.toAbsolutePath().toString() : "absent";

            cachedFoSha = foSha;
            cachedFvSha = fvSha;
            cachedSummary = "fo_sha256=" + foSha + " fo_jar=" + foLoc
                + " fv_sha256=" + fvSha + " fv_jar=" + fvLoc;
        }
    }

    private static Path resolveModJar(String modId) {
        try {
            Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer(modId);
            if (mod.isEmpty()) return null;
            for (Path p : mod.get().getOrigin().getPaths()) {
                if (Files.isRegularFile(p)) return p;
            }
            for (Path p : mod.get().getOrigin().getPaths()) {
                return p;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Path resolveCodeSource(Class<?> cls) {
        try {
            var cs = cls.getProtectionDomain().getCodeSource();
            if (cs == null) return null;
            URL url = cs.getLocation();
            if (url == null) return null;
            String s = url.toString();
            if (s.startsWith("jar:file:")) {
                int bang = s.indexOf('!');
                if (bang > 4) s = s.substring(4, bang);
            }
            return Path.of(URI.create(s));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String sha256(Path file) {
        if (!Files.isRegularFile(file)) return "dir";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            return HexFormat.of().withUpperCase().formatHex(md.digest());
        } catch (Throwable t) {
            return "error";
        }
    }
}
