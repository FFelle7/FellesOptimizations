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
