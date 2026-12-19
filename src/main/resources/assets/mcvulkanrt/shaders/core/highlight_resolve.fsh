#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D InSampler;
in vec2 texCoord;
flat in vec2 lensKey;
out vec4 fragColor;
void main() {
    vec2 size=vec2(textureSize(InSampler,0)), px=1./size;
    vec4 center=texture(InSampler,texCoord);
    vec3 glow=center.rgb*.30;
    // An opposed ring around the central tap gives bright colour a soft core and a wider tail.
    // No history, thresholded disc or additional reads in the full-resolution pass.
    vec2 dx=px*vec2(3.2,1.4), dy=px*vec2(-1.4,3.2);
    glow+=.175*(texture(InSampler,texCoord+dx).rgb+texture(InSampler,texCoord-dx).rgb
                +texture(InSampler,texCoord+dy).rgb+texture(InSampler,texCoord-dy).rgb);
    vec2 aspect=vec2(size.x/size.y,1.);
    vec2 d=(texCoord-SunScreen.xy)*aspect;
    float r2=dot(d,d);
    vec2 axis=SunScreen.xy-.5;
    vec2 ghost=(texCoord-(.5-.55*axis))*aspect;
    float flare=.081*exp2(-46.*r2)+.073*exp2(-1650.*r2);
    vec3 lens=flare*sunlight()+vec3(.010,.017,.019)*exp2(-960.*dot(ghost,ghost));
    float colour=max(glow.r,max(glow.g,glow.b))-min(glow.r,min(glow.g,glow.b));
    fragColor=vec4((.14+mix(.46,.15,Finish.y)*smoothstep(.025,.32,colour))*glow*(1.+Finish.w)+lensKey.x*lens,lensKey.y);
}
