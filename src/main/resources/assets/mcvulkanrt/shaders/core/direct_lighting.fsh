#version 450
layout(location=0,binding=0) uniform sampler2D InSampler;
layout(location=1,binding=1) uniform sampler2D NativeSampler;
layout(location=2,binding=2) uniform sampler2D DepthSampler;
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 fragColor;

// COMPACT_RESPONSE_UNORM8: exact neutral byte 128; enough range for a native
// 1/255 response to reach full brightness without the old 15.65 gain ceiling.
vec3 decodeGain(vec3 encoded) {
    vec3 code=encoded*255.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
}
void main() {
    ivec2 nativePixel=ivec2(gl_FragCoord.xy);
    float centerDepth=texelFetch(DepthSampler,nativePixel,0).r;
    if(centerDepth<=0)discard;
    ivec2 maskSize=textureSize(InSampler,0);
    vec2 maskUv=vec2(texCoord.x,1.0-texCoord.y);
    vec3 factor=vec3(1);
    if(all(equal(maskSize,textureSize(DepthSampler,0)))) {
        vec4 sampleValue=texture(InSampler,maskUv);
        factor=mix(vec3(1),decodeGain(sampleValue.rgb),clamp(sampleValue.a,0,1));
    } else {
        // V4 four-neighbor depth reconstruction; native color is never resampled.
        vec2 samplePosition=maskUv*vec2(maskSize)-vec2(.5);
        ivec2 base=ivec2(floor(samplePosition));
        vec2 fraction=fract(samplePosition);
        vec3 sum=vec3(0),nearest=vec3(1);
        float weights=0,bestDifference=1e20;
        for(int y=0;y<2;y++)for(int x=0;x<2;x++) {
            ivec2 p=clamp(base+ivec2(x,y),ivec2(0),maskSize-ivec2(1));
            vec2 uv=(vec2(p)+vec2(.5))/vec2(maskSize);uv.y=1.0-uv.y;
            float depth=texture(DepthSampler,uv).r;
            if(depth<=0)continue;
            float difference=abs(depth-centerDepth)/max(depth,centerDepth);
            vec4 sampleValue=texelFetch(InSampler,p,0);
            vec3 value=mix(vec3(1),decodeGain(sampleValue.rgb),clamp(sampleValue.a,0,1));
            if(difference<bestDifference){bestDifference=difference;nearest=value;}
            vec2 axis=mix(vec2(1)-fraction,fraction,vec2(x,y));
            float weight=axis.x*axis.y*exp2(-64.0*difference);
            sum+=value*weight;weights+=weight;
        }
        // Keep the newer rejection of a different receiver at thin/disoccluded edges.
        if(bestDifference<=.03)factor=weights>1e-6?sum/weights:nearest;
    }
    vec4 nativeColor=texelFetch(NativeSampler,nativePixel,0);
    if(all(equal(factor,vec3(1)))){fragColor=nativeColor;return;}
    // Gain is the host lightmap target/original response, including its own
    // gamma, weather and effect saturation. A second shoulder changes source
    // brightness depending on whether MC already baked that source.
    fragColor=vec4(nativeColor.rgb*factor,nativeColor.a);
}
