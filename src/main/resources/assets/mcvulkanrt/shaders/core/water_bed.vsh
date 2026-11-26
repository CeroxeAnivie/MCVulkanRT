#version 330
in vec3 Position;
in vec2 UV0;
in vec4 Color;
in ivec2 UV2;
uniform sampler2D LightSampler;
layout(std140) uniform BedSection {vec4 Offset;};
out vec2 uv;
out vec3 lit;
out float height;
void main(){
    vec3 p=Position+Offset.xyz;
    height=p.y+32.0;
    gl_Position=vec4(p.x/24.0,p.z/24.0,height/48.0,1.0);
    uv=UV0;lit=Color.rgb*texelFetch(LightSampler,clamp(UV2/16,ivec2(0),ivec2(15)),0).rgb;
}
