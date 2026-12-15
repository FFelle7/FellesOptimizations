package dev.felle.optimizations.core;

import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;

/** Fingerprint the producer, index width, put/draw/delete and command array lifetime. */
public final class IndirectSupport {
    public static final boolean INDIRECT=Boolean.getBoolean("fellesopt.terrainIndirect");
    public static final boolean VIEWS=Boolean.getBoolean("fellesopt.terrainViews");
    public static long viewHits,viewMisses;
    public static final String STATUS=check();
    private IndirectSupport() {}
    private static String check() {
        if (Boot.safeMode()) return "safe mode";
        if (!INDIRECT && !VIEWS) return "off";
        var loader=FabricLoader.getInstance();
        for (String id:new String[]{"iris","polydium","vulkanmod","sodiumextras"})
            if (loader.isModLoaded(id)) return "external pipeline " + id;
        var mod=loader.getModContainer("sodium").orElse(null);
        if (mod==null) return "no Sodium";
        String v=mod.getMetadata().getVersion().getFriendlyString();
        if (!v.equals("0.9.2+mc26.3") && !v.equals("0.9.4+mc26.3")) return "unknown version " + v;
        var contracts=Map.of(
            "gpu/device/batch/GLDrawBatch","1e0ab3d1f189d05f82b45c79aa1828a1bfc71e602e3850b4cf679e0d92ebfbd1",
            "gpu/device/batch/MultiDrawBatch","ae460cc7b5d6d9be12990740fa6036b524911e8558c79a9102e76d3d8b65c1f4",
            "gpu/device/context/DrawContext","e1781e0c0040402386aabfff367312650619f7dda8b4d758d92afb43944cab27",
            "render/chunk/DefaultChunkRenderer",v.startsWith("0.9.2+") ?
                "e83545a59ede6438a5fb9e6f2615ff7bdea505b8acfbd3bbf1d34e2303134b55" :
                "d842999610bfad58d0d9caa84642e78dab67741fa62281ee088bc561ba54d948");
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            for (var c:contracts.entrySet()) {
                var path=mod.findPath("net/caffeinemc/mods/sodium/client/"+c.getKey()+".class").orElseThrow();
                if (!c.getValue().equals(HexFormat.of().formatHex(hash.digest(Files.readAllBytes(path)))))
                    return "unknown layout " + c.getKey();
            }
            return "verified";
        } catch (Exception e) {
            return "probe failed " + e.getClass().getSimpleName();
        }
    }
}
