#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D InSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    vec2 size=vec2(textureSize(InSampler,0)), px=1./size;
    vec4 center=texture(InSampler,texCoord);
    vec3 glow=center.rgb*.36;
    for(int i=0;i<4;i++) glow+=texture(InSampler,texCoord+(vec2(i%2,i/2)*2.-1.)*px*1.4).rgb*.16;
    vec2 aspect=vec2(size.x/size.y,1.);
    vec2 d=(texCoord-SunScreen.xy)*aspect;
    float r2=dot(d,d);
    vec2 axis=SunScreen.xy-.5;
    vec2 ghost=(texCoord-(.5-.55*axis))*aspect;
    float flare=.081*exp2(-46.*r2)+.073*exp2(-1650.*r2);
    vec3 lens=flare*sunlight()+vec3(.010,.017,.019)*exp2(-960.*dot(ghost,ghost));
    fragColor=vec4(.11*glow+center.a*lens,1.);
}
