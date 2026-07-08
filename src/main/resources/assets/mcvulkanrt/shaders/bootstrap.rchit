#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;
hitAttributeEXT vec2 hitAttributes;

layout(set = 0, binding = 2, std430) readonly buffer SectionRecords
{
    uvec4 sections[];
} sectionRecords;

layout(set = 0, binding = 3, std430) readonly buffer FaceRecords
{
    uvec4 faces[];
} faceRecords;

layout(set = 0, binding = 5, std430) readonly buffer TextureRecords
{
    uvec4 textures[];
} textureRecords;

layout(set = 0, binding = 6, std430) readonly buffer TexturePixels
{
    uint pixels[];
} texturePixels;

layout(set = 0, binding = 7, std430) readonly buffer DynamicSceneBuffer
{
    uvec4 info;
    uvec4 counts;
    vec4 skyZenith;
    vec4 skyHorizon;
    vec4 primaryLightDirectionIntensity;
    vec4 primaryLightColorFlags;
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

const uint BOOTSTRAP_SENTINEL_DIRECTION = 255u;
const uint FLAG_LIQUID = 4u;
const uint FLAG_VANILLA_LIGHT_KNOWN = 32u;
const uint MAX_DYNAMIC_LIGHTS = 64u;
const uint TEXTURE_INFO_TEXTURE_ID_MASK = 0x3fffffffu;
const uint TEXTURE_INFO_TINT_BIT = 0x80000000u;

vec3 fallbackBlockColor(uint blockStateId, uint materialFlags)
{
    if ((materialFlags & FLAG_LIQUID) != 0u) {
        return vec3(0.12, 0.42, 0.95);
    }

    uint value = blockStateId * 747796405u + 2891336453u;
    value = ((value >> ((value >> 28u) + 4u)) ^ value) * 277803737u;
    value = (value >> 22u) ^ value;
    /*
     * MapColor.NONE is common for special blocks that do not expose a stable
     * terrain color. A wide RGB hash makes those faces look like random broken
     * textures, so keep the fallback in a narrow natural range until the real
     * atlas/material system replaces this bootstrap model.
     */
    float variation = float(value & 0xffu) / 255.0;
    vec3 coolStone = vec3(0.42, 0.43, 0.42);
    vec3 warmEarth = vec3(0.58, 0.52, 0.42);
    return mix(coolStone, warmEarth, variation);
}

float faceShade(uint direction)
{
    if (direction == 2u) {
        return 0.52;
    }
    if (direction == 3u) {
        return 1.00;
    }
    if (direction == 0u || direction == 1u) {
        return 0.74;
    }
    if (direction == 4u) {
        return 0.64;
    }
    if (direction == 5u) {
        return 0.84;
    }
    return 0.70;
}

vec3 faceNormal(uint direction)
{
    if (direction == 0u) {
        return vec3(-1.0, 0.0, 0.0);
    }
    if (direction == 1u) {
        return vec3(1.0, 0.0, 0.0);
    }
    if (direction == 2u) {
        return vec3(0.0, -1.0, 0.0);
    }
    if (direction == 3u) {
        return vec3(0.0, 1.0, 0.0);
    }
    if (direction == 4u) {
        return vec3(0.0, 0.0, -1.0);
    }
    if (direction == 5u) {
        return vec3(0.0, 0.0, 1.0);
    }
    return vec3(0.0, 1.0, 0.0);
}

vec3 unpackMapColor(uint packedRgb)
{
    uint rgb = packedRgb & 0x00ffffffu;
    return vec3(
        float((rgb >> 16u) & 0xffu) / 255.0,
        float((rgb >> 8u) & 0xffu) / 255.0,
        float(rgb & 0xffu) / 255.0
    );
}

float lightmapBrightness(uint level)
{
    float normalized = float(min(level, 15u)) / 15.0;
    return normalized / max(4.0 - 3.0 * normalized, 0.0001);
}

float vanillaPackedLight(uint packedMapColorAndLight, uint materialFlags, float emissive)
{
    if ((materialFlags & FLAG_VANILLA_LIGHT_KNOWN) == 0u) {
        return -1.0;
    }
    uint packedLight = (packedMapColorAndLight >> 24u) & 0xffu;
    uint skyLight = (packedLight >> 4u) & 0x0fu;
    uint blockLight = packedLight & 0x0fu;
    blockLight = max(blockLight, uint(round(clamp(emissive, 0.0, 1.0) * 15.0)));
    return clamp(max(lightmapBrightness(skyLight), lightmapBrightness(blockLight)), 0.0, 1.0);
}

vec2 unpackUv16(uint packedUv)
{
    return vec2(
        float(packedUv & 0xffffu) / 65535.0,
        float((packedUv >> 16u) & 0xffffu) / 65535.0
    );
}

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

vec2 primitiveUv(uint primitiveId, uvec4 faceUv)
{
    vec3 barycentric = vec3(
        1.0 - hitAttributes.x - hitAttributes.y,
        hitAttributes.x,
        hitAttributes.y
    );
    vec2 uv0 = unpackUv16(faceUv.x);
    vec2 uv1 = unpackUv16(faceUv.y);
    vec2 uv2 = unpackUv16(faceUv.z);
    vec2 uv3 = unpackUv16(faceUv.w);
    if ((primitiveId & 1u) == 0u) {
        return uv0 * barycentric.x + uv1 * barycentric.y + uv2 * barycentric.z;
    }
    return uv0 * barycentric.x + uv2 * barycentric.y + uv3 * barycentric.z;
}

uint sectionFaceIndex(uint geometryIndex, uint primitiveId, uint secondGeometryFaceOffset, uint totalFaceCount)
{
    uint rawFaceIndex = primitiveId / 2u;
    if (geometryIndex == 0u || secondGeometryFaceOffset == 0u) {
        uint firstGeometryFaceCount = secondGeometryFaceOffset == 0u
            ? totalFaceCount
            : secondGeometryFaceOffset;
        return min(rawFaceIndex, max(firstGeometryFaceCount, 1u) - 1u);
    }

    /*
     * gl_PrimitiveID is local to the hit geometry. After the BLAS is split into
     * opaque and alpha-cutout geometry segments, the second segment must index
     * the reordered material table from secondGeometryFaceOffset + local face.
     * Subtracting the offset here corrupts dense leaf/cutout sections once the
     * masked geometry contains more faces than the opaque prefix.
     */
    uint secondGeometryFaceCount = max(totalFaceCount - secondGeometryFaceOffset, 1u);
    return secondGeometryFaceOffset + min(rawFaceIndex, secondGeometryFaceCount - 1u);
}

vec4 sampleTextureNearest(uint textureId, vec2 uv)
{
    uvec4 textureRecord = textureRecords.textures[textureId];
    uint pixelOffset = textureRecord.x;
    uint width = max(textureRecord.y, 1u);
    uint height = max(textureRecord.z, 1u);
    vec2 clampedUv = clamp(uv, vec2(0.0), vec2(1.0));
    uint x = min(uint(floor(clampedUv.x * float(width))), width - 1u);
    uint y = min(uint(floor(clampedUv.y * float(height))), height - 1u);
    uint packed = texturePixels.pixels[pixelOffset + y * width + x];
    return vec4(unpackRgba8(packed), unpackAlpha8(packed));
}

vec3 shadeWithDynamicLights(
    vec3 baseColor,
    vec3 hitPosition,
    vec3 normal,
    uint direction,
    float emissive,
    uint materialFlags,
    uint packedMapColorAndLight
)
{
    float vanillaDirectional = faceShade(direction);
    float packedLight = vanillaPackedLight(packedMapColorAndLight, materialFlags, emissive);
    vec3 lighting = packedLight >= 0.0
        ? vec3(max(packedLight, emissive)) * (0.86 + vanillaDirectional * 0.14)
        : vec3(0.36) + vec3(vanillaDirectional) * 0.60;

    if (dynamicScene.info.w != 0u) {
        vec3 primaryDirection = normalize(dynamicScene.primaryLightDirectionIntensity.xyz);
        float primaryIntensity = max(dynamicScene.primaryLightDirectionIntensity.w, 0.0);
        vec3 primaryColor = max(dynamicScene.primaryLightColorFlags.rgb, vec3(0.0));
        float ndl = max(dot(normal, -primaryDirection), 0.0);
        lighting += primaryColor * ndl * min(primaryIntensity, 4.0) * 0.32;

        uint localLightCount = min(dynamicScene.counts.w, MAX_DYNAMIC_LIGHTS);
        for (uint index = 0u; index < MAX_DYNAMIC_LIGHTS; index++) {
            if (index >= localLightCount) {
                continue;
            }
            vec4 positionRadius = dynamicScene.localLightPositionRadius[index];
            if (positionRadius.w <= 0.0) {
                continue;
            }
            vec3 delta = positionRadius.xyz - hitPosition;
            float distance2 = dot(delta, delta);
            float radius2 = max(positionRadius.w * positionRadius.w, 0.0001);
            float attenuation = clamp(1.0 - distance2 / radius2, 0.0, 1.0);
            if (attenuation <= 0.0) {
                continue;
            }
            vec3 lightDirection = normalize(delta);
            float normalFactor = 0.35 + 0.65 * max(dot(normal, lightDirection), 0.0);
            uvec4 packedLight = dynamicScene.localLightColorKindIntensity[index];
            vec3 lightColor = unpackRgba8(packedLight.x);
            float intensity = max(uintBitsToFloat(packedLight.z), 0.0);
            lighting += lightColor * attenuation * attenuation * normalFactor * min(intensity, 16.0) * 0.18;
        }
    }

    /*
     * Minecraft lighting is bounded by packed block/sky light, not by an
     * unbounded HDR light list. Clamp before material modulation so a dense
     * dynamic-light stream cannot bleach every texel into white.
     */
    lighting = min(lighting, vec3(1.85));
    lighting = max(lighting, vec3(emissive));
    return min(baseColor * lighting + baseColor * emissive * 0.45, vec3(1.0));
}

void main()
{
    uvec4 section = sectionRecords.sections[gl_InstanceCustomIndexEXT];
    uint totalFaceCount = max(section.y, 1u);
    uint secondGeometryFaceOffset = min(section.z, totalFaceCount);
    uint faceIndex = sectionFaceIndex(gl_GeometryIndexEXT, gl_PrimitiveID, secondGeometryFaceOffset, totalFaceCount);
    uint faceRecordIndex = (section.x + faceIndex) * 2u;
    uvec4 face = faceRecords.faces[faceRecordIndex];
    uvec4 faceUv = faceRecords.faces[faceRecordIndex + 1u];
    uint fluidAmount = face.y & 0xffu;
    uint direction = (face.y >> 8u) & 0xffu;
    uint lightEmission = (face.y >> 16u) & 0xffu;
    uint materialFlags = (face.y >> 24u) & 0xffu;

    if (direction == BOOTSTRAP_SENTINEL_DIRECTION) {
        payload = vec4(32.0 / 255.0, 128.0 / 255.0, 1.0, gl_HitTEXT);
        return;
    }

    uint textureInfo = face.w;
    uint textureId = textureInfo & TEXTURE_INFO_TEXTURE_ID_MASK;
    bool tinted = (textureInfo & TEXTURE_INFO_TINT_BIT) != 0u;
    uint mapRgb = face.z & 0x00ffffffu;
    vec3 baseColor;
    if (textureId == 0u && mapRgb != 0u) {
        baseColor = unpackMapColor(face.z);
    } else {
        vec4 texel = sampleTextureNearest(textureId, primitiveUv(gl_PrimitiveID, faceUv));
        baseColor = texel.rgb;
        if (tinted && mapRgb != 0u) {
            baseColor *= unpackMapColor(face.z);
        }
    }
    if (fluidAmount > 0u) {
        float fluid = clamp(float(fluidAmount) / 8.0, 0.0, 1.0);
        baseColor = mix(baseColor, vec3(0.12, 0.42, 0.95), 0.35 + 0.45 * fluid);
    }
    float emissive = clamp(float(lightEmission) / 15.0, 0.0, 1.0);
    vec3 hitPosition = gl_WorldRayOriginEXT + gl_WorldRayDirectionEXT * gl_HitTEXT;
    vec3 normal = faceNormal(direction);
    payload = vec4(
        shadeWithDynamicLights(baseColor, hitPosition, normal, direction, emissive, materialFlags, face.z),
        gl_HitTEXT
    );
}
