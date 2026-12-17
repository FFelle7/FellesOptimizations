package dev.felle.optimizations.core;

import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import net.fabricmc.loader.api.FabricLoader;

/** Exact contract of acquire, cleanup, invalidate, clock and 5 second TTL. No optional class loading. */
public final class ChunkExpirySupport {
    private static final String HASH = "e213484a43f0cc6f841e1f514b92c927a3aead0760970451c1feed909d6fa686";
    public static final String STATUS = check();
    public static long passes, removed, avoided, fallbacks;

    private static String check() {
        if (Boot.safeMode()) return "safe mode";
        if (!Boolean.parseBoolean(System.getProperty("fellesopt.orderedExpiry", "true"))) return "off";
        var mod = FabricLoader.getInstance().getModContainer("sodium").orElse(null);
        if (mod == null) return "no Sodium";
        String v = mod.getMetadata().getVersion().getFriendlyString();
        if (!v.equals("0.9.2+mc26.3") && !v.equals("0.9.4+mc26.3")) return "unknown version " + v;
        try {
            var path = mod.findPath("net/caffeinemc/mods/sodium/client/world/cloned/ClonedChunkSectionCache.class").orElseThrow();
            var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
            return HASH.equals(HexFormat.of().formatHex(digest)) ? "verified" : "unknown cache contract";
        } catch (Exception e) {
            return "probe failed " + e.getClass().getSimpleName();
        }
    }

    private ChunkExpirySupport() {}
}
