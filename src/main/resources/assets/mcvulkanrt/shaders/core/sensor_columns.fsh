#version 330
#moj_import <mcvulkanrt:sensor_controls.glsl>
uniform sampler2D InSampler;
uniform sampler2D NativeSampler;
uniform sampler2D HistorySampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    float gain=texelFetch(NativeSampler,ivec2(0),0).g;
    bool held=Style.w>.5 && texelFetch(NativeSampler,ivec2(1,0),0).w>.5;
    vec3 spill=vec3(0);
    for(int i=0;i<96;i++) {
        vec2 uv=vec2(texCoord.x,(float(i)+.5)/96.);
        vec3 c=held?textureLod(HistorySampler,uv,0.).rgb:textureLod(InSampler,uv,0.).rgb;
        if(Style.w<.5)c=toLight(c);
        spill+=max(gain*c-vec3(.80),vec3(0));
    }
    fragColor=vec4(min(spill/96.,vec3(1)),1.);
}
