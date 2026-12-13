#version 330
#extension GL_ARB_separate_shader_objects : require
#extension GL_ARB_gpu_shader5 : enable

#ifdef GL_ARB_gpu_shader5
#define FELLES_PRECISE precise
#else
#define FELLES_PRECISE
#endif

#if defined(PER_FACE_LIGHTING) || !defined(NO_CARDINAL_LIGHTING)
#include <minecraft:light.glsl>
#endif
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

// Binding 0 (stepRate = 0, static ModelPart local vertex data: 36 B/vertex)
// Under Sodium, CubeOrigin = cuboid origin and CubeDelta = basis-vector offset (sizeX/Y/Z or 0),
// matching Sodium EntityRenderer.prepareVertices bit-for-bit. Under stock Fabric, CubeDelta = (0,0,0).
layout(location = 0) in vec3 CubeOrigin;
layout(location = 1) in vec3 CubeDelta;
layout(location = 2) in vec2 UV0;
layout(location = 3) in vec3 LocalNormal;

// Binding 1 (stepRate = 1, 116-byte per-ModelPart instance record)
layout(location = 4) in vec4 PoseRow0;
layout(location = 5) in vec4 PoseRow1;
layout(location = 6) in vec4 PoseRow2;
layout(location = 7) in vec4 NormRow0;
layout(location = 8) in vec3 NormRow1;
layout(location = 9) in vec3 NormRow2;
layout(location = 10) in vec4 InstColor;
layout(location = 11) in ivec2 InstUV1;
layout(location = 12) in ivec2 InstUV2;
layout(location = 13) in vec4 InstUvRemap;

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler1;
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;

#ifdef PER_FACE_LIGHTING
layout(location = 2) out vec4 vertexPerFaceColorBack;
layout(location = 3) out vec4 vertexPerFaceColorFront;
#else
layout(location = 2) out vec4 vertexColor;
#endif

#ifndef EMISSIVE
layout(location = 4) out vec4 lightMapColor;
#endif

#ifndef NO_OVERLAY
layout(location = 5) out vec4 overlayColor;
#endif

layout(location = 6) out vec2 texCoord0;
#ifdef GLINT
layout(location = 7) out vec2 texCoordGlint;
#endif

void main() {
    // Exact right-associative transformPosition(CubeOrigin) matching MatrixHelper.transformPosition (no FMA contraction)
    FELLES_PRECISE float px = PoseRow0.x * CubeOrigin.x;
    FELLES_PRECISE float py = PoseRow0.y * CubeOrigin.y;
    FELLES_PRECISE float pz = PoseRow0.z * CubeOrigin.z;
    FELLES_PRECISE float v0x = px + (py + (pz + PoseRow0.w));
    FELLES_PRECISE float qx = PoseRow1.x * CubeOrigin.x;
    FELLES_PRECISE float qy = PoseRow1.y * CubeOrigin.y;
    FELLES_PRECISE float qz = PoseRow1.z * CubeOrigin.z;
    FELLES_PRECISE float v0y = qx + (qy + (qz + PoseRow1.w));
    FELLES_PRECISE float rx = PoseRow2.x * CubeOrigin.x;
    FELLES_PRECISE float ry = PoseRow2.y * CubeOrigin.y;
    FELLES_PRECISE float rz = PoseRow2.z * CubeOrigin.z;
    FELLES_PRECISE float v0z = rx + (ry + (rz + PoseRow2.w));
    FELLES_PRECISE vec3 v0 = vec3(v0x, v0y, v0z);
    // Exact Sodium EntityRenderer.prepareVertices sequential basis-vector addition: ((v0 + vX) + vY) + vZ
    FELLES_PRECISE vec3 vX = vec3(PoseRow0.x, PoseRow1.x, PoseRow2.x) * CubeDelta.x;
    FELLES_PRECISE vec3 vY = vec3(PoseRow0.y, PoseRow1.y, PoseRow2.y) * CubeDelta.y;
    FELLES_PRECISE vec3 vZ = vec3(PoseRow0.z, PoseRow1.z, PoseRow2.z) * CubeDelta.z;
    FELLES_PRECISE vec3 pos = ((v0 + vX) + vY) + vZ;

    vec3 n = vec3(
        dot(NormRow0.xyz, LocalNormal),
        dot(NormRow1, LocalNormal),
        dot(NormRow2, LocalNormal)
    );
    float lenSq = dot(n, n);
    if (lenSq > 0.0 && abs(lenSq - 1.0) > 1e-5) {
        n *= inversesqrt(lenSq);
    }
    // Match vanilla/Sodium RGBA8_SNORM normal quantization
    n = trunc(clamp(n, -1.0, 1.0) * 127.0) / 127.0;

    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);

#ifdef PER_FACE_LIGHTING
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, n);
    vertexPerFaceColorBack = minecraft_mix_light_separate(-light, InstColor);
    vertexPerFaceColorFront = minecraft_mix_light_separate(light, InstColor);
#elif defined(NO_CARDINAL_LIGHTING)
    vertexColor = InstColor;
#else
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, n, InstColor);
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
    lightMapColor = sample_lightmap(Sampler2, InstUV2);
#endif

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
    overlayColor = texelFetch(Sampler1, InstUV1, 0);
#endif

    vec2 uv = vec2(InstUvRemap.x + InstUvRemap.z * UV0.x, InstUvRemap.y + InstUvRemap.w * UV0.y);
    texCoord0 = uv;

#ifdef APPLY_TEXTURE_MATRIX
    texCoord0 = (TextureMat * vec4(uv, 0.0, 1.0)).xy;
#endif

#ifdef GLINT
    texCoordGlint = (TextureMat * vec4(uv, 0.0, 1.0)).xy;
#endif
}
