package dev.felle.optimizations.render.gpu;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Render-thread OpenGL state cache for {@code GlStateManager} program and VAO bindings plus
 * FBO coalescing metrics. Pure Java (no LWJGL linkage) for offline unit verification.
 */
public final class GlStateCache {
    private static volatile boolean programAndVaoEnabled = detectSafeForProgramAndVao();
    private static int activeProgram = -1;
    private static int activeVao = -1;
    private static long fboCoalesced;
    private static long programBindsSkipped;
    private static long vaoBindsSkipped;

    private GlStateCache() {}

    private static boolean detectSafeForProgramAndVao() {
        try {
            var loader = net.fabricmc.loader.api.FabricLoader.getInstance();
            return !loader.isModLoaded("iris")
                    && !loader.isModLoaded("oculus")
                    && !loader.isModLoaded("vulkanmod");
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setProgramAndVaoEnabled(boolean enabled) {
        programAndVaoEnabled = enabled;
        if (!enabled) {
            activeProgram = -1;
            activeVao = -1;
        }
    }

    public static boolean canCacheProgramAndVao() {
        return programAndVaoEnabled;
    }

    /** Returns {@code true} if {@code program} is already bound and the GL call may be skipped. */
    public static boolean trySkipUseProgram(int program) {
        if (activeProgram == program) {
            programBindsSkipped++;
            return true;
        }
        activeProgram = program;
        return false;
    }

    public static void onDeleteProgram(int program) {
        if (activeProgram == program) {
            activeProgram = -1;
        }
    }

    /** Returns {@code true} if {@code vao} is already bound and the GL call may be skipped. */
    public static boolean trySkipBindVao(int vao) {
        if (activeVao == vao) {
            vaoBindsSkipped++;
            return true;
        }
        activeVao = vao;
        return false;
    }

    public static void onDeleteVao(int vao) {
        if (activeVao == vao) {
            activeVao = -1;
        }
    }

    public static void recordFboCoalesced() {
        fboCoalesced++;
    }

    public static void reset() {
        activeProgram = -1;
        activeVao = -1;
    }

    public static Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("programAndVaoCacheEnabled", programAndVaoEnabled);
        out.put("fboCoalesced", fboCoalesced);
        out.put("programBindsSkipped", programBindsSkipped);
        out.put("vaoBindsSkipped", vaoBindsSkipped);
        return out;
    }
}
