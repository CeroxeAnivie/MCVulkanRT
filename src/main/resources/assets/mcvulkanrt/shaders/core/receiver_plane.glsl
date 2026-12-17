// RT's normal is in world space and distance is measured along the camera ray.
// Reverse raster depth on that plane is affine in NDC xy.
vec4 opticalReceiverPlane(sampler2D distances, ivec2 pixel) {
    ivec2 extent = textureSize(distances, 0);
#ifdef INLINE_RECEIVER_PLANE
    if (any(lessThan(pixel, ivec2(0))) || any(greaterThanEqual(pixel, extent))) return vec4(0.0);
#endif
    vec4 hit = texelFetch(distances, pixel, 0);
    if (!(hit.w > 0.0) || any(isnan(hit)) || any(isinf(hit))) return vec4(0.0);
    vec2 ndc = (vec2(pixel) + .5) / vec2(extent) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 point = normalize(nearPoint.xyz / nearPoint.w) * hit.w;
    vec3 normal = mat3(ViewRotation) * hit.xyz;
    vec4 plane = vec4(normal, -dot(normal, point)) * ViewFromClip;
    if (abs(plane.z) < 1e-6) return vec4(0.0);
    vec3 depthPlane = -plane.xyw / plane.z;
    float depth = dot(depthPlane, vec3(ndc, 1.0));
    return depth > 0.0 && depth <= 1.0 ? vec4(depthPlane, depth) : vec4(0.0);
}
