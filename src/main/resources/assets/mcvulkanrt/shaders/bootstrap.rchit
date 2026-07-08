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

const uint BOOTSTRAP_SENTINEL_DIRECTION = 255u;
const uint FLAG_LIQUID = 4u;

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

vec3 unpackMapColor(uint packedRgb)
{
    return vec3(
        float((packedRgb >> 16u) & 0xffu) / 255.0,
        float((packedRgb >> 8u) & 0xffu) / 255.0,
        float(packedRgb & 0xffu) / 255.0
    );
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

void main()
{
    uvec4 section = sectionRecords.sections[gl_InstanceCustomIndexEXT];
    uint totalFaceCount = max(section.y, 1u);
    uint secondGeometryFaceOffset = min(section.z, totalFaceCount);
    uint rawFaceIndex = gl_PrimitiveID / 2u;
    uint faceIndex;
    if (gl_GeometryIndexEXT == 0u || secondGeometryFaceOffset == 0u) {
        uint firstGeometryFaceCount = secondGeometryFaceOffset == 0u
            ? totalFaceCount
            : secondGeometryFaceOffset;
        faceIndex = min(rawFaceIndex, max(firstGeometryFaceCount, 1u) - 1u);
    } else {
        uint secondGeometryFaceCount = max(totalFaceCount - secondGeometryFaceOffset, 1u);
        uint localSecondFaceIndex = rawFaceIndex >= secondGeometryFaceOffset
            ? rawFaceIndex - secondGeometryFaceOffset
            : rawFaceIndex;
        faceIndex = secondGeometryFaceOffset + min(localSecondFaceIndex, secondGeometryFaceCount - 1u);
    }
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
    uint textureId = textureInfo & 0x7fffffffu;
    bool tinted = (textureInfo & 0x80000000u) != 0u;
    vec3 baseColor;
    if (textureId == 0u && face.z != 0u) {
        baseColor = unpackMapColor(face.z);
    } else {
        vec4 texel = sampleTextureNearest(textureId, primitiveUv(gl_PrimitiveID, faceUv));
        baseColor = texel.rgb;
        if (tinted && face.z != 0u) {
            baseColor *= unpackMapColor(face.z);
        }
    }
    if (fluidAmount > 0u) {
        float fluid = clamp(float(fluidAmount) / 8.0, 0.0, 1.0);
        baseColor = mix(baseColor, vec3(0.12, 0.42, 0.95), 0.35 + 0.45 * fluid);
    }
    float emissive = clamp(float(lightEmission) / 15.0, 0.0, 1.0);
    float shade = mix(faceShade(direction), 1.0, emissive);
    payload = vec4(min(baseColor * shade + baseColor * emissive * 0.35, vec3(1.0)), gl_HitTEXT);
}
