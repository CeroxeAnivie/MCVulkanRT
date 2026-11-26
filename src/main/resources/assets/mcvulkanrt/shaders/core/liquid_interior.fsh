#version 330
uniform sampler2D DepthSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
in vec2 texCoord;
out vec4 fragColor;
void main(){
    float depth=texture(DepthSampler,texCoord).r;
    vec4 p=WorldFromClip*vec4(texCoord*2.0-1.0,max(depth,1e-9),1.0);
    float distance=depth>0.0?min(length(p.xyz/p.w-EyeOffset.xyz),Control.x):Control.x;
    fragColor=vec4(Interior.rgb*distance,0.0);
}
