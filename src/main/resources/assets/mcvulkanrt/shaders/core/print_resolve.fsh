#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
#moj_import <mcvulkanrt:print_response.glsl>
uniform sampler2D InSampler;
#ifdef LOCAL_EXPOSURE
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
// Reuse the published, world-anchored light probes. The scene colour itself
// is never sampled outside the current pixel (including in-place draws).
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>

vec2 shelteredPrint(ivec2 pixel,vec2 observer){
    float z=texelFetch(DepthSampler,pixel,0).r;
    if(z<=0. || ToIrradiance.w==0.)return observer;
    vec3 delta=worldRelative((vec2(pixel)+.5)/vec2(textureSize(DepthSampler,0)),z);
    // The inner 92 blocks are supported even as the section atlas scrolls.
    float range=1.-smoothstep(72.,92.,length(delta));
    if(range<=0.)return observer;
    vec4 local=incidentField(EyeInField.xyz+delta,vec3(0.));
    // A skylight opening over the observer must not stop down distant lamps.
    // Require actual local emission transport AND a sheltered receiver. Empty
    // probes, moonlit exteriors and unlit caves do not acquire a light source.
    float practical=max(local.r,max(local.g,local.b));
    float sheltered=(1.-smoothstep(.32,.93,local.a))*smoothstep(.01,.14,practical);
    float weight=.83*range*sheltered;
    // Retain some eye adaptation and the original toe / highlight rolloff.
    // Apply the same weight to the daylight grade to avoid blue lamp shadows.
    return mix(observer,vec2(max(observer.x,3.28),min(observer.y,.11)),weight);
}
#else
uniform sampler2D SceneSampler;
#endif
in vec2 texCoord;
out vec4 fragColor;
void main() {
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    vec4 lens=texture(InSampler,texCoord);
    vec2 response=vec2(1.+3.*lens.a,Finish.y);
#ifdef LOCAL_EXPOSURE
    vec4 scene=texelFetch(NativeSampler,pixel,0);
    response=shelteredPrint(pixel,response);
#else
    vec4 scene=texelFetch(SceneSampler,pixel,0);
#endif
    fragColor = vec4(printResponse(scene.rgb,lens.rgb,response.x,response.y), scene.a);
}
