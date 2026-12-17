package dev.felle.optimizations.mixin.render.shader;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.opengl.GlPipelineRecompiler;
import com.mojang.renderpearl.frontend.shaders.SpvUtil;
import com.mojang.renderpearl.util.ShaderCompileException;
import org.lwjgl.PointerBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Route failed SPIRV-Cross output calls through the backend's normal shader error handling. */
@Mixin(value = GlPipelineRecompiler.class, remap = false)
public abstract class SpvcResultMixin {
    @WrapOperation(method = "decompileShader", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/spvc/Spvc;spvc_compiler_create_compiler_options(JLorg/lwjgl/PointerBuffer;)I"),
            require = 1, allow = 1)
    private int fellesopt$createOptions(long compiler, PointerBuffer out, Operation<Integer> call)
            throws ShaderCompileException {
        return fellesopt$checkedOutput(compiler, out, call, "create SPIRV-Cross compiler options");
    }

    @WrapOperation(method = "decompileShader", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/util/spvc/Spvc;spvc_compiler_compile(JLorg/lwjgl/PointerBuffer;)I"),
            require = 1, allow = 1)
    private int fellesopt$compileGlsl(long compiler, PointerBuffer out, Operation<Integer> call)
            throws ShaderCompileException {
        return fellesopt$checkedOutput(compiler, out, call, "compile GLSL with SPIRV-Cross");
    }

    @Unique
    private static int fellesopt$checkedOutput(long compiler, PointerBuffer out, Operation<Integer> call,
                                               String action) throws ShaderCompileException {
        // The backend reads slot zero. LWJGL writes at the current position.
        if (compiler == 0L || out == null || out.position() != 0 || !out.hasRemaining()) {
            throw new ShaderCompileException("Invalid arguments to " + action);
        }
        // This stack slot still contains a compiler or resource handle from the previous call.
        // Clearing the slot leaves the locally saved handle and context ownership intact.
        out.put(0, 0L);
        int result = call.call(compiler, out);
        SpvUtil.throwIfError(result, action);
        if (out.get(0) == 0L) throw new ShaderCompileException("Missing output from " + action);
        dev.felle.optimizations.render.shader.ShaderTranslations.checkedOutput();
        return result;
    }
}
