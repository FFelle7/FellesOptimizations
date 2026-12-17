package dev.felle.optimizations.core;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** One startup decision for both hooks. The storage switch and renderer are independent. */
public final class AquiferRankCompatibility {
    public static final String PROPERTY = "fellesopt.aquiferRanks";
    private static final boolean REQUESTED = Boolean.getBoolean(PROPERTY);
    private static final String GAME = "net.minecraft.world.level.levelgen.";
    private static final String MIXIN = "dev.felle.optimizations.mixin.server.worldgen.";

    private AquiferRankCompatibility() {}

    private static final class Decision {
        static final String REASON = inspect();
    }

    public static boolean requested() { return REQUESTED; }
    public static String reason() { return Decision.REASON; }
    public static boolean permitted() { return reason().isEmpty(); }

    public static boolean knownPacks(Collection<String> ids) {
        return ids.size() == 3 && ids.containsAll(Set.of("vanilla", "fabric-convention-tags-v2", "fclient"));
    }

    public static boolean supportedVolume(int sizeX, int sizeY, int sizeZ, int stepX, int stepY, int stepZ,
                                          int x, int y, int z, int originX, int originZ) {
        return sizeX == 16 && sizeY == 384 && sizeZ == 16 && stepX == 1 && stepY == 1 && stepZ == 1
                && x == originX && y == -64 && z == originZ && (x & 15) == 0 && (z & 15) == 0;
    }

    static String startup(boolean requested, boolean safe, boolean fast, boolean parallel, boolean competing) {
        if (!requested) return "not requested";
        if (safe) return "safe mode";
        if (!fast) return "fast_worldgen required";
        if (parallel) return "parallel generation not qualified";
        if (competing) return "other aquifer experiment present";
        return "";
    }

    private static String inspect() {
        if (!REQUESTED) return "not requested";
        try {
            String reason = startup(true, Boot.safeMode(), ExperimentalFlags.fastWorldgen(),
                    ExperimentalFlags.parallelWorldgen(), Boolean.getBoolean("lab.ranks")
                    || AquiferRankCompatibility.class.getResource(
                        "/dev/felle/optimizations/servertest/mixin/AquiferTrialMixin.class") != null);
            if (!reason.isEmpty()) return reason;
            reason = ExperimentalOwnership.blocked(ExperimentalFlags.FAST_WORLDGEN);
            if (reason != null) return reason;
            // These pins cover the nine local stores, one-write site array and per-fill owner lifetime.
            if (!matches("Aquifer$NoiseBasedAquifer","916c52adaaf8f7bd0332645fe25ed159c7a493f075d4021e2cdd3833486a4da3")
                    || !matches("NoiseBasedChunkGenerator","d25d8552be8b11a0481f409d4649da024a048488134cfb51c6e4664cf647a412")
                    || !matches("NoiseChunk","e5139b258609e4daacb8d2821ecafa8d93db8fdd0aa856b97cad4791eb202cc7"))
                return "unreviewed generator or site search";
            return "";
        } catch (IOException | NoSuchAlgorithmException | RuntimeException | LinkageError failure) {
            return "aquifer checks unavailable (" + failure.getClass().getSimpleName() + ")";
        }
    }

    private static boolean matches(String name, String expected) throws IOException, NoSuchAlgorithmException {
        try (var in = AquiferRankCompatibility.class.getResourceAsStream(
                "/net/minecraft/world/level/levelgen/" + name + ".class")) {
            return in != null && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(in.readAllBytes())).equals(expected);
        }
    }

    public static boolean applied(Map<String, String> decisions) {
        return "applied".equals(decisions.get(MIXIN + "AquiferRankMixin@" + GAME + "Aquifer$NoiseBasedAquifer"))
                && "applied".equals(decisions.get(MIXIN + "AquiferRankFillMixin@" + GAME + "NoiseBasedChunkGenerator"))
                && "applied".equals(decisions.get(MIXIN + "FastDoFillMixin@" + GAME + "NoiseBasedChunkGenerator"))
                && "applied".equals(decisions.get(MIXIN + "FastNoiseAquiferMixin@" + GAME + "Aquifer$NoiseBasedAquifer"));
    }
}
