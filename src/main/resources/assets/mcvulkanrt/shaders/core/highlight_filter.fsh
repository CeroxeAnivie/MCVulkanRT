#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D NativeSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    vec2 px=1./vec2(textureSize(NativeSampler,0));
    vec3 sum=vec3(0);
    float midtone=0.;
    // Compact bright-pass; suppress ordinary midtones, retain the hue of lanterns.
    for(int j=0;j<3;j++) for(int i=0;i<3;i++) {
        vec3 c=texture(NativeSampler,texCoord+(vec2(i,j)-1.)*px*3.).rgb;
        float peak=max(c.r,max(c.g,c.b)), floorChannel=min(c.r,min(c.g,c.b));
        float white=dot(c,vec3(.2126,.7152,.0722));
        midtone+=min(white*4.,1.);
        float spectral=peak*smoothstep(.10,.52,peak-floorChannel);
        // Saturated diffuse pigment is common in sunlit terrain. Require a brighter
        // source outdoors, without suppressing coloured lamps in a dark interior.
        sum+=c*max(smoothstep(.76,.99,white),smoothstep(.46+.39*Finish.y,.92+.075*Finish.y,spectral));
    }
    fragColor=vec4(sum,midtone)/9.;
}
