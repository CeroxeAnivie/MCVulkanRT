#version 330
uniform sampler2D AtlasSampler;
uniform sampler2D FootprintSampler;
in vec2 uv;
in vec3 lit;
in float height;
out vec4 fragColor;
void main(){
    float surface=texelFetch(FootprintSampler,ivec2(gl_FragCoord.xy),0).r;
    if(height>=surface-.008)discard;
    vec4 albedo=texture(AtlasSampler,uv);
    if(albedo.a<.5)discard;
    fragColor=vec4(albedo.rgb*lit,height);
}
