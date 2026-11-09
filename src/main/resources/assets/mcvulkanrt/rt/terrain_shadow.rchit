#version 460
#extension GL_EXT_ray_tracing : require
#include "terrain_payload.glsl"

layout(location = 0) rayPayloadInEXT TerrainPayload payload;
hitAttributeEXT vec2 hitAttributes;

void main() {
    payload.instance = gl_InstanceCustomIndexEXT;
    payload.state = gl_PrimitiveID;
    payload.footprintX = vec3(hitAttributes, gl_HitTEXT);
}
