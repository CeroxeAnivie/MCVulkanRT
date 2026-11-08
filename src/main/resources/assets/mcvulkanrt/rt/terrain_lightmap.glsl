layout(set=0,binding=36,std430) readonly buffer NativeLightmapWords { uint words[]; } nativeLightmap;
vec3 nativeLightTexel(ivec2 level) {
    level=clamp(level,ivec2(0),ivec2(15));
    if(nativeLightmap.words[3]==1u)
        return unpackUnorm4x8(nativeLightmap.words[4u+uint(level.y*16+level.x)]).rgb;
    uint offset=4u+uint(level.y*16+level.x)*3u;
    return vec3(uintBitsToFloat(nativeLightmap.words[offset]),uintBitsToFloat(nativeLightmap.words[offset+1u]),
                uintBitsToFloat(nativeLightmap.words[offset+2u]));
}
// A corrected RGB component needs only that component of each of its four texels.
// The legacy float layout remains readable for standalone synthetic/native tests.
float nativeLightChannelTexel(uint texel,uint channel) {
    if(nativeLightmap.words[3]==1u)
        return float((nativeLightmap.words[4u+texel]>>(channel*8u))&255u)/255.0;
    return uintBitsToFloat(nativeLightmap.words[4u+texel*3u+channel]);
}
float nativeLightChannel(float block,float sky,uint channel) {
    vec2 level=clamp(vec2(block,sky),0.0,1.0)*15.0;
    uvec2 low=uvec2(level),high=min(low+uvec2(1u),uvec2(15u));
    vec2 f=level-vec2(low);
    return mix(mix(nativeLightChannelTexel(low.y*16u+low.x,channel),
                   nativeLightChannelTexel(low.y*16u+high.x,channel),f.x),
               mix(nativeLightChannelTexel(high.y*16u+low.x,channel),
                   nativeLightChannelTexel(high.y*16u+high.x,channel),f.x),f.y);
}
vec3 nativeLightResponse(float block,float sky) {
    if(nativeLightmap.words[0]!=0x4d434c4du) return vec3(.04+.75*block+.55*sky);
    vec2 level=clamp(vec2(block,sky),0.0,1.0)*15.0;
    ivec2 low=ivec2(floor(level)); vec2 f=fract(level);
    return mix(mix(nativeLightTexel(low),nativeLightTexel(low+ivec2(1,0)),f.x),
               mix(nativeLightTexel(low+ivec2(0,1)),nativeLightTexel(low+ivec2(1,1)),f.x),f.y);
}
// Apply colored visibility to the actual nonlinear host response, preserving ambient/gamma/effects.
vec3 correctedLightResponse(vec3 local,float sky) {
    if(nativeLightmap.words[0]!=0x4d434c4du)return vec3(.04)+.75*local+vec3(.55*sky);
    return vec3(nativeLightChannel(local.r,sky,0u),nativeLightChannel(local.g,sky,1u),
                nativeLightChannel(local.b,sky,2u));
}
vec3 nativeLightGain(vec3 target,vec3 baseline) {
    // A black native pixel contains no recoverable albedo. Never divide by zero or invent white energy.
    return vec3(baseline.r>=1.0/255.0?target.r/baseline.r:1.0,
                baseline.g>=1.0/255.0?target.g/baseline.g:1.0,
                baseline.b>=1.0/255.0?target.b/baseline.b:1.0);
}

vec3 correctedLightResponse(vec3 local,vec3 sky){
    if(nativeLightmap.words[0]!=0x4d434c4du)return vec3(.04)+.75*local+.55*sky;
    return vec3(nativeLightChannel(local.r,sky.r,0u),nativeLightChannel(local.g,sky.g,1u),
                nativeLightChannel(local.b,sky.b,2u));
}
