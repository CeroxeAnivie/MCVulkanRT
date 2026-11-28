#version 330
uniform sampler2D DielectricSampler;
layout(std140) uniform DielectricFrame {
    mat4 ClipFromView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
in vec3 viewPosition;
layout(location=0) out vec4 fragColor;
layout(location=1) out float resolved;

bool resolveRay(ivec2 samplePixel, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    vec4 sampleValue = texelFetch(DielectricSampler, samplePixel, 0);
    if (!(sampleValue.a > 0.0)) return false;
    vec2 ndc = (vec2(samplePixel) + 0.5) / vec2(size) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 ray = normalize(nearPoint.xyz / nearPoint.w);
    float projected = dot(normal, ray) * sampleValue.a;
    // Match the actual raster plane at the signal texel center, not at this pixel.
    // The small world-space tolerance covers ray/triangle arithmetic, not a screen-space dilation.
    if (!(abs(projected - plane) <= max(0.002, sampleValue.a * 0.00004))) return false;
    if (any(isnan(sampleValue)) || any(isinf(sampleValue))) return false;
    radiance = sampleValue.rgb;
    return true;
}

bool resolveRadiance(vec2 pixelCenter, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    if (all(equal(size, ivec2(Viewport.xy))))
        return resolveRay(ivec2(pixelCenter), size, normal, plane, radiance);

    // Only blend rays whose first hit belongs to this raster plane. A foreground hit or
    // a miss can occupy the nearest coarse texel even when this native pixel sees glass.
    vec2 signalPosition = pixelCenter * vec2(size) / Viewport.xy - 0.5;
    ivec2 base = ivec2(floor(signalPosition));
    vec2 fraction = fract(signalPosition);
    vec3 sum = vec3(0.0);
    float totalWeight = 0.0;
    for (int y = 0; y < 2; ++y) {
        for (int x = 0; x < 2; ++x) {
            ivec2 tap = base + ivec2(x, y);
            if (any(lessThan(tap, ivec2(0))) || any(greaterThanEqual(tap, size))) continue;
            float weight = (x == 0 ? 1.0 - fraction.x : fraction.x) * (y == 0 ? 1.0 - fraction.y : fraction.y);
            vec3 tapRadiance;
            if (weight > 0.0 && resolveRay(tap, size, normal, plane, tapRadiance)) {
                sum += tapRadiance * weight;
                totalWeight += weight;
            }
        }
    }
    if (!(totalWeight > 0.0)) return false;
    radiance = sum / totalWeight;
    return true;
}

void main() {
    vec3 normal = normalize(cross(dFdx(viewPosition), dFdy(viewPosition)));
    float plane = dot(normal, viewPosition);
    ivec2 size = textureSize(DielectricSampler, 0);
    vec2 pixelCenter = vec2(gl_FragCoord.x, Viewport.y - gl_FragCoord.y);
    vec3 radiance;
    if (!resolveRadiance(pixelCenter, size, normal, plane, radiance)) discard;
    fragColor = vec4(pow(clamp(radiance, 0.0, 1.0), vec3(1.0 / 2.2)), 1.0);
    resolved = 1.0;
}
