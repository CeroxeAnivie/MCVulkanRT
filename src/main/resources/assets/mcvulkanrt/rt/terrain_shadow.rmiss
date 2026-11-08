#version 460
#extension GL_EXT_ray_tracing : require
#include "terrain_payload.glsl"
layout(location = 0) rayPayloadInEXT TerrainPayload payload;
void main() { payload.instance = 0xffffffffu; }
