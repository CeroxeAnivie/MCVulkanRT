#version 330
uniform sampler2D DepthSampler;
uniform sampler2D LiquidVisibilitySampler;
uniform sampler2D ParticleDepthSampler;
uniform sampler2D SceneSampler;
uniform sampler2D NativeSampler;
uniform sampler2D OpticalDepthSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
in vec3 extinction;
in vec2 surfaceSlope;
in vec3 relativePosition;
in vec3 rasterPosition;
in vec3 physicalPosition;
in vec4 fluidColor;
flat in uint fluidLight;
in vec4 fluidOptics;
out vec4 fragColor;

vec3 linearColor(vec3 c) { return pow(max(c, vec3(0.0)), vec3(2.2)); }
vec3 pointAt(vec2 uv, float depth) {
    vec4 p = WorldFromClip * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return p.xyz / p.w;
}


bool continuousDepth(ivec2 pixel, ivec2 size, vec3 center, vec3 planePoint, vec3 normal) {
    if (any(lessThan(pixel, ivec2(1))) || any(greaterThanEqual(pixel, size - 1))) return false;
    vec2 extent = vec2(size);
    float leftDepth = texelFetch(DepthSampler, pixel + ivec2(-1, 0), 0).r;
    float rightDepth = texelFetch(DepthSampler, pixel + ivec2(1, 0), 0).r;
    float downDepth = texelFetch(DepthSampler, pixel + ivec2(0, -1), 0).r;
    float upDepth = texelFetch(DepthSampler, pixel + ivec2(0, 1), 0).r;
    if (min(min(leftDepth, rightDepth), min(downDepth, upDepth)) <= 0.0) return false;
    if (texelFetch(OpticalDepthSampler, pixel, 0).a <= 0.5
            || texelFetch(OpticalDepthSampler, pixel + ivec2(-1, 0), 0).a <= 0.5
            || texelFetch(OpticalDepthSampler, pixel + ivec2(1, 0), 0).a <= 0.5
            || texelFetch(OpticalDepthSampler, pixel + ivec2(0, -1), 0).a <= 0.5
            || texelFetch(OpticalDepthSampler, pixel + ivec2(0, 1), 0).a <= 0.5
            || dot(center - planePoint, normal) >= -0.018) return false;

    vec2 texel = 1.0 / vec2(size);
    vec3 left = pointAt((vec2(pixel) + 0.5) / extent - vec2(texel.x, 0.0), leftDepth);
    vec3 right = pointAt((vec2(pixel) + 0.5) / extent + vec2(texel.x, 0.0), rightDepth);
    vec3 down = pointAt((vec2(pixel) + 0.5) / extent - vec2(0.0, texel.y), downDepth);
    vec3 up = pointAt((vec2(pixel) + 0.5) / extent + vec2(0.0, texel.y), upDepth);
    if (dot(left - planePoint, normal) >= -0.018 || dot(right - planePoint, normal) >= -0.018
            || dot(down - planePoint, normal) >= -0.018 || dot(up - planePoint, normal) >= -0.018) return false;
    float footprint = max(max(length(left - center), length(right - center)),
                          max(length(down - center), length(up - center)));
    float tolerance = max(0.025, footprint * 0.18);
    float horizontalBend = abs(dot(left + right - 2.0 * center, normal));
    float verticalBend = abs(dot(down + up - 2.0 * center, normal));
    return horizontalBend <= tolerance && verticalBend <= tolerance;
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 planePoint = physicalPosition;
    vec3 planeDx = dFdx(physicalPosition);
    vec3 planeDy = dFdy(physicalPosition);
    vec3 geometric = normalize(cross(planeDx, planeDy));

    uint nativeDepthBits = floatBitsToUint(texelFetch(LiquidVisibilitySampler, pixel, 0).r);
    const uint nativeDepthTolerance = 8u;
    if (gl_FragCoord.z < uintBitsToFloat(nativeDepthBits - min(nativeDepthBits, nativeDepthTolerance))) discard;
    uint particleDepthBits = floatBitsToUint(texelFetch(ParticleDepthSampler, pixel, 0).r);
    uint solidDepthBits = floatBitsToUint(texelFetch(DepthSampler, pixel, 0).r);
    uint surfaceDepthBits = floatBitsToUint(gl_FragCoord.z);
    if (particleDepthBits > max(surfaceDepthBits, solidDepthBits) + nativeDepthTolerance) discard;

    if (fluidOptics.y > 0.5) {
        fragColor = texelFetch(NativeSampler, pixel, 0);
        return;
    }

    vec3 incident = normalize(planePoint - EyeOffset.xyz);
    if (dot(geometric, incident) > 0.0) geometric = -geometric;
    if (abs(geometric.y) > 0.001) geometric = normalize(vec3(-surfaceSlope.x, 1.0, -surfaceSlope.y));
    if (dot(geometric, incident) > 0.0) geometric = -geometric;


    ivec2 size = textureSize(DepthSampler, 0);
    vec2 uv = gl_FragCoord.xy / vec2(size);
    float surfaceIor = max(fluidOptics.x, 1.0);
    float incidentIor = Interior.w > 1.0001 ? Interior.w : 1.0;
    float transmittedIor = Interior.w > 1.0001 ? 1.0 : surfaceIor;
    vec3 transmitted = refract(incident, geometric, incidentIor / transmittedIor);
    vec2 candidate = uv;
    float centerDepth = texelFetch(DepthSampler, pixel, 0).r;
    if (centerDepth > 0.0) {
        vec3 scenePoint = pointAt(uv, centerDepth);
        float alongIncident = dot(scenePoint - planePoint, incident);
        float alignment = dot(transmitted, incident);
        if (alongIncident > 0.0 && alignment > 0.05) {
            vec3 refractedPoint = planePoint + transmitted * (alongIncident / alignment);
            vec4 refractedClip = ClipFromWorld * vec4(refractedPoint, 1.0);
            if (refractedClip.w > 0.0) {
                vec2 refractedUv = refractedClip.xy / refractedClip.w * 0.5 + 0.5;
                candidate = clamp(refractedUv, vec2(0.001), vec2(0.999));
            }
        }
    }

    ivec2 candidatePixel = clamp(ivec2(candidate * vec2(size)), ivec2(0), size - 1);
    float candidateDepth = texelFetch(DepthSampler, candidatePixel, 0).r;
    bool valid = candidateDepth > 0.0;
    vec3 transmittedColor;
    if (valid) {
        vec3 candidatePoint = pointAt((vec2(candidatePixel) + 0.5) / vec2(size), candidateDepth);
        valid = continuousDepth(candidatePixel, size, candidatePoint, planePoint, geometric);
    }
    if (valid) {
        transmittedColor = linearColor(texelFetch(SceneSampler, candidatePixel, 0).rgb);
        vec4 optical = texelFetch(OpticalDepthSampler, candidatePixel, 0);
        transmittedColor *= exp(-max(optical.rgb, vec3(0.0)) * Control.y);
    } else {
        transmittedColor = linearColor(texelFetch(SceneSampler, pixel, 0).rgb);
        vec4 optical = texelFetch(OpticalDepthSampler, pixel, 0);
        transmittedColor *= exp(-max(optical.rgb, vec3(0.0)) * Control.y);
    }
    fragColor = vec4(pow(max(transmittedColor, vec3(0.0)), vec3(1.0 / 2.2)), 1.0);
}
