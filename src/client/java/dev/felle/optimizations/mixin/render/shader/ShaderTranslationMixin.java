package dev.felle.optimizations.mixin.render.shader;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline.CreateInfo.Shader;
import com.mojang.renderpearl.backend.opengl.GlPipelineRecompiler;
import com.mojang.renderpearl.frontend.shaders.SPIRVModule;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.felle.optimizations.render.shader.ShaderTranslations;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = GlPipelineRecompiler.class, remap = false)
public abstract class ShaderTranslationMixin {
    @Shadow @Final private boolean drawParametersSupported;
    @Shadow @Final private static boolean IS_MACOS;
    @Shadow @Final private static boolean SHADER_DEBUG_MODE;
    @Unique private final ShaderTranslations fellesopt$translations = new ShaderTranslations();

    @WrapMethod(method = "decompileShader", require = 1, allow = 1)
    private String fellesopt$reuseTranslation(Shader shader, Operation<String> original)
            throws ShaderCompileException {
        var module = shader.module();
        if (module.getClass() != SPIRVModule.class) return original.call(shader);
        String flags = (drawParametersSupported ? "dp1" : "dp0")
            + (IS_MACOS ? "_mac1" : "_mac0")
            + (SHADER_DEBUG_MODE ? "_dbg1" : "_dbg0");
        return fellesopt$translations.translate(module.spv(), module.type().name(),
                shader.entryPoint(), flags, () -> original.call(shader));
    }
}
