#version 330
uniform sampler2D ReceiverDistanceSampler;
layout(std140) uniform OpticalFrame { mat4 ViewFromClip; mat4 ViewRotation; };
out vec4 fragColor;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec4 hit = texelFetch(ReceiverDistanceSampler, pixel, 0);
    fragColor = vec4(0.0);
    if (!(hit.w > 0.0) || any(isnan(hit)) || any(isinf(hit))) return;
    vec2 ndc = gl_FragCoord.xy / vec2(textureSize(ReceiverDistanceSampler, 0)) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 point = normalize(nearPoint.xyz / nearPoint.w) * hit.w;
    vec3 normal = mat3(ViewRotation) * hit.xyz;
    // Transform n·p=d into clip space. Reverse depth on the plane is affine in NDC xy.
    vec4 plane = vec4(normal, -dot(normal, point)) * ViewFromClip;
    if (abs(plane.z) < 1e-6) return;
    vec3 depthPlane = -plane.xyw / plane.z;
    float depth = dot(depthPlane, vec3(ndc, 1.0));
    if (depth > 0.0 && depth <= 1.0) fragColor = vec4(depthPlane, depth);
}
