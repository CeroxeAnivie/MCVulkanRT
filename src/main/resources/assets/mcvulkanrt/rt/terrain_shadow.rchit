#version 460
#extension GL_EXT_ray_tracing : require
#include "terrain_payload.glsl"

layout(location = 0) rayPayloadInEXT TerrainPayload payload;
hitAttributeEXT vec2 hitAttributes;

void main() {
    payload.instance = gl_InstanceCustomIndexEXT;
    payload.primitive = gl_PrimitiveID;
    payload.attributes = hitAttributes;
    payload.distance = gl_HitTEXT;
}
