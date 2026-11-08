#version 330
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
    vec3 code=encoded*255.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
}
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    if (all(equal(maskSize, nativeSize))) {
        fragColor = vec4(texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb*decodeGain(texture(InSampler, maskUv).rgb),1.0);
        return;
    }
    // Only reconstruct the multiplicative lighting mask. Native color is never resampled.
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec3 sum=vec3(0.0),nearest=vec3(1.0); float weights=0.0,bestDifference=1.0e20;
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        vec2 uv = (vec2(p)+vec2(0.5))/vec2(maskSize);
        uv.y = 1.0-uv.y;
        float depth = texture(DepthSampler, uv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
        vec3 factor = decodeGain(texelFetch(InSampler, p, 0).rgb);
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; }
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float weight = axis.x*axis.y*exp2(-64.0*difference);
        sum += factor*weight; weights += weight;
    }
    vec3 factor = weights > 1.0e-6 ? sum/weights : nearest;
    fragColor = vec4(texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb*factor,1.0);
}
