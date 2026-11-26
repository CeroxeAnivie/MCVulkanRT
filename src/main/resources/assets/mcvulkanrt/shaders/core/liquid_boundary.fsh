#version 330
uniform sampler2D DepthSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
in vec3 extinction;
in vec3 relativePosition;
in vec4 fluidOptics;
out vec4 fragColor;
vec3 pointAt(vec2 ndc,float depth){vec4 p=WorldFromClip*vec4(ndc,depth,1.0);return p.xyz/p.w;}
void main(){
    ivec2 pixel=ivec2(gl_FragCoord.xy);vec2 ndc=(gl_FragCoord.xy/vec2(textureSize(DepthSampler,0)))*2.0-1.0;
    float depth=texelFetch(DepthSampler,pixel,0).r;
    float endDistance=depth>0.0?min(length(pointAt(ndc,depth)-EyeOffset.xyz),Control.x):Control.x;
    float boundaryDistance=length(relativePosition-EyeOffset.xyz);
    float span=max(endDistance-boundaryDistance,0.0)*(gl_FrontFacing?1.0:-1.0);
    fragColor=vec4(extinction*span,fluidOptics.y<.5 && boundaryDistance<endDistance+1e-4?1.0:0.0);
}
