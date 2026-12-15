package dev.felle.optimizations.core;

import java.io.IOException;
import java.nio.file.Files;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/** Optional linkage checks on mod-owned class bytes, with no class initialization. */
public final class CompatCapabilities {
    private static final String CUBOID = "net/caffeinemc/mods/sodium/client/render/immediate/model/ModelCuboid";

    private CompatCapabilities() {}

    public record SodiumCuboid(String version, boolean usable, String reason) {}

    private static final class SodiumProbe {
        static final SodiumCuboid CUBOID_SUPPORT = probeCuboid();
    }

    public static SodiumCuboid sodiumCuboid() { return SodiumProbe.CUBOID_SUPPORT; }

    private static volatile String fourBitDecision = "not requested or blocked by WG-7 / S1";
    public static String fourBitDecision() { return fourBitDecision; }

    // Trial-only Fabric API 0.165.0+26.3 inventories. Loom resolves server modules as
    // separate roots (words-02/11). The course client loads children of fabric-api.
    // Build the map once during the opt-in probe. No work on the save path.
    static java.util.Map<String, String> fourBitApiInventory(boolean server) {
        var expected = new java.util.HashMap<String, String>();
        expected.put("fabric-advancement-api-v1", "1.0.1+38c7a2d55d");
        expected.put("fabric-api", "0.165.0+26.3");
        expected.put("fabric-api-base", "2.0.6+fcdff87f5d");
        expected.put("fabric-api-lookup-api-v1", "2.0.24+3434d6d95d");
        expected.put("fabric-biome-api-v1", "20.1.1+85210bca5d");
        expected.put("fabric-block-api-v1", "3.1.0+0ae6f9115d");
        expected.put("fabric-block-getter-api-v2", "2.0.9+3434d6d95d");
        expected.put("fabric-command-api-v2", "3.1.2+fcdff87f5d");
        expected.put("fabric-content-registries-v0", "15.0.6+74ed1ea55d");
        expected.put("fabric-convention-tags-v2", "4.10.5+187b64905d");
        expected.put("fabric-crash-report-info-v1", "1.0.7+fcdff87f5d");
        expected.put("fabric-creative-tab-api-v1", "5.0.22+fcdff87f5d");
        expected.put("fabric-data-attachment-api-v1", "2.2.33+b9b88df45d");
        expected.put("fabric-data-generation-api-v1", "27.4.2+187b64905d");
        expected.put("fabric-debug-api-v1", "1.0.5+5af7744b5d");
        expected.put("fabric-dimensions-v1", "5.1.20+5af7744b5d");
        expected.put("fabric-entity-events-v1", "6.0.4+3434d6d95d");
        expected.put("fabric-events-interaction-v0", "5.3.9+b9b88df45d");
        expected.put("fabric-game-rule-api-v1", "4.0.10+3434d6d95d");
        expected.put("fabric-item-api-v1", "14.8.0+d1c0d72b5d");
        expected.put("fabric-lifecycle-events-v1", "4.1.9+ffef5f675d");
        expected.put("fabric-loot-api-v3", "4.0.9+4068fd645d");
        expected.put("fabric-menu-api-v1", "2.0.30+ed66f0a35d");
        expected.put("fabric-message-api-v1", "7.0.10+3434d6d95d");
        expected.put("fabric-networking-api-v1", "6.4.0+a21c9eb65d");
        expected.put("fabric-object-builder-api-v1", "24.1.12+e2f63d3e5d");
        expected.put("fabric-particles-v1", "5.0.27+3434d6d95d");
        expected.put("fabric-permission-api-v1", "1.0.8+fcdff87f5d");
        expected.put("fabric-recipe-api-v1", "10.0.11+b9b88df45d");
        expected.put("fabric-registry-sync-v0", "8.0.4+1ca9f6365d");
        expected.put("fabric-rendering-fluids-v1", "6.0.6+3434d6d95d");
        expected.put("fabric-resource-conditions-api-v1", "6.2.0+0d124ae85d");
        expected.put("fabric-resource-loader-v0", "3.3.27+4fc5413f5d");
        expected.put("fabric-resource-loader-v1", "3.1.0+5af7744b5d");
        expected.put("fabric-serialization-api-v1", "2.0.7+74ed1ea55d");
        expected.put("fabric-tag-api-v1", "2.1.11+fcdff87f5d");
        expected.put("fabric-transfer-api-v1", "8.0.25+fcdff87f5d");
        expected.put("fabric-transitive-access-wideners-v1", "8.1.17+e2f63d3e5d");
        if (server) {
            expected.put("fabric-gametest-api-v1", "4.0.35+3434d6d95d");
        } else {
            expected.put("fabric-key-mapping-api-v1", "2.0.8+3434d6d95d");
            expected.put("fabric-model-loading-api-v1", "8.0.37+fcdff87f5d");
            expected.put("fabric-renderer-api-v1", "17.0.17+79385d0b5d");
            expected.put("fabric-renderer-indigo", "9.1.25+b9d63e335d");
            expected.put("fabric-rendering-v1", "27.2.0+eb9fe70b5d");
            expected.put("fabric-screen-api-v1", "5.2.4+48607d035d");
            expected.put("fabric-sound-api-v1", "2.0.7+3434d6d95d");
        }
        return expected;
    }

    // Called only for the opt-in mixin. Probe the pinned game layout before linking its shadow.
    static boolean fourBitStorage() {
        var loader = FabricLoader.getInstance();
        fourBitDecision = "outside the controlled 26.3 trial";
        // This experiment bypasses unpack(). Keep it confined to the reviewed
        // owner test and the disposable benchmark harness until modded parity is known.
        boolean server = loader.getEnvironmentType() == net.fabricmc.api.EnvType.SERVER;
        String trial = server ? "fellesoptimizations_server_test" : "coursemeasurement";
        if (!loader.getModContainer(trial).map(m -> m.getMetadata().getId().equals(trial)).orElse(false))
            return false;
        var expectedApi = fourBitApiInventory(server);
        for (var mod : loader.getAllMods()) {
            String id = mod.getMetadata().getId();
            if (id.startsWith("fabric-")) {
                String version = expectedApi.remove(id);
                String parent = mod.getContainingMod().map(m -> m.getMetadata().getId()).orElse("");
                String expectedParent = server || id.equals("fabric-api") ? "" : "fabric-api";
                if (version == null || !version.equals(mod.getMetadata().getVersion().getFriendlyString())
                    || !expectedParent.equals(parent)) {
                    fourBitDecision = "unreviewed Fabric API module, version or owner: " + id;
                    return false;
                }
                continue;
            }
            if (!switch (id) {
                case "java", "minecraft", "fabricloader", "mixinextras", "coursemeasurement",
                     "fclient", "fellesoptimizations", "fellesoptimizations_server_test", "e4mc",
                     "meteordevelopment_orbit", "org_javassist_javassist", "org_meteordev_starscript",
                     "org_reflections_reflections" -> true;
                case "sodium" -> mod.getMetadata().getVersion().getFriendlyString().equals("0.9.2+mc26.3");
                case "folk_sisby_kaleido-config" -> mod.getMetadata().getVersion().getFriendlyString().equals("0.3.3+1.3.2")
                    && mod.getContainingMod().map(m -> m.getMetadata().getId().equals("e4mc")).orElse(false);
                default -> false;
            }) {
                fourBitDecision = "unreviewed mod or version: " + id;
                return false;
            }
        }
        if (!expectedApi.isEmpty()) {
            fourBitDecision = "missing Fabric API module: " + java.util.Collections.min(expectedApi.keySet());
            return false;
        }
        fourBitDecision = "unknown storage owner, version or layout";
        if (loader.isModLoaded("lithium") || loader.isModLoaded("ferritecore") || loader.isModLoaded("vmp")
            || !loader.getModContainer("minecraft").map(m ->
                m.getMetadata().getVersion().getFriendlyString().equals("26.3")).orElse(false)) return false;
        String owner = "net/minecraft/util/SimpleBitStorage";
        try (var in = CompatCapabilities.class.getResourceAsStream("/" + owner + ".class")) {
            if (in == null) return false;
            byte[] original = in.readAllBytes();
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(original);
            if (!java.util.HexFormat.of().formatHex(hash).equals(
                "52633a8a86ec91d805c7e8c615b4e3ab81926b7eb73286969cf22045738fc2a9")) return false;
            ClassNode type = new ClassNode();
            new ClassReader(original).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            boolean usable = owner.equals(type.name) && type.fields.stream().anyMatch(f -> f.name.equals("data")
                && f.desc.equals("[J") && java.lang.reflect.Modifier.isPrivate(f.access)
                && java.lang.reflect.Modifier.isFinal(f.access) && !java.lang.reflect.Modifier.isStatic(f.access));
            if (usable) fourBitDecision = "verified storage layout";
            return usable;
        } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException error) {
            fourBitDecision = "storage lookup failed: " + error.getClass().getSimpleName();
            return false;
        }
    }

    private static SodiumCuboid probeCuboid() {
        var container = FabricLoader.getInstance().getModContainer("sodium");
        if (container.isEmpty()) return new SodiumCuboid("absent", false, "Sodium unavailable");
        var mod = container.get();
        String version = mod.getMetadata().getVersion().getFriendlyString();
        var path = mod.findPath(CUBOID + ".class");
        if (path.isEmpty()) return new SodiumCuboid(version, false, "ModelCuboid class unavailable");
        try (var in = Files.newInputStream(path.get())) {
            ClassNode type = new ClassNode();
            new ClassReader(in).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            boolean compatible = type.methods.stream().anyMatch(method ->
                method.name.equals("shouldDrawFace") && method.desc.equals("(I)Z"));
            return new SodiumCuboid(version, compatible, compatible ? "ModelCuboid.shouldDrawFace(I)Z verified"
                : "ModelCuboid.shouldDrawFace(I)Z unavailable");
        } catch (IOException | RuntimeException error) {
            return new SodiumCuboid(version, false, error.getClass().getSimpleName());
        }
    }
}
