#version 330
#ifndef SHADOW_RECONSTRUCTION
#define SHADOW_RECONSTRUCTION 0
#endif
#ifndef DEBUG_SPECULAR
#define DEBUG_SPECULAR 0
#endif
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
#if DIRECTIONAL_SPECULAR
uniform sampler2D SpecularSampler;
#endif
#if SHADOW_RECONSTRUCTION
uniform sampler2D ReconstructionSampler;
#endif
#if SUN_PENUMBRA
uniform sampler2D PenumbraSampler;
#endif
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
#if FLOAT_GAIN
    return encoded;
#else
    vec3 code=encoded*255.0;
    if(all(lessThanEqual(code,vec3(128.0)))) return code/128.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
#endif
}
float lineCoverage(float distance,vec2 width) {
    float a=width.x,b=width.y;
    if(min(a,b)<1e-5) return clamp(.5+distance/max(max(a,b),1e-5),0.0,1.0);
    float z=clamp(distance+.5*(a+b),0.0,a+b);
    vec3 q=max(vec3(z-a,z-b,z-a-b),vec3(0));
    return clamp((z*z-q.x*q.x-q.y*q.y+q.z*q.z)/(2.0*a*b),0.0,1.0);
}
#if SUN_PENUMBRA
// Approximate the visible area of a uniform circular source clipped by an edge.
float sunDiskCoverage(float distance,float radius) {
    float x=clamp(distance/radius,-1.0,1.0);
    return .5+x*(.63661977-.13661977*x*x);
}
float penumbraDepth(ivec2 p,ivec2 size) {
    vec2 uv=(vec2(p)+.5)/vec2(size);
    return texture(DepthSampler,vec2(uv.x,1.0-uv.y)).r;
}
vec3 softenSunEdge(vec3 factor,ivec2 anchor,vec4 evidence,vec2 samplePosition,ivec2 size,ivec2 nativeSize,float depth) {
    float encodedLength=length(evidence.ba);
    if(evidence.g<=0.0||encodedLength<4.0-0.015)return factor;
    vec2 axis=evidence.ba*(evidence.r/encodedLength);
    float centerDistance=evidence.r*(encodedLength-4.0);
    float distance=centerDistance+dot(samplePosition-vec2(anchor),axis);
    float pixelRadius=.5*dot(abs(axis),vec2(size)/vec2(nativeSize));
    float radius=evidence.g;
    if(radius<=pixelRadius||abs(distance)>=radius)return factor;
    vec2 boundary=samplePosition-axis*distance;
    ivec2 step=abs(axis.x)>=abs(axis.y)?ivec2(int(sign(axis.x)),0):ivec2(0,int(sign(axis.y)));
    ivec2 dark=ivec2(floor(boundary+.5));
    if(dot(vec2(dark)-boundary,axis)>=0.0) dark-=step;
    ivec2 lit=dark+step;
    if(any(lessThan(min(dark,lit),ivec2(0)))||any(greaterThanEqual(max(dark,lit),size)))return factor;
    if(texelFetch(PenumbraSampler,dark,0).r>=0.0||texelFetch(PenumbraSampler,lit,0).r<=0.0)return factor;
    float z0=penumbraDepth(dark,size),z1=penumbraDepth(lit,size);
    if(min(z0,z1)<=0.0||max(abs(z0-depth),abs(z1-depth))>.03*depth)return factor;
    vec3 darkGain=decodeGain(texelFetch(InSampler,dark,0).rgb);
    vec3 litGain=decodeGain(texelFetch(InSampler,lit,0).rgb);
    if(any(lessThan(litGain-darkGain,vec3(-.015)))||dot(litGain-darkGain,vec3(.2126,.7152,.0722))<=.003)return factor;
    float coverage=sunDiskCoverage(distance,radius);
    float weight=smoothstep(pixelRadius,pixelRadius+.25,radius);
    weight*=1.0-smoothstep(max(0.0,radius-.5),radius,abs(distance));
    return mix(factor,mix(darkGain,litGain,coverage),weight);
}
#endif
vec3 srgbToLinear(vec3 color) {
    return mix(color/12.92,pow((color+.055)/1.055,vec3(2.4)),greaterThan(color,vec3(.04045)));
}
vec3 linearToSrgb(vec3 color) {
    return mix(color*12.92,1.055*pow(max(color,vec3(0.0)),vec3(1.0/2.4))-.055,
        greaterThan(color,vec3(.0031308)));
}
vec3 composeLight(vec3 nativeColor,vec3 gain,vec3 specular) {
    vec3 diffuse=nativeColor*gain;
#if DIRECTIONAL_SPECULAR
    const float MAX_LINEAR_REFLECTION=.12;
    vec3 reflection=clamp(specular,vec3(0.0),vec3(MAX_LINEAR_REFLECTION));
    return linearToSrgb(srgbToLinear(diffuse)+reflection);
#else
    return diffuse;
#endif
}
vec3 displaySpecularDiagnostic(vec3 specular) {
    vec3 compressed=max(specular,vec3(0.0))/(vec3(0.15)+max(specular,vec3(0.0)));
    return mix(compressed*12.92,1.055*pow(compressed,vec3(1.0/2.4))-.055,greaterThan(compressed,vec3(.0031308)));
}
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    vec3 nativeColor=texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb,specular=vec3(0.0);
    bool sameSize=all(equal(maskSize,nativeSize));
#if SUN_PENUMBRA
    // A planar fit is already stored on both sides of the edge. Point-select
    // on the correct receiver instead of mixing parameters across edges.
    ivec2 sunAnchor=clamp(ivec2(maskUv*vec2(maskSize)),ivec2(0),maskSize-1);
    vec4 sunEvidence=texelFetch(PenumbraSampler,sunAnchor,0);
    vec2 sunSample=maskUv*vec2(maskSize)-vec2(.5);
#endif
    if (sameSize) {
#if DIRECTIONAL_SPECULAR
        vec4 reflection=texture(SpecularSampler,maskUv);
        specular=reflection.rgb*reflection.a;
#endif
#if DEBUG_SPECULAR
        fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
        return;
#endif
        vec3 gain=decodeGain(texture(InSampler,maskUv).rgb);
#if SUN_PENUMBRA
        gain=softenSunEdge(gain,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth);
#endif
        fragColor = vec4(composeLight(nativeColor,gain,specular),1.0);
        return;
    }
    // Only reconstruct the multiplicative lighting mask. Native color is never resampled.
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec3 sum=vec3(0.0),nearest=vec3(1.0); float weights=0.0,bestDifference=1.0e20;
#if DIRECTIONAL_SPECULAR
    float specularWeights=0.0;
#endif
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
            if(abs(distance)<lineDistance) {
                lineDistance=abs(distance);line=vec3(reconstruction.xy,distance);
            }
        }
#else
        vec3 factor = decodeGain(texelFetch(InSampler, p, 0).rgb);
#endif
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; }
        float weight = bilinear*exp2(-64.0*difference);
        sum += factor*weight; weights += weight;
#if DIRECTIONAL_SPECULAR
        if(difference<.03){
            vec4 reflection=texelFetch(SpecularSampler,p,0);
            specular+=reflection.rgb*(reflection.a*weight);specularWeights+=weight;
        }
#endif
    }
    vec3 factor = weights > 1.0e-6 ? sum/weights : nearest;
#if SHADOW_RECONSTRUCTION
    if(lineDistance<1e10 && weights>1e-6 && bestDifference<.03) {
        if(stableWeight>1e-5)line.z=stableDistance/stableWeight;
        vec2 width=abs(line.xy)*vec2(maskSize)/vec2(nativeSize);
        float coverage=lineCoverage(line.z,width);
        factor=mix(low,high,coverage);
    }
#endif
#if SUN_PENUMBRA
    factor=softenSunEdge(factor,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth);
#endif
#if DIRECTIONAL_SPECULAR
    specular/=max(specularWeights,1.0e-6);
#endif
#if DEBUG_SPECULAR
    fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
    return;
#endif
    fragColor = vec4(composeLight(nativeColor,factor,specular),1.0);
}
