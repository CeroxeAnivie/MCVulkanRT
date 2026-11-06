#version 330
uniform sampler2D GainSampler;
uniform sampler2D GiSampler;
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
uniform sampler2D ParametersSampler;
in vec2 texCoord;
out vec4 fragColor;

vec3 toLinear(vec3 c) {return mix(c/12.92,pow(max((c+.055)/1.055,vec3(0)),vec3(2.4)),greaterThan(c,vec3(.04045)));}
vec3 toSrgb(vec3 c) {return mix(c*12.92,1.055*pow(max(c,vec3(0)),vec3(1.0/2.4))-.055,greaterThan(c,vec3(.0031308)));}
float linearFog(float distanceValue,float start,float end) {
    if(distanceValue<=start)return 0;
    if(distanceValue>=end)return 1;
    return (distanceValue-start)/(end-start);
}
float nativeFog(float depth) {
    vec4 clip=vec4(texCoord*2-1,depth,1);
    vec4 view=vec4(dot(texelFetch(ParametersSampler,ivec2(0,0),0),clip),
                   dot(texelFetch(ParametersSampler,ivec2(1,0),0),clip),
                   dot(texelFetch(ParametersSampler,ivec2(2,0),0),clip),
                   dot(texelFetch(ParametersSampler,ivec2(3,0),0),clip));
    vec3 v=view.xyz/view.w;
    vec3 relative=vec3(dot(texelFetch(ParametersSampler,ivec2(4,0),0).xyz,v),
                       dot(texelFetch(ParametersSampler,ivec2(5,0),0).xyz,v),
                       dot(texelFetch(ParametersSampler,ivec2(6,0),0).xyz,v));
    vec4 ranges=texelFetch(ParametersSampler,ivec2(7,0),0);
    // MC 26.2's cylindrical metric includes vertical distance, as its original fog.glsl does.
    return max(linearFog(length(relative),ranges.x,ranges.y),
               linearFog(max(length(relative.xz),abs(relative.y)),ranges.z,ranges.w));
}
void main() {
    ivec2 nativePixel=ivec2(gl_FragCoord.xy);
    float centerDepth=texelFetch(DepthSampler,nativePixel,0).r;
    if(centerDepth<=0)discard;
    ivec2 size=textureSize(GainSampler,0);
    vec2 position=vec2(texCoord.x,1-texCoord.y)*vec2(size)-.5;
    ivec2 base=ivec2(floor(position));vec2 fraction=fract(position);
    vec3 gainSum=vec3(0),giSum=vec3(0),nearestGain=vec3(1),nearestGi=vec3(0);
    float weights=0,best=1e20;
    for(int y=0;y<2;y++)for(int x=0;x<2;x++) {
        ivec2 p=clamp(base+ivec2(x,y),ivec2(0),size-1);
        vec2 nativeUv=(vec2(p)+.5)/vec2(size);nativeUv.y=1-nativeUv.y;
        float depth=texture(DepthSampler,nativeUv).r;
        if(depth<=0)continue;
        float difference=abs(depth-centerDepth)/max(depth,centerDepth);
        vec4 direct=texelFetch(GainSampler,p,0),indirect=texelFetch(GiSampler,p,0);
        // Alpha is receiver validity. Visibility was already applied exactly once by the API.
        vec3 gain=mix(vec3(1),direct.rgb,clamp(direct.a,0,1));
        vec3 gi=indirect.rgb*clamp(indirect.a,0,1);
        if(difference<best){best=difference;nearestGain=gain;nearestGi=gi;}
        vec2 axis=mix(1-fraction,fraction,vec2(x,y));
        float weight=axis.x*axis.y*exp2(-64*difference);
        gainSum+=gain*weight;giSum+=gi*weight;weights+=weight;
    }
    vec4 nativeColor=texelFetch(NativeSampler,nativePixel,0);
    if(best>.03){fragColor=nativeColor;return;}
    vec3 gain=weights>1e-6?gainSum/weights:nearestGain;
    vec3 gi=weights>1e-6?giSum/weights:nearestGi;
    if(all(equal(gain,vec3(1))) && all(equal(gi,vec3(0)))){fragColor=nativeColor;return;}
    vec4 fogColor=texelFetch(ParametersSampler,ivec2(8,0),0);
    float fog=clamp(nativeFog(centerDepth)*fogColor.a,0,1);
    // API attributes use fog=0. Apply MC's per-pixel fog only here, preserving its existing fog color.
    vec3 baseFog=fogColor.rgb*fog;
    vec3 corrected=max(nativeColor.rgb-baseFog,vec3(0))*gain+baseFog;
    // The style gain belongs to MC's display domain; GI is an independent outgoing contribution.
    // Receiver albedo is already included in GI. Never multiply it by host color again.
    fragColor=vec4(toSrgb(toLinear(corrected)+gi*(1-fog)),nativeColor.a);
}
