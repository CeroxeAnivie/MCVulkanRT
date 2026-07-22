#ifndef GS_GPU_SCENE_COMMON_GLSL
#define GS_GPU_SCENE_COMMON_GLSL

#include "gpuscene_abi.glsl"

const uint GS_INVALID_SLOT = 0xffffffffu;
const float GS_PI = 3.14159265358979323846;

layout(set = 0, binding = GPU_SCENE_BINDING_FRAME_UNIFORMS, std430)
readonly buffer GsFrameUniformWords { uint words[]; } gsFrame;
layout(set = 0, binding = GPU_SCENE_BINDING_TEXTURE_RECORDS, std430)
readonly buffer GsTextureRecordWords { uint words[]; } gsTextures;
layout(set = 0, binding = GPU_SCENE_BINDING_TEXTURE_PIXELS, std430)
readonly buffer GsTexturePixelWords { uint words[]; } gsTexturePixels;
layout(set = 0, binding = GPU_SCENE_BINDING_MATERIAL_RECORDS, std430)
readonly buffer GsMaterialRecordWords { uint words[]; } gsMaterials;
layout(set = 0, binding = GPU_SCENE_BINDING_MESH_RECORDS, std430)
readonly buffer GsMeshRecordWords { uint words[]; } gsMeshes;
layout(set = 0, binding = GPU_SCENE_BINDING_POSITIONS, std430)
readonly buffer GsPositionWords { uint words[]; } gsPositions;
layout(set = 0, binding = GPU_SCENE_BINDING_NORMALS, std430)
readonly buffer GsNormalWords { uint words[]; } gsNormals;
layout(set = 0, binding = GPU_SCENE_BINDING_TANGENTS, std430)
readonly buffer GsTangentWords { uint words[]; } gsTangents;
layout(set = 0, binding = GPU_SCENE_BINDING_TEXCOORDS, std430)
readonly buffer GsTexcoordWords { uint words[]; } gsTexcoords;
layout(set = 0, binding = GPU_SCENE_BINDING_COLORS, std430)
readonly buffer GsColorWords { uint words[]; } gsColors;
layout(set = 0, binding = GPU_SCENE_BINDING_LIGHTMAP_COORDINATES, std430)
readonly buffer GsLightmapCoordinateWords { uint words[]; } gsLightmapCoordinates;
layout(set = 0, binding = GPU_SCENE_BINDING_INDICES, std430)
readonly buffer GsIndexWords { uint words[]; } gsIndices;
layout(set = 0, binding = GPU_SCENE_BINDING_TRIANGLE_MATERIAL_SLOTS, std430)
readonly buffer GsTriangleMaterialWords { uint words[]; } gsTriangleMaterials;
layout(set = 0, binding = GPU_SCENE_BINDING_INSTANCE_RECORDS, std430)
readonly buffer GsInstanceRecordWords { uint words[]; } gsInstances;
layout(set = 0, binding = GPU_SCENE_BINDING_LIGHT_RECORDS, std430)
readonly buffer GsLightRecordWords { uint words[]; } gsLights;

struct GpuScenePayload {
    vec4 worldPositionAndDistance;
    vec4 worldNormalAndRoughness;
    vec4 baseColorAndOpacity;
    vec4 emissiveAndMetallic;
    vec4 transmissionIor;
    uvec4 state;
};

uint64_t gsU64(uint lowWord, uint highWord)
{
    return uint64_t(lowWord) | (uint64_t(highWord) << uint64_t(32));
}

uint64_t gsRecordOffset(uint recordBase, uint offsetWord)
{
    return gsU64(gsMeshes.words[recordBase + offsetWord], gsMeshes.words[recordBase + offsetWord + 1u]);
}

uint gsWordIndex(uint64_t byteOffset)
{
    // Descriptor creation validates this narrowing against maxStorageBufferRange.
    return uint(byteOffset >> uint64_t(2));
}

bool gsOptionalOffsetPresent(uint recordBase, uint offsetWord)
{
    return gsMeshes.words[recordBase + offsetWord] != GS_INVALID_SLOT
        || gsMeshes.words[recordBase + offsetWord + 1u] != GS_INVALID_SLOT;
}

vec4 gsUnpackRgba8(uint packed)
{
    return vec4(
        float(packed & 0xffu),
        float((packed >> 8u) & 0xffu),
        float((packed >> 16u) & 0xffu),
        float((packed >> 24u) & 0xffu)
    ) * (1.0 / 255.0);
}

vec3 gsSrgbToLinear(vec3 value)
{
    bvec3 low = lessThanEqual(value, vec3(0.04045));
    vec3 linearLow = value * (1.0 / 12.92);
    vec3 linearHigh = pow((value + vec3(0.055)) * (1.0 / 1.055), vec3(2.4));
    return mix(linearHigh, linearLow, low);
}

float gsFiniteDoubleAsFloat(uint lowWord, uint highWord)
{
    uint exponent = (highWord >> 20u) & 0x7ffu;
    uint highMantissa = highWord & 0xfffffu;
    if (exponent == 0u && highMantissa == 0u && lowWord == 0u) return 0.0;
    float fraction = float(highMantissa) * 9.5367431640625e-7
        + float(lowWord) * 2.220446049250313e-16;
    float magnitude = exponent == 0u
        ? ldexp(fraction, -1022)
        : ldexp(1.0 + fraction, int(exponent) - 1023);
    return (highWord & 0x80000000u) == 0u ? magnitude : -magnitude;
}

vec3 gsFrameVec3(uint word)
{
    return vec3(
        uintBitsToFloat(gsFrame.words[word]),
        uintBitsToFloat(gsFrame.words[word + 1u]),
        uintBitsToFloat(gsFrame.words[word + 2u])
    );
}

vec3 gsFrameCameraPosition()
{
    uint word = GPU_SCENE_FRAME_CAMERA_POSITION_WORD;
    return vec3(
        gsFiniteDoubleAsFloat(gsFrame.words[word], gsFrame.words[word + 1u]),
        gsFiniteDoubleAsFloat(gsFrame.words[word + 2u], gsFrame.words[word + 3u]),
        gsFiniteDoubleAsFloat(gsFrame.words[word + 4u], gsFrame.words[word + 5u])
    );
}

vec3 gsSkyRadiance(vec3 rayDirection)
{
    vec3 sky = gsFrameVec3(GPU_SCENE_FRAME_SKY_COLOR_WORD);
    float ambient = uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_AMBIENT_INTENSITY_WORD]);
    vec3 sunDirection = normalize(gsFrameVec3(GPU_SCENE_FRAME_SUN_DIRECTION_WORD));
    vec3 sunColor = gsFrameVec3(GPU_SCENE_FRAME_SUN_COLOR_WORD);
    float sunIntensity = uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_SUN_INTENSITY_WORD]);
    float horizon = 0.35 + 0.65 * clamp(rayDirection.y * 0.5 + 0.5, 0.0, 1.0);
    float sunDisk = smoothstep(0.9995, 0.9999, dot(normalize(rayDirection), -sunDirection));
    return sky * max(ambient, 0.05) * horizon + sunColor * sunIntensity * sunDisk;
}

uint gsInstanceMeshSlot(uint instanceSlot)
{
    uint base = instanceSlot * GPU_SCENE_INSTANCE_RECORD_WORDS;
    return gsInstances.words[base + GPU_SCENE_INSTANCE_MESH_SLOT_WORD];
}

float gsInstanceSurfaceVisibility(uint instanceSlot)
{
    uint base = instanceSlot * GPU_SCENE_INSTANCE_RECORD_WORDS;
    return clamp(uintBitsToFloat(
        gsInstances.words[base + GPU_SCENE_INSTANCE_SURFACE_VISIBILITY_WORD]
    ), 0.0, 1.0);
}

vec4 gsApplySurfaceVisibility(vec4 color, uint instanceSlot)
{
    vec4 fogColor = vec4(
        gsFrameVec3(GPU_SCENE_FRAME_FOG_COLOR_WORD),
        uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_FOG_COLOR_WORD + 3u])
    );
    return mix(
        fogColor * vec4(1.0, 1.0, 1.0, color.a),
        color,
        gsInstanceSurfaceVisibility(instanceSlot)
    );
}

uint gsMeshBase(uint meshSlot)
{
    return meshSlot * GPU_SCENE_MESH_RECORD_WORDS;
}

uvec3 gsTriangleIndices(uint meshBase, uint primitive)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_INDEX_OFFSET_WORD))
        + primitive * 3u;
    return uvec3(gsIndices.words[base], gsIndices.words[base + 1u], gsIndices.words[base + 2u]);
}

uint gsTriangleMaterialSlot(uint meshBase, uint primitive)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_TRIANGLE_MATERIAL_OFFSET_WORD));
    return gsTriangleMaterials.words[base + primitive];
}

vec3 gsPosition(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_POSITION_OFFSET_WORD)) + vertex * 3u;
    return vec3(uintBitsToFloat(gsPositions.words[base]),
        uintBitsToFloat(gsPositions.words[base + 1u]), uintBitsToFloat(gsPositions.words[base + 2u]));
}

vec3 gsNormal(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_NORMAL_OFFSET_WORD)) + vertex * 3u;
    return vec3(uintBitsToFloat(gsNormals.words[base]),
        uintBitsToFloat(gsNormals.words[base + 1u]), uintBitsToFloat(gsNormals.words[base + 2u]));
}

vec4 gsTangent(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_TANGENT_OFFSET_WORD)) + vertex * 4u;
    return vec4(uintBitsToFloat(gsTangents.words[base]),
        uintBitsToFloat(gsTangents.words[base + 1u]), uintBitsToFloat(gsTangents.words[base + 2u]),
        uintBitsToFloat(gsTangents.words[base + 3u]));
}

vec2 gsTexcoord(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_TEXCOORD_OFFSET_WORD)) + vertex * 2u;
    return vec2(uintBitsToFloat(gsTexcoords.words[base]),
        uintBitsToFloat(gsTexcoords.words[base + 1u]));
}

vec4 gsVertexColor(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(meshBase, GPU_SCENE_MESH_COLOR_OFFSET_WORD)) + vertex;
    return gsUnpackRgba8(gsColors.words[base]);
}

vec2 gsLightmapCoordinate(uint meshBase, uint vertex)
{
    uint base = gsWordIndex(gsRecordOffset(
        meshBase,
        GPU_SCENE_MESH_LIGHTMAP_COORDINATE_OFFSET_WORD
    )) + vertex * 2u;
    return vec2(
        uintBitsToFloat(gsLightmapCoordinates.words[base]),
        uintBitsToFloat(gsLightmapCoordinates.words[base + 1u])
    );
}

int gsAddressIndex(int index, int extent, uint addressMode)
{
    if (addressMode == GPU_SCENE_ADDRESS_REPEAT) {
        int wrapped = index % extent;
        return wrapped < 0 ? wrapped + extent : wrapped;
    }
    return clamp(index, 0, extent - 1);
}

vec4 gsTextureTexelLevel(uint textureBase, int x, int y, uint level);
vec4 gsSampleTextureLevel(uint textureSlot, vec2 uv, uint requestedLevel);

vec4 gsTextureTexel(uint textureBase, int x, int y)
{
    return gsTextureTexelLevel(textureBase, x, y, 0u);
}

uint64_t gsTextureLevelOffset(uint textureBase, uint level)
{
    uint width = gsTextures.words[textureBase + GPU_SCENE_TEXTURE_WIDTH_WORD];
    uint height = gsTextures.words[textureBase + GPU_SCENE_TEXTURE_HEIGHT_WORD];
    uint64_t offset = uint64_t(0);
    for (uint current = 0u; current < level; current++) {
        uint levelWidth = max(1u, width >> current);
        uint levelHeight = max(1u, height >> current);
        offset += uint64_t(levelWidth) * uint64_t(levelHeight) * uint64_t(4u);
    }
    return offset;
}

vec4 gsTextureTexelLevel(uint textureBase, int x, int y, uint level)
{
    int width = max(1, int(gsTextures.words[textureBase + GPU_SCENE_TEXTURE_WIDTH_WORD] >> level));
    int height = max(1, int(gsTextures.words[textureBase + GPU_SCENE_TEXTURE_HEIGHT_WORD] >> level));
    x = gsAddressIndex(x, width, gsTextures.words[textureBase + GPU_SCENE_TEXTURE_ADDRESS_U_WORD]);
    y = gsAddressIndex(y, height, gsTextures.words[textureBase + GPU_SCENE_TEXTURE_ADDRESS_V_WORD]);
    uint64_t byteOffset = gsU64(
        gsTextures.words[textureBase + GPU_SCENE_TEXTURE_PIXEL_OFFSET_WORD],
        gsTextures.words[textureBase + GPU_SCENE_TEXTURE_PIXEL_OFFSET_WORD + 1u]
    ) + gsTextureLevelOffset(textureBase, level)
        + uint64_t(y) * uint64_t(width * 4)
        + uint64_t(x) * uint64_t(4);
    vec4 value = gsUnpackRgba8(gsTexturePixels.words[gsWordIndex(byteOffset)]);
    if (gsTextures.words[textureBase + GPU_SCENE_TEXTURE_COLOR_SPACE_WORD]
            == GPU_SCENE_COLOR_SPACE_SRGB) {
        value.rgb = gsSrgbToLinear(value.rgb);
    }
    return value;
}

vec4 gsSampleTexture(uint textureSlot, vec2 uv)
{
    return gsSampleTextureLevel(textureSlot, uv, 0u);
}

vec4 gsSampleTextureLevel(uint textureSlot, vec2 uv, uint requestedLevel)
{
    if (textureSlot == GS_INVALID_SLOT) return vec4(1.0);
    uint base = textureSlot * GPU_SCENE_TEXTURE_RECORD_WORDS;
    if ((gsTextures.words[base + GPU_SCENE_TEXTURE_FLAGS_WORD] & GPU_SCENE_FLAG_ACTIVE) == 0u) {
        return vec4(1.0);
    }
    uint level = min(
        requestedLevel,
        gsTextures.words[base + GPU_SCENE_TEXTURE_MIP_LEVEL_COUNT_WORD] - 1u
    );
    vec2 extent = vec2(
        max(1u, gsTextures.words[base + GPU_SCENE_TEXTURE_WIDTH_WORD] >> level),
        max(1u, gsTextures.words[base + GPU_SCENE_TEXTURE_HEIGHT_WORD] >> level)
    );
    if (gsTextures.words[base + GPU_SCENE_TEXTURE_FILTER_WORD] == GPU_SCENE_FILTER_NEAREST) {
        ivec2 coordinate = ivec2(floor(uv * extent));
        return gsTextureTexelLevel(base, coordinate.x, coordinate.y, level);
    }
    vec2 samplePosition = uv * extent - vec2(0.5);
    ivec2 lower = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec4 c00 = gsTextureTexelLevel(base, lower.x, lower.y, level);
    vec4 c10 = gsTextureTexelLevel(base, lower.x + 1, lower.y, level);
    vec4 c01 = gsTextureTexelLevel(base, lower.x, lower.y + 1, level);
    vec4 c11 = gsTextureTexelLevel(base, lower.x + 1, lower.y + 1, level);
    return mix(mix(c00, c10, fraction.x), mix(c01, c11, fraction.x), fraction.y);
}

vec3 gsBarycentrics(vec2 hitAttributes)
{
    return vec3(1.0 - hitAttributes.x - hitAttributes.y, hitAttributes.x, hitAttributes.y);
}

vec2 gsTriangleTexcoord(uint meshBase, uvec3 indices, vec3 barycentrics)
{
    if (!gsOptionalOffsetPresent(meshBase, GPU_SCENE_MESH_TEXCOORD_OFFSET_WORD)) return vec2(0.0);
    return gsTexcoord(meshBase, indices.x) * barycentrics.x
        + gsTexcoord(meshBase, indices.y) * barycentrics.y
        + gsTexcoord(meshBase, indices.z) * barycentrics.z;
}

vec4 gsTriangleColor(uint meshBase, uvec3 indices, vec3 barycentrics)
{
    if (!gsOptionalOffsetPresent(meshBase, GPU_SCENE_MESH_COLOR_OFFSET_WORD)) return vec4(1.0);
    return gsVertexColor(meshBase, indices.x) * barycentrics.x
        + gsVertexColor(meshBase, indices.y) * barycentrics.y
        + gsVertexColor(meshBase, indices.z) * barycentrics.z;
}

vec4 gsSampleLightmap(vec2 uv)
{
    vec2 position = clamp(uv, vec2(0.0), vec2(1.0)) * 15.0;
    uvec2 lower = uvec2(floor(position));
    uvec2 upper = min(lower + uvec2(1u), uvec2(15u));
    vec2 fraction = fract(position);
    uint i00 = GPU_SCENE_FRAME_LIGHTMAP_WORD + lower.x * 16u + lower.y;
    uint i10 = GPU_SCENE_FRAME_LIGHTMAP_WORD + upper.x * 16u + lower.y;
    uint i01 = GPU_SCENE_FRAME_LIGHTMAP_WORD + lower.x * 16u + upper.y;
    uint i11 = GPU_SCENE_FRAME_LIGHTMAP_WORD + upper.x * 16u + upper.y;
    vec4 c00 = gsUnpackRgba8(gsFrame.words[i00]);
    vec4 c10 = gsUnpackRgba8(gsFrame.words[i10]);
    vec4 c01 = gsUnpackRgba8(gsFrame.words[i01]);
    vec4 c11 = gsUnpackRgba8(gsFrame.words[i11]);
    return mix(mix(c00, c10, fraction.x), mix(c01, c11, fraction.x), fraction.y);
}

vec4 gsTriangleLightmapModulatedColor(uint meshBase, uvec3 indices, vec3 barycentrics)
{
    if (!gsOptionalOffsetPresent(
            meshBase,
            GPU_SCENE_MESH_LIGHTMAP_COORDINATE_OFFSET_WORD
    )) return gsTriangleColor(meshBase, indices, barycentrics);
    // Match terrain.vsh: each vertex samples UV2 and multiplies Color before the rasterizer
    // interpolates the product. Interpolating UV2 first changes smooth-AO gradients.
    vec4 c0 = gsVertexColor(meshBase, indices.x)
        * gsSampleLightmap(gsLightmapCoordinate(meshBase, indices.x));
    vec4 c1 = gsVertexColor(meshBase, indices.y)
        * gsSampleLightmap(gsLightmapCoordinate(meshBase, indices.y));
    vec4 c2 = gsVertexColor(meshBase, indices.z)
        * gsSampleLightmap(gsLightmapCoordinate(meshBase, indices.z));
    return c0 * barycentrics.x + c1 * barycentrics.y + c2 * barycentrics.z;
}

#endif
