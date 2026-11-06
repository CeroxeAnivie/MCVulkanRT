#version 330
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
    vec3 code=encoded*255.0;
    return mix(code/128.0,exp2((code-128.0)/32.0),greaterThan(code,vec3(128.0)));
}
vec3 toLinear(vec3 color) { return mix(color/12.92,pow((color+.055)/1.055,vec3(2.4)),greaterThan(color,vec3(.04045))); }
vec3 toSrgb(vec3 color) { return mix(color*12.92,1.055*pow(max(color,vec3(0)),vec3(1.0/2.4))-.055,greaterThan(color,vec3(.0031308))); }
vec3 diffuseAt(ivec2 p,ivec2 size) {
    vec3 code=texelFetch(InSampler,p+ivec2(size.x,0),0).rgb;
    return code*code;
}
vec4 compose(vec3 gain,vec3 indirect) {
    vec4 nativeColor=texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0);
    // Native direct-light appearance stays in its original color domain; only the new
    // additive diffuse term is combined in linear space. Native pixels are never resampled.
    if(all(equal(gain,vec3(1)))&&all(equal(indirect,vec3(0)))) return nativeColor;
    return vec4(toSrgb(toLinear(nativeColor.rgb*gain)+indirect),nativeColor.a);
}
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    maskSize.x /= 2;
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    if (all(equal(maskSize, nativeSize))) {
        ivec2 p=clamp(ivec2(maskUv*vec2(maskSize)),ivec2(0),maskSize-1);
        vec4 sampleValue=texelFetch(InSampler,p,0);
        fragColor=compose(decodeGain(sampleValue.rgb),diffuseAt(p,maskSize));
        return;
    }
    // Only reconstruct the multiplicative lighting mask. Native color is never resampled.
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec3 sum=vec3(0.0),nearest=vec3(1.0),diffuseSum=vec3(0.0),nearestDiffuse=vec3(0.0);
    float weights=0.0,bestDifference=1.0e20;
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        // Reuse native depth for the old two-signal route, with no full-size G-buffer or third panel.
        vec2 nativeUv=(vec2(p)+vec2(.5))/vec2(maskSize);
        nativeUv.y=1.0-nativeUv.y;
        float depth=texture(DepthSampler,nativeUv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
        vec4 sampleValue=texelFetch(InSampler,p,0);
        vec3 factor = decodeGain(sampleValue.rgb);
        vec3 diffuse=diffuseAt(p,maskSize);
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; nearestDiffuse=diffuse; }
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float weight = axis.x*axis.y*exp2(-64.0*difference);
        sum += factor*weight; diffuseSum+=diffuse*weight; weights += weight;
    }
    // No plausible RT receiver means native lighting. Reject silhouette contamination.
    if(bestDifference>.03) {fragColor=compose(vec3(1),vec3(0));return;}
    vec3 factor = weights > 1.0e-6 ? sum/weights : nearest;
    fragColor=compose(factor,weights>1.0e-6?diffuseSum/weights:nearestDiffuse);
}
