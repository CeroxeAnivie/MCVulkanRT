#version 330
#moj_import <mcvulkanrt:display_color.glsl>
uniform sampler2D NativeSampler;
uniform sampler2D OpticalDepthSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
in vec2 texCoord;
out vec4 fragColor;
void main(){
    ivec2 pixel=ivec2(gl_FragCoord.xy);vec3 original=texelFetch(NativeSampler,pixel,0).rgb;
    vec3 optical=max(texelFetch(OpticalDepthSampler,pixel,0).rgb,vec3(0.0));
    if(max(optical.r,max(optical.g,optical.b))<1e-5){fragColor=vec4(original,1.0);return;}
    vec3 transmission=exp(-min(optical*Control.y,vec3(80.0)));
    fragColor=vec4(linear_to_srgb(mix(SourceColor.rgb,srgb_to_linear(original),transmission)),1.0);
}
