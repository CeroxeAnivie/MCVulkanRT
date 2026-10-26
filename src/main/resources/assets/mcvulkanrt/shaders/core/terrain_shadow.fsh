#version 330
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    if (all(equal(maskSize, nativeSize))) {
        fragColor = texture(InSampler, maskUv);
        return;
    }
    // Only reconstruct the multiplicative lighting mask. Native color is never resampled.
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    float sum = 0.0, weights = 0.0, bestDifference = 1.0e20, nearest = 1.0;
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        vec2 uv = (vec2(p)+vec2(0.5))/vec2(maskSize);
        uv.y = 1.0-uv.y;
        float depth = texture(DepthSampler, uv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
        float factor = texelFetch(InSampler, p, 0).r;
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; }
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float weight = axis.x*axis.y*exp2(-64.0*difference);
        sum += factor*weight; weights += weight;
    }
    float factor = weights > 1.0e-6 ? sum/weights : nearest;
    fragColor = vec4(vec3(factor), 1.0);
}
