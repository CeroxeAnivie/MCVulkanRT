#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;

layout(set = 0, binding = 7, std430) readonly buffer DynamicSceneBuffer
{
    uvec4 info;
    uvec4 counts;
    vec4 skyZenith;
    vec4 skyHorizon;
    vec4 primaryLightDirectionIntensity;
    vec4 primaryLightColorFlags;
    vec4 lightmapFactors0;
    vec4 lightmapFactors1;
    vec4 lightmapBlockTint;
    vec4 lightmapSkyColor;
    vec4 lightmapAmbientColor;
    vec4 lightmapNightVisionColor;
    uvec4 lightmapPackedRgba[64];
    vec4 celestialDirectionRadius[8];
    uvec4 celestialColorKind[8];
    vec4 primitivePositionRadius[64];
    uvec4 primitiveColorKind[64];
    vec4 particlePositionSize[256];
    uvec4 particleColorKind[256];
    vec4 beamStartRadius[32];
    vec4 beamEndFlags[32];
    uvec4 beamColorKind[32];
    vec4 localLightPositionRadius[64];
    uvec4 localLightColorKindIntensity[64];
} dynamicScene;

const uint MAX_CELESTIAL_BODIES = 8u;
const vec3 DEFAULT_MISS_COLOR = vec3(92.0 / 255.0, 148.0 / 255.0, 224.0 / 255.0);

vec3 unpackRgba8(uint packedRgba)
{
    return vec3(
        float(packedRgba & 0xffu) / 255.0,
        float((packedRgba >> 8u) & 0xffu) / 255.0,
        float((packedRgba >> 16u) & 0xffu) / 255.0
    );
}

float unpackAlpha8(uint packedRgba)
{
    return float((packedRgba >> 24u) & 0xffu) / 255.0;
}

vec3 dynamicSkyColor(vec3 rayDirection)
{
    if (dynamicScene.info.w == 0u) {
        return DEFAULT_MISS_COLOR;
    }

    float up = clamp(rayDirection.y * 0.5 + 0.5, 0.0, 1.0);
    vec3 color = mix(dynamicScene.skyHorizon.rgb, dynamicScene.skyZenith.rgb, up);
    uint celestialCount = min(dynamicScene.info.z, MAX_CELESTIAL_BODIES);
    for (uint index = 0u; index < MAX_CELESTIAL_BODIES; index++) {
        if (index >= celestialCount) {
            continue;
        }
        vec4 directionRadius = dynamicScene.celestialDirectionRadius[index];
        vec3 bodyDirection = normalize(directionRadius.xyz);
        float angularRadius = max(directionRadius.w, 0.0001);
        float alignment = dot(rayDirection, bodyDirection);
        float inner = cos(angularRadius);
        float outer = cos(angularRadius * 1.35);
        float disc = smoothstep(outer, inner, alignment);
        uvec4 colorKind = dynamicScene.celestialColorKind[index];
        vec3 bodyColor = unpackRgba8(colorKind.x) * max(uintBitsToFloat(colorKind.w), 0.0);
        float alpha = unpackAlpha8(colorKind.x);
        color = mix(color, bodyColor, clamp(disc * alpha, 0.0, 1.0));
    }
    return clamp(color, vec3(0.0), vec3(1.0));
}

void main()
{
    payload = vec4(dynamicSkyColor(normalize(gl_WorldRayDirectionEXT)), -1.0);
}
