#version 330
#moj_import <minecraft:fog.glsl>
layout(std140) uniform OpticalFrame { mat4 ViewFromClip; mat4 ViewRotation; };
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
#if OPTICAL_DIFFUSE
uniform sampler2D IndirectSampler;
uniform sampler2D ReceiverPlaneSampler;
#endif
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
uniform sampler2D ReceiverMaterialSampler;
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
#if OPTICAL_DIFFUSE
float receiverWeight(ivec2 samplePixel, vec2 rasterNdc, float depth) {
    vec4 plane = texelFetch(ReceiverPlaneSampler, samplePixel, 0);
    if (plane.w <= 0.0) return 0.0;
    float error = abs(dot(plane.xyz, vec3(rasterNdc, 1.0)) - depth);
    float tolerance = max(1e-8, depth * 2e-4);
    return 1.0 - smoothstep(tolerance * .4, tolerance, error);
}
#endif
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
vec3 softenSunEdge(vec3 factor,ivec2 anchor,vec4 evidence,vec2 samplePosition,ivec2 size,ivec2 nativeSize,float depth,vec2 rasterNdc) {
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
#if OPTICAL_DIFFUSE
    float receiverSupport=min(receiverWeight(anchor,rasterNdc,depth),
        min(receiverWeight(dark,rasterNdc,depth),receiverWeight(lit,rasterNdc,depth)));
    if(receiverSupport<=0.0)return factor;
#else
    float z0=penumbraDepth(dark,size),z1=penumbraDepth(lit,size);
    if(min(z0,z1)<=0.0||max(abs(z0-depth),abs(z1-depth))>.03*depth)return factor;
#endif
    vec3 darkGain=decodeGain(texelFetch(InSampler,dark,0).rgb);
    vec3 litGain=decodeGain(texelFetch(InSampler,lit,0).rgb);
    if(any(lessThan(litGain-darkGain,vec3(-.015)))||dot(litGain-darkGain,vec3(.2126,.7152,.0722))<=.003)return factor;
    float coverage=sunDiskCoverage(distance,radius);
    float weight=smoothstep(pixelRadius,pixelRadius+.25,radius);
    weight*=1.0-smoothstep(max(0.0,radius-.5),radius,abs(distance));
#if OPTICAL_DIFFUSE
    weight*=receiverSupport;
#endif
    return mix(factor,mix(darkGain,litGain,coverage),weight);
}
#endif
vec3 addedRadiance(vec3 specular, vec3 indirect) {
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
    vec4 material = texelFetch(ReceiverMaterialSampler,ivec2(gl_FragCoord.xy),0);
    vec3 albedo = material.rgb * material.rgb;
    // Emission belongs to this raster texel, not to the downsampled incident light or its gain.
    const float MINERAL_RADIANCE = .24;
    indirect = albedo * (indirect + MINERAL_RADIANCE * material.a);
#endif
#if DIRECTIONAL_SPECULAR
    const float MAX_LINEAR_REFLECTION=.12;
    vec3 reflection=clamp(specular,vec3(0.0),vec3(MAX_LINEAR_REFLECTION));
    indirect += reflection;
#endif
    return indirect;
}
vec3 displaySpecularDiagnostic(vec3 specular) {
    vec3 compressed=max(specular,vec3(0.0))/(vec3(0.15)+max(specular,vec3(0.0)));
    return mix(compressed*12.92,1.055*pow(compressed,vec3(1.0/2.4))-.055,greaterThan(compressed,vec3(.0031308)));
}
vec3 lightRasterReceiver(vec3 raster, vec3 gain, vec3 specular, vec3 indirect, vec2 ndc, float depth) {
    vec3 added = addedRadiance(specular, indirect);
    if (FogAirExtinction <= 0.0) {
        vec3 diffuse = raster * gain;
        return any(greaterThan(added, vec3(0))) ? linear_to_srgb(srgb_to_linear(diffuse) + added) : diffuse;
    }
    if (all(equal(gain, vec3(1))) && all(equal(added, vec3(0)))) return raster;
    vec4 v = ViewFromClip * vec4(ndc, depth, 1.0);
    vec3 pos = transpose(mat3(ViewRotation)) * (v.xyz / v.w);
    float edge = linear_fog_value(fog_cylindrical_distance(pos), FogRenderDistanceStart, FogRenderDistanceEnd) * FogColor.a;
    float t = air_transmission(length(pos));
    if (edge >= 1.0 || t < 1e-5) return raster;
    // Remove the display-space edge first. The lighting delta then acts only on transmitted surface radiance.
    vec3 throughAir = (raster - edge * FogColor.rgb) / (1.0 - edge);
    vec3 observed = srgb_to_linear(throughAir);
    vec3 delta = added;
    if (any(notEqual(gain, vec3(1)))) {
        vec3 surface = max((observed - (1.0 - t) * FogAirMedium.rgb) / t, vec3(0));
        delta += srgb_to_linear(linear_to_srgb(surface) * gain) - surface;
    }
    return mix(linear_to_srgb(max(observed + t * delta, vec3(0))), FogColor.rgb, edge);
}
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    vec3 nativeColor=texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb,specular=vec3(0.0);
    vec3 indirect=vec3(0.0);
    bool sameSize=all(equal(maskSize,nativeSize));
    vec2 rasterNdc=texCoord*2.0-1.0;
#if SUN_PENUMBRA
    // A planar fit is already stored on both sides of the edge. Point-select
    // on the correct receiver instead of mixing parameters across edges.
    ivec2 sunAnchor=clamp(ivec2(maskUv*vec2(maskSize)),ivec2(0),maskSize-1);
    vec4 sunEvidence=texelFetch(PenumbraSampler,sunAnchor,0);
    vec2 sunSample=maskUv*vec2(maskSize)-vec2(.5);
#endif
    if (sameSize) {
#if OPTICAL_DIFFUSE
        ivec2 point=ivec2(maskUv*vec2(maskSize));
        float match=receiverWeight(point,rasterNdc,centerDepth);
        indirect=texelFetch(IndirectSampler,point,0).rgb*match;
#else
        float match=1.0;
#endif
#if DIRECTIONAL_SPECULAR
        vec4 reflection=texture(SpecularSampler,maskUv);
        specular=reflection.rgb*(reflection.a*match);
#endif
#if DEBUG_SPECULAR
        fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
        return;
#endif
        vec3 gain=mix(vec3(1.0),decodeGain(texture(InSampler,maskUv).rgb),match);
#if SUN_PENUMBRA
        gain=softenSunEdge(gain,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth,rasterNdc);
#endif
        fragColor = vec4(lightRasterReceiver(nativeColor,gain,specular,indirect,rasterNdc,centerDepth),1.0);
        return;
    }
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec3 sum=vec3(0.0); float weights=0.0;
#if !OPTICAL_DIFFUSE
    vec3 nearest=vec3(1.0); float bestDifference=1.0e20;
#endif
#if DIRECTIONAL_SPECULAR
    float specularWeights=0.0;
#endif
#if SHADOW_RECONSTRUCTION
    vec3 low=vec3(1e20),high=vec3(-1e20),line=vec3(0.0);float lineDistance=1e20;
    float stableDistance=0.,stableWeight=0.;
#endif
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float bilinear=axis.x*axis.y;
#if OPTICAL_DIFFUSE
        // All planes come from the RT receiver. Raster depth at the tap can
        // belong to a different surface (e.g. a cutout or a thin silhouette).
        float weight=bilinear*receiverWeight(p,rasterNdc,centerDepth);
        if(weight<=0.0) continue;
        indirect+=texelFetch(IndirectSampler,p,0).rgb*weight;
        vec3 factor=decodeGain(texelFetch(InSampler,p,0).rgb);
#else
        vec2 uv = (vec2(p)+vec2(0.5))/vec2(maskSize);
        uv.y = 1.0-uv.y;
        float depth = texture(DepthSampler, uv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
#if SHADOW_RECONSTRUCTION
        vec4 reconstruction=texelFetch(ReconstructionSampler,p,0);
        vec3 factor=reconstruction.a>0.0?decodeGain(texelFetch(InSampler,p,0).rgb):reconstruction.rgb;
        if(difference<.03){low=min(low,factor);high=max(high,factor);}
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
#endif
        sum += factor*weight; weights += weight;
#if DIRECTIONAL_SPECULAR
#if !OPTICAL_DIFFUSE
        if(difference<.03){
#endif
            vec4 reflection=texelFetch(SpecularSampler,p,0);
            specular+=reflection.rgb*(reflection.a*weight);specularWeights+=weight;
#if !OPTICAL_DIFFUSE
        }
#endif
#endif
    }
#if OPTICAL_DIFFUSE
    // Tiny amounts of valid support fade to neutral instead of flashing to a
    // full-strength sample as it enters/leaves the reconstruction footprint.
    float support=smoothstep(0.0,.4,weights);
    float normalization=support/max(weights,1e-6);
    vec3 factor=vec3(1.0-support)+sum*normalization;
    indirect*=normalization;
    // A thin silhouette can hide every coarse tap while leaving parts of
    // the surface visible. Recover direct light from the surrounding ring,
    // using the same plane test; never borrow the foreground or widen flux.
    if(weights<.4){
        vec3 outer=vec3(0.0);float outerWeight=0.0;
        for(int y=-1;y<=2;++y)for(int x=-1;x<=2;++x){
            if(x>=0&&x<=1&&y>=0&&y<=1)continue;
            ivec2 p=base+ivec2(x,y);
            if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,maskSize)))continue;
            vec2 distance=abs(vec2(x,y)-fraction);
            vec2 kernel=max(vec2(1.0)-.5*distance,vec2(0.0));
            float w=kernel.x*kernel.y*receiverWeight(p,rasterNdc,centerDepth);
            if(w<=0.0)continue;
            outer+=decodeGain(texelFetch(InSampler,p,0).rgb)*w;
            outerWeight+=w;
        }
        float recovered=(1.0-support)*smoothstep(0.0,.18,outerWeight);
        factor+=(outer/max(outerWeight,1e-6)-vec3(1.0))*recovered;
    }
#else
    vec3 factor = weights > 1.0e-6 ? sum/weights : nearest;
#endif
#if SHADOW_RECONSTRUCTION
    if(lineDistance<1e10 && weights>1e-6 && bestDifference<.03) {
        if(stableWeight>1e-5)line.z=stableDistance/stableWeight;
        vec2 width=abs(line.xy)*vec2(maskSize)/vec2(nativeSize);
        float coverage=lineCoverage(line.z,width);
        factor=mix(low,high,coverage);
    }
#endif
#if SUN_PENUMBRA
    factor=softenSunEdge(factor,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth,rasterNdc);
#endif
#if DIRECTIONAL_SPECULAR
    specular/=max(specularWeights,1.0e-6);
#if OPTICAL_DIFFUSE
    specular*=support;
#endif
#endif
#if DEBUG_SPECULAR
    fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
    return;
#endif
    fragColor = vec4(lightRasterReceiver(nativeColor,factor,specular,indirect,rasterNdc,centerDepth),1.0);
}
