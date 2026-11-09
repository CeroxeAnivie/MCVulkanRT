#version 330
#ifndef SHADOW_RECONSTRUCTION
#define SHADOW_RECONSTRUCTION 0
#endif
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
#if SHADOW_RECONSTRUCTION
uniform sampler2D ReconstructionSampler;
#endif
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
    vec3 code=encoded*255.0;
    if(all(lessThanEqual(code,vec3(128.0)))) return code/128.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
}
float lineCoverage(float distance,vec2 width) {
    float a=width.x,b=width.y;
    if(min(a,b)<1e-5) return clamp(.5+distance/max(max(a,b),1e-5),0.0,1.0);
    float z=clamp(distance+.5*(a+b),0.0,a+b);
    vec3 q=max(vec3(z-a,z-b,z-a-b),vec3(0));
    return clamp((z*z-q.x*q.x-q.y*q.y+q.z*q.z)/(2.0*a*b),0.0,1.0);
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
#if SHADOW_RECONSTRUCTION
    vec3 low=vec3(1e20),high=vec3(-1e20),line=vec3(0.0);float lineDistance=1e20;
    float stableDistance=0.,stableWeight=0.;
#endif
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        vec2 uv = (vec2(p)+vec2(0.5))/vec2(maskSize);
        uv.y = 1.0-uv.y;
        float depth = texture(DepthSampler, uv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float bilinear=axis.x*axis.y;
#if SHADOW_RECONSTRUCTION
        vec4 reconstruction=texelFetch(ReconstructionSampler,p,0);
        vec3 factor=reconstruction.a>0.0?decodeGain(texelFetch(InSampler,p,0).rgb):reconstruction.rgb;
        low=min(low,factor);high=max(high,factor);
        if(reconstruction.a>0.0 && difference<.03) {
            float distance=dot(reconstruction.xy,samplePosition-vec2(p))+reconstruction.z;
            if(stableWeight==0. || (dot(line.xy,reconstruction.xy)>.98&&abs(line.z-distance)<.5)) {
                stableDistance+=distance*bilinear;stableWeight+=bilinear;
            }
            if(abs(distance)<lineDistance) {lineDistance=abs(distance);line=vec3(reconstruction.xy,distance);}
        }
#else
        vec3 factor = decodeGain(texelFetch(InSampler, p, 0).rgb);
#endif
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; }
        float weight = bilinear*exp2(-64.0*difference);
        sum += factor*weight; weights += weight;
    }
    vec3 factor = weights > 1.0e-6 ? sum/weights : nearest;
#if SHADOW_RECONSTRUCTION
    if(lineDistance<1e10 && weights>1e-6 && bestDifference<.03) {
        if(stableWeight>1e-5)line.z=stableDistance/stableWeight;
        vec2 width=abs(line.xy)*vec2(maskSize)/vec2(nativeSize);
        factor=mix(low,high,lineCoverage(line.z,width));
    }
#endif
    fragColor = vec4(texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb*factor,1.0);
}
