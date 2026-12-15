#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

// Binding 0 (stepRate = 0, static 4-corner unit quad)
layout(location = 0) in vec2 CornerXY;
layout(location = 1) in vec2 UVSelect;

// Binding 1 (stepRate = 1, 56-byte per-particle instance matching QuadParticleRenderState.Storage)
layout(location = 2) in vec3 InstPos;
layout(location = 3) in vec4 InstRot;
layout(location = 4) in float InstScale;
layout(location = 5) in vec4 InstUVBounds;
layout(location = 6) in vec4 InstColor;
layout(location = 7) in ivec2 InstUV2;

uniform sampler2D Sampler2;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec2 texCoord0;
layout(location = 3) out vec4 vertexColor;

void main() {
    float qx = InstRot.x;
    float qy = InstRot.y;
    float qz = InstRot.z;
    float qw = InstRot.w;
    float xx = qx * qx;
    float yy = qy * qy;
    float zz = qz * qz;
    float ww = qw * qw;
    float xy = qx * qy;
    float xz = qx * qz;
    float yz = qy * qz;
    float xw = qx * qw;
    float yw = qy * qw;
    float zw = qz * qw;

    float inv = 1.0 / (xx + yy + zz + ww);
    float cx = CornerXY.x;
    float cy = CornerXY.y;

    // Exact JOML Vector3f(cx, cy, 0).rotate(Quaternionf(qx, qy, qz, qw)) (unit and non-unit).
    vec3 rotated = vec3(
        ((xx - yy - zz + ww) * inv) * cx + (2.0 * (xy - zw) * inv) * cy,
        (2.0 * (xy + zw) * inv) * cx + ((yy - xx - zz + ww) * inv) * cy,
        (2.0 * (xz - yw) * inv) * cx + (2.0 * (yz + xw) * inv) * cy
    );
    vec3 pos = rotated * InstScale + InstPos;

    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    texCoord0 = vec2(
        UVSelect.x > 0.5 ? InstUVBounds.y : InstUVBounds.x,
        UVSelect.y > 0.5 ? InstUVBounds.w : InstUVBounds.z
    );
    vertexColor = InstColor * sample_lightmap(Sampler2, InstUV2);
}
