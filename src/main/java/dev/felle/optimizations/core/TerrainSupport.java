package dev.felle.optimizations.core;

import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.fabricmc.loader.api.FabricLoader;

/** Exact class contracts include the hook descriptor, physical segment order and packed coordinate codec. */
public final class TerrainSupport {
    public static final LongAdder solid = new LongAdder(), cutout = new LongAdder(), meshes = new LongAdder(),
        fallback = new LongAdder(), quads = new LongAdder();
    public static final String STATUS = check();
    private TerrainSupport() {}
    private static String check() {
        if (Boot.safeMode()) return "safe mode";
        if (!Boolean.getBoolean("fellesopt.terrainPlanes")) return "off";
        var loader = FabricLoader.getInstance();
        if (loader.isModLoaded("iris") || loader.isModLoaded("vulkanmod")) return "external pipeline";
        var mod = loader.getModContainer("sodium").orElse(null);
        if (mod==null) return "no Sodium";
        String v=mod.getMetadata().getVersion().getFriendlyString();
        if (!v.equals("0.9.2+mc26.3") && !v.equals("0.9.4+mc26.3")) return "unknown version " + v;
        var contracts = Map.of(
            "render/chunk/compile/ChunkBuildBuffers","e867e521792ca684cce49c9feae263912edf03ba8b9219e23900d1d94f13af52",
            "model/quad/properties/ModelQuadFacing","eadb3e31d5da0c088da3e3392d1acbfa3140effb78c4bb5ef6ff26a3d0af095a",
            "render/chunk/data/BuiltSectionMeshParts","550ff0ce6446415ec40e15b726755dddbef9a3ddbc1598d6d2ea7d6ceddf4688",
            "render/chunk/vertex/format/impl/CompactChunkVertex","90747cecf3c8e429c39f2831152332efb3dea14e2b8607447add26f9aa49b6b9",
            "util/NativeBuffer","419c84cb96aa10d98ce53d2ac226271d63fc6378fd3e50c8166f776559d991ec");
        try {
            var hash = MessageDigest.getInstance("SHA-256");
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
