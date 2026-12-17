package dev.felle.optimizations.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;

/**
 * Startup allowlist for the optional 26.3 storage experiment. No renderer linkage.
 * DeviceStorage separately checks the actual driver, capabilities, class bytes and guards.
 * This is a compatibility check for known installations, not an authenticity guarantee.
 */
public final class StorageCompatibility {
    private static final String API_SHA = "18442e2ad466d6ef41c37dbb4cb68495e6ca6658b1f1ee9be76143d155ef2c88";
    private static final String SODIUM_SHA = "87a5bb39f7e6e41106e77f122f82fc93f9d3bc0b6ebcb746b314172a446a287a";
    private static final String COURSE = "coursemeasurement";

    private StorageCompatibility() {}

    // MixinGate initializes Boot before asking for this decision. Never rescan on the render path.
    private static final class Decision {
        private static final String REASON = inspect();
    }

    public static boolean permitted() { return reason().isEmpty(); }
    public static String reason() { return Decision.REASON; }

    enum Source { BUILTIN, LOADER, JAR, NESTED }
    record Node(String id, String version, String parent, Source source, String sha256) {}

    static String startup(boolean requested, boolean safe, boolean client, boolean development) {
        if (!requested) return "not requested";
        if (safe) return "safe mode";
        if (!client) return "client required";
        if (development) return "development environment";
        return "";
    }

    static Map<String, Node> inventory() {
        var nodes = new TreeMap<String, Node>();
        nodes.put("java", new Node("java", "25", "", Source.BUILTIN, ""));
        nodes.put("minecraft", new Node("minecraft", "26.3", "", Source.BUILTIN, ""));
        nodes.put("fabricloader", new Node("fabricloader", "0.20.1", "", Source.LOADER, ""));
        nodes.put("sodium", new Node("sodium", "0.9.2+mc26.3", "", Source.JAR, SODIUM_SHA));
        nodes.put("fclient", new Node("fclient", "1.3.2-beta.1-rc.3", "", Source.JAR, ""));
        nodes.put(COURSE, new Node(COURSE, "6.1", "", Source.JAR, ""));
        nested(nodes, "mixinextras", "0.5.5", "fabricloader");
        nested(nodes, "e4mc", "6.2.3+modern", "fclient");
        nested(nodes, "folk_sisby_kaleido-config", "0.3.3+1.3.2", "e4mc");
        nested(nodes, "meteordevelopment_orbit", "0.2.4", "fclient");
        nested(nodes, "org_javassist_javassist", "3.28.0-GA", "fclient");
        nested(nodes, "org_meteordev_starscript", "0.2.5", "fclient");
        nested(nodes, "org_reflections_reflections", "0.10.2", "fclient");
        CompatCapabilities.fourBitApiInventory(false).forEach((id, version) -> {
            if ("fabric-api".equals(id)) nodes.put(id, new Node(id, version, "", Source.JAR, API_SHA));
            else nested(nodes, id, version, "fabric-api");
        });
        return nodes;
    }

    private static void nested(Map<String, Node> nodes, String id, String version, String parent) {
        nodes.put(id, new Node(id, version, parent, Source.NESTED, ""));
    }

    static String validate(Collection<Node> observed) {
        var expected = inventory();
        var seen = new HashSet<String>();
        for (Node node : observed) {
            String id = node.id();
            if (!seen.add(id)) return "duplicate mod " + id;
            Node pin = expected.remove(id);
            if (pin == null) return "unreviewed mod " + id;
            if (!pin.version().equals(node.version())) return "unsupported " + id + " version " + node.version();
            if (pin.source() != node.source()) return "unexpected origin for " + id;
            if (!pin.parent().equals(node.parent())) return "unexpected parent for " + id;
            if (!pin.sha256().equals(node.sha256())) return "JAR digest mismatch for " + id;
        }
        expected.remove(COURSE);
        return expected.isEmpty() ? "" : "missing mod " + expected.keySet().iterator().next();
    }

    static final String CONFIG = "nvidia_storage_lab";

    // Explicit opt-in returns true; explicit false or malformed override forces false.
    static boolean request(Map<String, Boolean> config, String override) {
        return override == null ? Boolean.TRUE.equals(config.get(CONFIG)) : Boolean.parseBoolean(override);
    }

    // True when the user explicitly disabled the experiment via config or JVM property.
    static boolean optedOut(Map<String, Boolean> config, String override) {
        if (override != null) return !Boolean.parseBoolean(override);
        return Boolean.FALSE.equals(config.get(CONFIG));
    }

    private static final class Request {
        static final boolean VALUE = request(ExperimentalFlags.configured(),
                System.getProperty("fellesopt.nvidiaStorageLab"));
        static final boolean OPTED_OUT = optedOut(ExperimentalFlags.configured(),
                System.getProperty("fellesopt.nvidiaStorageLab"));
    }

    public static boolean requested() { return Request.VALUE; }
    public static boolean explicitlyDisabled() { return Request.OPTED_OUT; }
    /** True when either explicitly opted in OR eligible for exact physically qualified auto-activation (not opted out). */
    public static boolean allowedForProbe() { return !Request.OPTED_OUT; }

    private static final Set<String> RENDERER_CONFLICTS = Set.of("iris", "oculus", "vulkanmod", "immediatelyfast");

    static String capabilityCheck(boolean safe, boolean client, boolean development, String osName,
                                  String mcVersion, String sodiumVersion, Collection<String> loadedModIds) {
        String base = startup(true, safe, client, development);
        if (!base.isEmpty()) return base;
        if (osName == null || !(osName.startsWith("Windows 10") || osName.startsWith("Windows 11"))) {
            return "unqualified OS";
        }
        if (!"26.3".equals(mcVersion)) return "unsupported minecraft version " + mcVersion;
        if (sodiumVersion != null && !sodiumVersion.startsWith("0.9.2+mc26.3")) {
            return "unsupported sodium version " + sodiumVersion;
        }
        if (loadedModIds != null) {
            for (String id : loadedModIds) {
                if (RENDERER_CONFLICTS.contains(id)) return "conflicting renderer mod " + id;
            }
        }
        return "";
    }

    private static String inspect() {
        if (explicitlyDisabled()) return "disabled by configuration";
        try {
            FabricLoader loader = FabricLoader.getInstance();
            String mcVer = loader.getModContainer("minecraft").map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("");
            String sodVer = loader.getModContainer("sodium").map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse(null);
            var modIds = new ArrayList<String>();
            for (ModContainer m : loader.getAllMods()) modIds.add(m.getMetadata().getId());
            return capabilityCheck(Boot.safeMode(), loader.getEnvironmentType() == EnvType.CLIENT,
                loader.isDevelopmentEnvironment(), System.getProperty("os.name"), mcVer, sodVer, modIds);
        } catch (RuntimeException | LinkageError failure) {
            return "storage compatibility unavailable (" + failure.getClass().getSimpleName() + ")";
        }
    }

    private static final class Inventory {
        static final String REASON = inspectInventory();
    }

    // Reuse only the client inventory check. Each experiment has its own independent switch.
    static String clientInventoryReason() { return Inventory.REASON; }

    private static String inspectInventory() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            String block = startup(true, Boot.safeMode(), loader.getEnvironmentType() == EnvType.CLIENT,
                    loader.isDevelopmentEnvironment());
            if (!block.isEmpty()) return block;

            Path mods = loader.getGameDir().resolve("mods").toRealPath();
            var roots = new HashSet<Path>();
            var observed = new ArrayList<Node>();
            for (ModContainer mod : loader.getAllMods()) {
                observed.add(read(mod, mods, roots));
            }
            block = validate(observed);
            if (!block.isEmpty()) return block;

            // Loader discovery can omit extra archives. Reject even unselected root JARs.
            try (var entries = Files.newDirectoryStream(mods)) {
                for (Path path : entries) {
                    if (jarName(path) && !roots.contains(path.toRealPath(LinkOption.NOFOLLOW_LINKS)))
                        return "extra JAR in mods directory";
                }
            }
            return "";
        } catch (Rejected failure) {
            return failure.getMessage();
        } catch (IOException | NoSuchAlgorithmException | RuntimeException | LinkageError failure) {
            return "storage compatibility unavailable (" + failure.getClass().getSimpleName() + ")";
        }
    }

    // Loader IDs and version strings alone do not identify a benchmark adapter.
    static boolean recorder(boolean isolated, String hash) {
        return isolated && switch (hash) {
            case "eeb531217c99fc36758fecbeb505c5768fcfde5d831932910730234d7e14b6cb", // three passes
                 "bb11d12c78dae685c2e0d62a960936e9a6c6b882ee9231e9c4288b9ce3d9c696", // reload
                 "fb6e1a6e932cf76db60a41fc7fdad5b980b713860e5f61c3bc1265a9fee0fad1" -> true; // short course
            default -> false;
        };
    }

    static boolean jarName(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private static Node read(ModContainer mod, Path mods, Set<Path> roots)
            throws IOException, NoSuchAlgorithmException {
        var metadata = mod.getMetadata();
        String id = metadata.getId();
        String version = metadata.getVersion().getFriendlyString();
        String parent = mod.getContainingMod().map(owner -> owner.getMetadata().getId()).orElse("");
        if (id.equals("java") || id.equals("minecraft")) {
            if (!"builtin".equals(metadata.getType())) throw new Rejected("non-builtin " + id);
            return new Node(id, version, parent, Source.BUILTIN, "");
        }
        if (id.equals("fabricloader")) return new Node(id, version, parent, Source.LOADER, "");

        ModOrigin origin = mod.getOrigin();
        if (origin.getKind() == ModOrigin.Kind.NESTED) {
            if (parent.isEmpty() || !parent.equals(origin.getParentModId()))
                throw new Rejected("inconsistent nested owner for " + id);
            return new Node(id, version, parent, Source.NESTED, "");
        }
        if (origin.getKind() != ModOrigin.Kind.PATH || origin.getPaths().size() != 1)
            throw new Rejected("missing or ambiguous location for " + id);
        Path path = origin.getPaths().getFirst();
        if (!jarName(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new Rejected("regular JAR required for " + id);
        Path real = path.toRealPath();
        if (!mods.equals(real.getParent())) throw new Rejected("JAR outside mods directory for " + id);
        if (!roots.add(real)) throw new Rejected("shared root JAR for " + id);
        if (id.equals(COURSE)) {
            boolean isolated = Files.isRegularFile(mods.resolveSibling("v6-test.flag"), LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(mods.resolveSibling("inputs.json"), LinkOption.NOFOLLOW_LINKS);
            if (!recorder(isolated, digest(real))) throw new Rejected("unreviewed measurement adapter");
        }
        String hash = id.equals("sodium") || id.equals("fabric-api") ? digest(real) : "";
        return new Node(id, version, parent, Source.JAR, hash);
    }

    private static String digest(Path path) throws IOException, NoSuchAlgorithmException {
        var sha = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(path)) {
            byte[] buffer = new byte[32768];
            for (int n; (n = in.read(buffer)) != -1;) sha.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;
        Rejected(String reason) { super(reason); }
    }
}
