#version 330
#extension GL_ARB_separate_shader_objects : require
#extension GL_ARB_gpu_shader5 : enable

#ifdef GL_ARB_gpu_shader5
#define FELLES_PRECISE precise
#else
#define FELLES_PRECISE
#endif

#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

// Binding 0 (stepRate = 0, static persistent local mesh)
layout(location = 0) in vec3 LocalPos;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec3 LocalNormal;

// Binding 1 (stepRate = 1, per-instance live transform and material state)
layout(location = 3) in vec4 PoseRow0;
layout(location = 4) in vec4 PoseRow1;
layout(location = 5) in vec4 PoseRow2;
layout(location = 6) in vec4 NormRow0;
layout(location = 7) in vec3 NormRow1;
layout(location = 8) in vec3 NormRow2;
layout(location = 9) in vec4 InstColor;
layout(location = 10) in ivec2 InstUV1;
layout(location = 11) in ivec2 InstUV2;

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec4 lightMapColor;
layout(location = 4) out vec4 overlayColor;
layout(location = 5) out vec2 texCoord0;
#ifdef GLINT
layout(location = 6) out vec2 texCoordGlint;
#endif

void main() {
    // Match exact IEEE-754 right-associative arithmetic of MatrixHelper.transformPosition (no FMA contraction):
    FELLES_PRECISE float wx = (PoseRow0.x * LocalPos.x) + ((PoseRow0.y * LocalPos.y) + ((PoseRow0.z * LocalPos.z) + PoseRow0.w));
    FELLES_PRECISE float wy = (PoseRow1.x * LocalPos.x) + ((PoseRow1.y * LocalPos.y) + ((PoseRow1.z * LocalPos.z) + PoseRow1.w));
    FELLES_PRECISE float wz = (PoseRow2.x * LocalPos.x) + ((PoseRow2.y * LocalPos.y) + ((PoseRow2.z * LocalPos.z) + PoseRow2.w));
    vec3 worldPos = vec3(wx, wy, wz);

    vec3 n = vec3(
        dot(NormRow0.xyz, LocalNormal),
        dot(NormRow1, LocalNormal),
        dot(NormRow2, LocalNormal)
    );
    float lenSq = dot(n, n);
    if (lenSq > 0.0 && abs(lenSq - 1.0) > 1e-5) {
        n *= inversesqrt(lenSq);
    }
    // Match CPU RGBA8_SNORM normal quantization (truncation toward zero in [-127, 127] / 127.0).
    vec3 packedNormal = clamp(trunc(n * 127.0), vec3(-127.0), vec3(127.0)) / 127.0;

    gl_Position = ProjMat * ModelViewMat * vec4(worldPos, 1.0);
    sphericalVertexDistance = fog_spherical_distance(worldPos);
    cylindricalVertexDistance = fog_cylindrical_distance(worldPos);
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, packedNormal, InstColor);
    lightMapColor = sample_lightmap(Sampler2, InstUV2);
    overlayColor = texelFetch(Sampler1, InstUV1, 0);
    texCoord0 = UV0;
#ifdef GLINT
    texCoordGlint = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;
#endif
}
