// Ported from OpenHarmony graphics_effect, src/effect/shader/ge_point_light_shader.cpp
// (https://github.com/openharmony/graphic_graphics_effect),
// Copyright (c) 2026 Huawei Device Co., Ltd., Apache License 2.0.
// Changes: rewritten as AGSL for a single light and plain rounded corners, guarded against zero-length
// normals, split into face and rim strength, and returned as premultiplied light to be added. See NOTICE.

package dev.glass.soundbar

/** One light above the panel. It brightens the face of a surface softly and the edge that faces it strongly. */
internal const val GlassPointLightShader = """
uniform float2 uSize;
uniform float uCorner;
uniform float3 uLight;
uniform float uReach;
uniform float uRim;
uniform float uFace;
uniform float uEdge;

float sdBox(float2 p) {
    float2 q = abs(p - uSize * 0.5) - (uSize * 0.5 - uCorner);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uCorner;
}

float height(float2 p, float r) {
    float d = -sdBox(p);
    if (d <= 0.0) return 0.0;
    if (d >= r) return r;
    return sqrt(max(2.0 * r * d - d * d, 0.0));
}

half4 main(float2 p) {
    float d = sdBox(p);
    if (d > 1.0) return half4(0.0);
    float2 slope = float2(
        height(p - float2(1.0, 0.0), uRim) - height(p + float2(1.0, 0.0), uRim),
        height(p - float2(0.0, 1.0), uRim) - height(p + float2(0.0, 1.0), uRim));
    float3 normal = normalize(float3(slope * 1.6, 1.0));

    float3 toLight = float3(uLight.xy - p, uLight.z);
    float3 dir = normalize(toLight);
    float away = length(toLight) / uReach;
    float fade = (1.0 - smoothstep(0.55, 1.0, away)) / (1.0 + 2.2 * away * away);

    float face = pow(max(dir.z, 0.0), 1.6) * uFace;
    // The edge keeps some light all the way round, so that a neighbour reads as one lit ring.
    float facing = max(dot(normal, dir), 0.0);
    float band = 1.0 - smoothstep(0.0, uRim, -d);
    float rim = band * (0.35 + 0.65 * facing * facing) * uEdge;

    float cover = 1.0 - smoothstep(-1.0, 0.5, d);
    float light = clamp((face + rim) * fade * cover, 0.0, 1.0);
    return half4(half3(light), light);
}
"""
