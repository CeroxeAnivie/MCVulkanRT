#version 460
#extension GL_EXT_ray_tracing : require
#extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
#include "gpuscene_common.glsl"

layout(location = 0) rayPayloadInEXT GpuScenePayload payload;
hitAttributeEXT vec2 hitAttributes;

void main() {
    if (payload.state.y == GS_PAYLOAD_SHADOW_QUERY) { payload.state.x = 1u; return; }
    uint instance = gl_InstanceCustomIndexEXT;
    uint mesh = gsMeshBase(gsInstanceMeshSlot(instance));
    uvec3 indices = gsTriangleIndices(mesh, gl_PrimitiveID);
    vec3 b = gsBarycentrics(hitAttributes);
    vec3 p0 = gl_ObjectToWorldEXT * vec4(gsPosition(mesh, indices.x), 1.0);
    vec3 p1 = gl_ObjectToWorldEXT * vec4(gsPosition(mesh, indices.y), 1.0);
    vec3 p2 = gl_ObjectToWorldEXT * vec4(gsPosition(mesh, indices.z), 1.0);
    vec3 normal = normalize(cross(p1 - p0, p2 - p0));
    if (dot(normal, gl_WorldRayDirectionEXT) > 0.0) normal = -normal;
    vec2 light = clamp(gsLightmapCoordinate(mesh, indices.x) * b.x
        + gsLightmapCoordinate(mesh, indices.y) * b.y + gsLightmapCoordinate(mesh, indices.z) * b.z, 0.0, 1.0);
    vec3 camera = gsFrameCameraPosition(), d0 = p0 - camera, d1 = p1 - camera, d2 = p2 - camera;
    float spherical = dot(vec3(length(d0), length(d1), length(d2)), b);
    float cylindrical = dot(vec3(max(length(d0.xz), abs(d0.y)), max(length(d1.xz), abs(d1.y)),
                                  max(length(d2.xz), abs(d2.y))), b);
    payload.worldPositionAndDistance = vec4(gl_WorldRayOriginEXT + gl_WorldRayDirectionEXT * gl_HitTEXT, gl_HitTEXT);
    payload.worldNormalAndRoughness = vec4(normal, 1.0);
    payload.transmissionIor = vec4(0.0, 1.0, spherical, cylindrical);
    payload.compositeState = vec4(light, gsInstanceSurfaceVisibility(instance), 0.0);
    payload.state.x = 1u;
}
