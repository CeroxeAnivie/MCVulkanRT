#version 330
uniform sampler2D InSampler;
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    if(texelFetch(NativeSampler,ivec2(1,0),0).z<.5) discard;
    fragColor=texture(InSampler,texCoord);
}
