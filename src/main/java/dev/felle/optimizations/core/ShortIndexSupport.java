package dev.felle.optimizations.core;

import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;

/** Experimental. Require the exact command producer, layout, writer and shared buffer owner. */
public final class ShortIndexSupport {
    private ShortIndexSupport() {}
    public static final String STATUS=check();
    public static long renderers, rejectedRenderers, passes, shortBatches, intBatches, badLayout,
        restartBatches, restartChecks, widthChanges, elements, created, retired, lost,
        active, peak, failures, nested, passMismatch;
    public static String failure="";
    public static boolean disabled;

    private static String check() {
        if (Boot.safeMode()) return "safe mode";
        if (!Boolean.getBoolean("fellesopt.terrainShort")) return "off";
        for (String flag:new String[]{"terrainIndirect","terrainViews","terrainPlanes","terrainIndirectHead",
                "terrainIndirectReuse","terrainFade"})
            if (Boolean.getBoolean("fellesopt."+flag)) return "conflicting terrain experiment "+flag;
        var loader=FabricLoader.getInstance();
        for (String id:new String[]{"iris","polydium","vulkanmod","sodiumextras","sodium-extra",
                "nvidium","embeddium","canvas","distanthorizons","voxy","optifabric","indium"})
            if (loader.isModLoaded(id)) {
                boolean known = false;
                for (var entry : loader.getAllMods()) {
                    var meta = entry.getMetadata();
                    if (!id.equals(meta.getId()) && !meta.getProvides().contains(id)) continue;
                    if (ShortIndexLayout.external(id,meta.getId())) return "external pipeline "+id+" from "+meta.getId();
                    known = true;
                }
                if (!known) return "unresolved pipeline " + id;
            }
        var mod=loader.getModContainer("sodium").orElse(null);
        if (mod==null) return "no Sodium";
        String version=mod.getMetadata().getVersion().getFriendlyString();
        if (!version.equals("0.9.2+mc26.3") && !version.equals("0.9.4+mc26.3")) return "unknown version "+version;
        var contracts=Map.of(
            "gpu/device/batch/GLDrawBatch","1e0ab3d1f189d05f82b45c79aa1828a1bfc71e602e3850b4cf679e0d92ebfbd1",
            "gpu/device/batch/MultiDrawBatch","ae460cc7b5d6d9be12990740fa6036b524911e8558c79a9102e76d3d8b65c1f4",
            "gpu/device/context/DrawContext","e1781e0c0040402386aabfff367312650619f7dda8b4d758d92afb43944cab27",
            "gpu/device/context/GLDrawContext","6e25ad1185af4a1c6c1556fffe915479a971456779fb2f611a827ccf59076899",
            "render/chunk/SharedQuadIndexBuffer","6a381173eac0f1c39a4a8acd9046f2adcb1ee11b5d411c061f1e87675dbcc310",
            "render/chunk/SharedQuadIndexBuffer$IndexFormat","00fef39477a89e9b99d4e94fdaf10124f9a68929c6fe4dd36a459c84ea1e02cf",
            "render/chunk/SharedQuadIndexBuffer$IndexFormat$1","96a080fa86a596ea6f8ddfad207fa42d308811be0de46e42b6a1de23cf048a3a",
            "render/chunk/terrain/DefaultTerrainRenderPasses","0f16663d97db3eb5d6f99f0a9f358c01792eac16479f3ca8167d9942d5caf6dd",
            "render/chunk/vertex/format/ChunkMeshFormats","5356997c910505daf002dc72d203ef7bb2df487ba7035dbe2dd2f0818a278f8c",
            "render/chunk/DefaultChunkRenderer",version.startsWith("0.9.2+") ?
                "e83545a59ede6438a5fb9e6f2615ff7bdea505b8acfbd3bbf1d34e2303134b55" :
                "d842999610bfad58d0d9caa84642e78dab67741fa62281ee088bc561ba54d948");
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            for (var c:contracts.entrySet()) {
                var path=mod.findPath("net/caffeinemc/mods/sodium/client/"+c.getKey()+".class").orElseThrow();
                if (!c.getValue().equals(HexFormat.of().formatHex(hash.digest(Files.readAllBytes(path)))))
                    return "unknown layout "+c.getKey();
            }
            return "verified";
        } catch (Exception e) {
            return "probe failed "+e.getClass().getSimpleName();
        }
    }
    public static void fail(Throwable ex) {
        disabled=true;
        failures++;
        failure=ex.getClass().getName();
    }
    public static Map<String,Object> health() {
        return Map.ofEntries(Map.entry("contract",STATUS),Map.entry("renderers",renderers),
            Map.entry("rejectedRenderers",rejectedRenderers),Map.entry("passes",passes),
            Map.entry("shortBatches",shortBatches),Map.entry("intBatches",intBatches),
            Map.entry("badLayout",badLayout),Map.entry("restartBatches",restartBatches),
            Map.entry("restartChecks",restartChecks),Map.entry("widthChanges",widthChanges),
            Map.entry("elements",elements),Map.entry("logicalIndexBytesSaved",2L*elements),
            Map.entry("created",created),Map.entry("retired",retired),Map.entry("lost",lost),
            Map.entry("resident",active),Map.entry("bytes",active*ShortIndexLayout.BYTES),
            Map.entry("peakBytes",peak*ShortIndexLayout.BYTES),Map.entry("nested",nested),
            Map.entry("passMismatch",passMismatch),
            Map.entry("disabled",disabled),Map.entry("failure",failure),Map.entry("failures",failures));
    }
}
