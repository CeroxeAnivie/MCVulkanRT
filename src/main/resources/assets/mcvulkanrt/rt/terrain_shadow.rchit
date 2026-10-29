#version 460
#extension GL_EXT_ray_tracing : require
#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
#include "gpuscene_common.glsl"
#include "terrain_payload.glsl"
#include "terrain_surfaces.glsl"

layout(location = 0) rayPayloadInEXT TerrainPayload payload;
hitAttributeEXT vec2 hitAttributes;

void main() {
    payload.distance = gl_HitTEXT;
    // FORCE_OPAQUE terrain bypasses any-hit. A hidden cached section must still
    // be skipped by the primary receiver, while remaining an occluder for other rays.
    if(payload.kind==0u&&terrainVisibility(gl_InstanceCustomIndexEXT)<0.0) {
        payload.instance=0xfffffffeu;
        return;
    }
    payload.instance = gl_InstanceCustomIndexEXT;
    payload.primitive = gl_PrimitiveID;
    payload.attributes = hitAttributes;
}
