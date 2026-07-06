#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;
hitAttributeEXT vec2 hitAttributes;

layout(set = 0, binding = 2, std430) readonly buffer SectionRecords
{
    uvec2 sections[];
} sectionRecords;

layout(set = 0, binding = 3, std430) readonly buffer FaceRecords
{
    uvec2 faces[];
} faceRecords;

const uint BOOTSTRAP_SENTINEL_DIRECTION = 255u;

vec3 hashBlockColor(uint blockStateId)
{
    uint value = blockStateId * 747796405u + 2891336453u;
    value = ((value >> ((value >> 28u) + 4u)) ^ value) * 277803737u;
    value = (value >> 22u) ^ value;
    vec3 color = vec3(
        0.25 + float(value & 0xffu) / 255.0 * 0.55,
        0.25 + float((value >> 8u) & 0xffu) / 255.0 * 0.55,
        0.25 + float((value >> 16u) & 0xffu) / 255.0 * 0.55
    );
    return color;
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

void main()
{
    uvec2 section = sectionRecords.sections[gl_InstanceCustomIndexEXT];
    uint faceIndex = gl_PrimitiveID / 2u;
    faceIndex = min(faceIndex, max(section.y, 1u) - 1u);
    uvec2 face = faceRecords.faces[section.x + faceIndex];
    uint fluidAmount = face.y & 0xffu;
    uint direction = (face.y >> 8u) & 0xffu;

    if (direction == BOOTSTRAP_SENTINEL_DIRECTION) {
        payload = vec4(32.0 / 255.0, 128.0 / 255.0, 1.0, 1.0);
        return;
    }

    vec3 baseColor = hashBlockColor(face.x);
    if (fluidAmount > 0u) {
        float fluid = clamp(float(fluidAmount) / 8.0, 0.0, 1.0);
        baseColor = mix(baseColor, vec3(0.12, 0.42, 0.95), 0.35 + 0.45 * fluid);
    }
    payload = vec4(baseColor * faceShade(direction), 1.0);
}
