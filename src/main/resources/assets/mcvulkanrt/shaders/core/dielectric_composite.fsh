#version 330
#moj_import <minecraft:fog.glsl>
uniform sampler2D DielectricSampler;
uniform sampler2D DielectricRefinementSampler;
layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
in vec3 viewPosition;
flat in int waterSurface;
layout(location=0) out vec4 fragColor;
layout(location=1) out float resolved;

bool matchRay(vec4 sampleValue, ivec2 samplePixel, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    radiance = vec3(0.0);
    if (!(sampleValue.a > 0.0)) return false;
    vec2 ndc = (vec2(samplePixel) + 0.5) / vec2(size) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 ray = normalize(nearPoint.xyz / nearPoint.w);
    float projected = dot(normal, ray) * sampleValue.a;
    // Check the raster plane along the ray that produced this value.
    // The small world-space tolerance covers ray/triangle arithmetic, not a screen-space dilation.
    if (!(abs(projected - plane) <= max(0.002, sampleValue.a * 0.00004))) return false;
    if (any(isnan(sampleValue)) || any(isinf(sampleValue))) return false;
    radiance = sampleValue.rgb;
    return true;
}

bool resolveRay(ivec2 samplePixel, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    if (any(lessThan(samplePixel, ivec2(0))) || any(greaterThanEqual(samplePixel, size))) {
        radiance = vec3(0.0);
        return false;
    }
    return matchRay(texelFetch(DielectricSampler, samplePixel, 0), samplePixel, size, normal, plane, radiance);
}

vec4 refinementTexel(uint index, uint width) {
    return texelFetch(DielectricRefinementSampler, ivec2(index % width, index / width), 0);
}

bool refinementSample(uvec2 pixel, uvec2 size, uvec2 viewport, out vec4 exactSample) {
    // The coarse grid and packed atlas have the same extent and top-left row order.
    uvec2 cell = (2u * pixel + 1u) * size / (2u * viewport);
    uint flatCell = cell.y * size.x + cell.x;
    float pointer = refinementTexel(flatCell / 4u, size.x)[flatCell % 4u];
    uint texelCount = size.x * size.y;
    if (!(pointer >= 1.0 && pointer <= float(texelCount))) return false;

    uvec2 stride = (viewport + size - 1u) / size;
    if (any(greaterThan(stride, uvec2(4u)))) return false;
    uint metadataTexels = (texelCount + 3u) / 4u;
    uint jobStride = stride.x * stride.y;
    uint job = uint(pointer) - 1u;
    if (float(job + 1u) != pointer || job >= (texelCount - metadataTexels) / jobStride) return false;

    // Invert the pixel-center mapping exactly, including non-integer scale ratios.
    uvec2 base = (2u * cell * viewport + size - 1u) / (2u * size);
    if (any(lessThan(pixel, base))) return false;
    uvec2 offset = pixel - base;
    if (any(greaterThanEqual(offset, stride))) return false;
    uint payload = metadataTexels + job * jobStride + offset.y * stride.x + offset.x;
    if (payload >= texelCount) return false;
    exactSample = refinementTexel(payload, size.x);
    return true;
}

bool sameRadianceRegion(vec3 reference, vec3 tap) {
    // The transport signal carries first-interface depth but no terminal-surface ID.
    // A strong discontinuity on that plane should stay an edge, even when both rays
    // agree on the interface. Test RGB separately so a dyed edge cannot hide in luma.
    const float maxContrast = 2.5;
    const float darkTolerance = 0.001;
    return all(lessThanEqual(max(reference, tap), maxContrast * min(reference, tap) + darkTolerance));
}

bool resolveRadiance(vec2 pixelCenter, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    ivec2 viewport = ivec2(Viewport.xy);
    if (all(equal(size, viewport)))
        return resolveRay(ivec2(pixelCenter), size, normal, plane, radiance);
    // An admitted ray was traced at this fragment's own pixel center. Its
    // terminal surface can differ from a neighbor even on the same entry plane.
    vec4 exactSample;
    if (Viewport.z > 0.0 && refinementSample(uvec2(pixelCenter), uvec2(size), uvec2(viewport), exactSample)) {
        if (matchRay(exactSample, ivec2(pixelCenter), viewport, normal, plane, radiance)) return true;
        if (waterSurface != 0 && exactSample.a < 0.0) return false;
    }
    // Use the same four samples as bilinear filtering.
    // Match the raster plane first, then use the closest surviving ray to select
    // which side of a radiance discontinuity this fragment reconstructs.
    vec2 signalPosition = pixelCenter * vec2(size) / Viewport.xy - 0.5;
    ivec2 base = ivec2(floor(signalPosition));
    vec2 fraction = fract(signalPosition);
    ivec2 nearCorner = ivec2(step(vec2(0.5), fraction));
    ivec2 span = ivec2(1) - 2 * nearCorner;
    vec2 delta = abs(fraction - vec2(nearCorner));
    vec2 nearWeight = 1.0 - delta;
    vec4 weights = vec4(nearWeight.x * nearWeight.y, delta.x * nearWeight.y,
                       nearWeight.x * delta.y, delta.x * delta.y);
    ivec2 corner = base + nearCorner;
    vec3 center = vec3(0.0), horizontal = vec3(0.0), vertical = vec3(0.0), diagonal = vec3(0.0);
    bool centerValid = false;
    if (all(greaterThanEqual(corner, ivec2(0))) && all(lessThan(corner, size))) {
        vec4 coarseSample = texelFetch(DielectricSampler, corner, 0);
        // A negative distance describes a straight receiver. A neighboring ray's
        // interface depth can match this plane even across the receiver silhouette.
        if (waterSurface != 0 && coarseSample.a < 0.0) return false;
        centerValid = matchRay(coarseSample, corner, size, normal, plane, center);
    }
    bool horizontalValid = weights.y > 0.0 && resolveRay(corner + ivec2(span.x, 0), size, normal, plane, horizontal);
    bool verticalValid = weights.z > 0.0 && resolveRay(corner + ivec2(0, span.y), size, normal, plane, vertical);
    bool diagonalValid = weights.w > 0.0 && resolveRay(corner + span, size, normal, plane, diagonal);
    bool horizontalFirst = horizontalValid && (!verticalValid || weights.y >= weights.z);
    vec3 reference;
    if (centerValid) reference = center;
    else if (horizontalFirst) reference = horizontal;
    else if (verticalValid) reference = vertical;
    else if (diagonalValid) reference = diagonal;
    else return false;

    horizontalValid = horizontalValid && sameRadianceRegion(reference, horizontal);
    verticalValid = verticalValid && sameRadianceRegion(reference, vertical);
    diagonalValid = diagonalValid && sameRadianceRegion(reference, diagonal);
    // A diagonal can join only through an accepted edge neighbor. This rule also
    // keeps a missing coarse center from blending two disconnected silhouettes.
    if (centerValid) {
        diagonalValid = diagonalValid && (horizontalValid || verticalValid);
    } else if (!diagonalValid) {
        horizontalValid = horizontalValid && horizontalFirst;
        verticalValid = verticalValid && !horizontalFirst;
    }
    weights *= vec4(bvec4(centerValid, horizontalValid, verticalValid, diagonalValid));
    radiance = (center * weights.x + horizontal * weights.y + vertical * weights.z + diagonal * weights.w)
            / dot(weights, vec4(1.0));
    return true;
}

void main() {
    vec3 normal = normalize(cross(dFdx(viewPosition), dFdy(viewPosition)));
    float plane = dot(normal, viewPosition);
    ivec2 size = textureSize(DielectricSampler, 0);
    vec2 pixelCenter = vec2(gl_FragCoord.x, Viewport.y - gl_FragCoord.y);
    vec3 radiance;
    if (!resolveRadiance(pixelCenter, size, normal, plane, radiance)) discard;
    // Native RGB already includes the air and dielectric segments. Only the raster edge or
    // a vanilla visibility effect belongs on the resolved interface, in display space.
    vec3 relative = transpose(mat3(ViewRotation)) * viewPosition;
    float fade = linear_fog_value(fog_cylindrical_distance(relative), FogRenderDistanceStart, FogRenderDistanceEnd);
    if (FogAirExtinction == 0.0) {
        fade = max(fade, linear_fog_value(length(relative), FogEnvironmentalStart, FogEnvironmentalEnd));
    }
    fragColor = vec4(mix(linear_to_srgb(clamp(radiance, 0.0, 1.0)), FogColor.rgb, fade * FogColor.a), 1.0);
    resolved = 1.0;
}
