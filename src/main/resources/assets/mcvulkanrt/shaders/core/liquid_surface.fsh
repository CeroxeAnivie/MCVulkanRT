#version 330
#moj_import <mcvulkanrt:display_color.glsl>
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
layout(location=0) out vec4 fragColor;
#ifdef WATER_PATH_TRACE
layout(location=1) out vec4 pathTrace;
layout(location=2) out vec4 pathTraceRay;
layout(location=3) out vec4 pathTraceSurface;
layout(location=4) out vec4 pathTraceUv;
#endif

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
#ifdef WATER_PATH_TRACE
    pathTrace=vec4(-1.0);
    pathTraceRay=vec4(0.0);
    pathTraceSurface=vec4(0.0);
    pathTraceUv=vec4(0.0);
#endif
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
#ifdef WATER_PATH_TRACE
    pathTraceRay=vec4(transmitted,0.0);
#endif
    vec2 candidate = uv;
    float centerDepth = texelFetch(DepthSampler, pixel, 0).r;
#ifdef WATER_PATH_TRACE
    pathTraceSurface=vec4(geometric,centerDepth);
#endif
    if (centerDepth > 0.0) {
        vec3 scenePoint = pointAt(uv, centerDepth);
        float alongIncident = dot(scenePoint - planePoint, incident);
        float alignment = dot(transmitted, incident);
#ifdef WATER_PATH_TRACE
        pathTraceRay.w=alignment;
#endif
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
#ifdef WATER_PATH_TRACE
    pathTraceUv=vec4(uv,candidate);
#endif
    float candidateDepth = texelFetch(DepthSampler, candidatePixel, 0).r;
    bool valid = candidateDepth > 0.0;
    bool depthPresent=valid;
    if (valid) {
        vec3 candidatePoint = pointAt((vec2(candidatePixel) + 0.5) / vec2(size), candidateDepth);
        valid = continuousDepth(candidatePixel, size, candidatePoint, planePoint, geometric);
    }
#ifdef WATER_PATH_TRACE
    pathTrace=vec4(vec2(candidatePixel),candidateDepth,valid?1.0:depthPresent?-1.0:0.0);
#endif
    // The scene copy already contains raster air. This fallback filters it through the liquid once.
    ivec2 samplePixel = valid ? candidatePixel : pixel;
    vec3 original = texelFetch(SceneSampler, samplePixel, 0).rgb;
    vec3 optical = max(texelFetch(OpticalDepthSampler, samplePixel, 0).rgb, vec3(0));
    fragColor = vec4(linear_to_srgb(srgb_to_linear(original) * exp(-optical * Control.y)), 1.0);
}
