#version 330
uniform sampler2D InSampler;
uniform sampler2D HistorySampler;
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    float w=texelFetch(NativeSampler,ivec2(1,0),0).g;
    vec3 c=texture(InSampler,texCoord).rgb;
    vec3 sampleLight=mix(c/12.92, pow((c+.055)/1.055,vec3(2.4)), greaterThan(c,vec3(.04045)));
    if(w<1.) sampleLight=mix(texture(HistorySampler,texCoord).rgb,sampleLight,w);
    fragColor=vec4(sampleLight,1.);
}
