#version 330
uniform sampler2D DielectricSampler;
uniform sampler2D DepthSampler;
layout(std140) uniform SubmergedFrame { mat4 ClipFromView; mat4 ViewFromClip; };
#ifdef LIQUID_FALLBACK
uniform sampler2D NativeSampler;
uniform sampler2D OpticalDepthSampler;
uniform sampler2D LightSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
#endif
out vec4 fragColor;

bool slope(ivec2 pixel, ivec2 axis, ivec2 size, float center, float tolerance, out float gradient) {
    if (any(lessThan(pixel - axis, ivec2(0))) || any(greaterThanEqual(pixel + axis, size))) return false;
    float left = texelFetch(DepthSampler, pixel - axis, 0).r;
    float right = texelFetch(DepthSampler, pixel + axis, 0).r;
    gradient = (right - left) * 0.5;
    return min(left, right) > 0.0 && abs(((right - center) + (left - center))) <= tolerance;
}

bool submergedTransmission(ivec2 pixel, out vec3 transmission) {
    ivec2 size = textureSize(DepthSampler, 0), grid = textureSize(DielectricSampler, 0);
    vec2 uv = (vec2(pixel) + 0.5) / vec2(size);
    ivec2 index = clamp(ivec2(vec2(uv.x, 1.0 - uv.y) * vec2(grid)), ivec2(0), grid - 1);
    vec4 signal = texelFetch(DielectricSampler, index, 0);
    if (!(signal.a < 0.0)) return false;
    float depth = texelFetch(DepthSampler, pixel, 0).r;
    if (!(depth > 0.0)) return false; // Reverse-Z clear; never color the sky.

    vec2 signalUv = (vec2(index) + 0.5) / vec2(grid);
    signalUv.y = 1.0 - signalUv.y;
    vec4 nearPoint = ViewFromClip * vec4(signalUv * 2.0 - 1.0, 1.0, 1.0);
    vec3 viewHit = normalize(nearPoint.xyz / nearPoint.w) * -signal.a;
    vec4 clipHit = ClipFromView * vec4(viewHit, 1.0);
    float hitDepth = clipHit.z / clipHit.w;
    if (!(hitDepth > 0.0 && hitDepth <= 1.0)) return false;

    // Projected depth varies affinely across a raster triangle. Extrapolate only on a locally
    // continuous plane; at depth edges do not allow a coarse RT sample to tint nearer geometry.
    vec2 shift = signalUv * vec2(size) - (vec2(pixel) + 0.5);
    vec2 gradient = vec2(0.0);
    float tolerance = max(1e-9, depth * 8e-5);
    if (abs(shift.x) > 0.001 && !slope(pixel, ivec2(1, 0), size, depth, tolerance, gradient.x)) return false;
    if (abs(shift.y) > 0.001 && !slope(pixel, ivec2(0, 1), size, depth, tolerance, gradient.y)) return false;
    if (!(abs(hitDepth - (depth + dot(gradient, shift))) <= tolerance)) return false;
    if (!all(greaterThanEqual(signal.rgb, vec3(0.0))) || !all(lessThanEqual(signal.rgb, vec3(1.0)))) return false;
    transmission = signal.rgb;
    return true;
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 transmission;
    if (submergedTransmission(pixel, transmission)) {
        // RGBA8 already contains gamma-2.2 color: encode T before multiplying destination RGB.
        vec3 multiplier = pow(transmission, vec3(1.0 / 2.2));
#ifdef LIQUID_FALLBACK
        multiplier *= texelFetch(NativeSampler, pixel, 0).rgb;
#endif
        fragColor = vec4(multiplier, 1.0);
        return;
    }
#ifdef LIQUID_FALLBACK
    // Same legacy result for no hit, a positive interface, or a depth mismatch.
    vec3 original = texelFetch(NativeSampler, pixel, 0).rgb;
    vec3 optical = max(texelFetch(OpticalDepthSampler, pixel, 0).rgb, vec3(0.0));
    if (max(optical.r, max(optical.g, optical.b)) < 1e-5) { fragColor = vec4(original, 1.0); return; }
    vec3 legacyT = exp(-min(optical * Control.y, vec3(80.0)));
    vec3 haze = SourceColor.rgb;
    if (SourceColor.w >= 0.0) {
        int index = int(SourceColor.w);
        haze *= texelFetch(LightSampler, ivec2(index % 16, index / 16), 0).rgb;
    }
    vec3 source = pow(max(haze, vec3(0.0)), vec3(2.2));
    fragColor = vec4(pow(max(pow(original, vec3(2.2)) * legacyT + source * (1.0 - legacyT), vec3(0.0)), vec3(1.0 / 2.2)), 1.0);
#else
    discard;
#endif
}
