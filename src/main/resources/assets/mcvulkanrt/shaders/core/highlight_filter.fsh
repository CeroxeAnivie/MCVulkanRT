#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
uniform sampler2D InSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    vec2 px=1./vec2(textureSize(NativeSampler,0));
    vec3 sum=vec3(0);
    // Compact bright-pass; suppress ordinary midtones, retain the hue of lanterns.
    for(int j=0;j<3;j++) for(int i=0;i<3;i++) {
        vec3 c=texture(NativeSampler,texCoord+(vec2(i,j)-1.)*px*3.).rgb;
        sum+=c*smoothstep(.73,.98,dot(c,vec3(.24,.65,.11)));
    }
    float source=0.;
    if(SunScreen.z>0. && Sun.y>-.04 && all(greaterThan(SunScreen.xy,vec2(.002))) && all(lessThan(SunScreen.xy,vec2(.998)))) {
        for(int i=0;i<4;i++) {
            vec2 uv=SunScreen.xy+(vec2(i%2,i/2)-.5)*px*5.;
            source += float(texture(DepthSampler,uv).r<=0.) * (1.-texture(InSampler,uv).a);
        }
    }
    fragColor=vec4(sum/9.,source*.25*Sun.w*smoothstep(-.04,.05,Sun.y));
}
