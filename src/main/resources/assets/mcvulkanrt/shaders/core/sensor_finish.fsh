#version 330
#moj_import <mcvulkanrt:sensor_controls.glsl>
uniform sampler2D InSampler;
uniform sampler2D NativeSampler;
uniform sampler2D HistorySampler;
uniform sampler2D SceneSampler;
uniform sampler2D DepthSampler;
#moj_import <mcvulkanrt:sensor_lut.glsl>
#moj_import <mcvulkanrt:print_response.glsl>
in vec2 texCoord;
out vec4 fragColor;
const vec3 luma=vec3(.2126,.7152,.0722);
float noise(ivec2 p,int frame) {
    uvec3 n=uvec3(p,frame); uint h=n.x*1597334677u+n.y*3812015801u+n.z*2798796415u;
    h=(h^(h>>15u))*2246822519u; return float(h^(h>>13u))*(1./4294967296.);
}
vec3 sampleLight(vec2 uv) {
    if(Style.w<.5) return toLight(texture(InSampler,uv).rgb);
    if(texelFetch(NativeSampler,ivec2(1,0),0).w>.5) return texture(HistorySampler,uv).rgb;
    return texture(InSampler,uv).rgb;
}
vec3 colorLook(vec3 c,int grade) {
    if(grade==0) return c;
    if(grade==8) return printResponse(c,vec3(0),1.,0.);
    if(grade==7) return sampleColorLut(DepthSampler,c);
    float y=dot(c,luma), mid=4.*y*(1.-y);
    if(grade==1) return mix(vec3(y),c,1.16)+mid*vec3(.014,.004,-.012);
    if(grade==2) return c*vec3(1.07,1.02,.90)+mid*vec3(.04,.004,-.02);
    if(grade==3) return c+mid*mix(vec3(-.06,.029,.052),vec3(.084,.016,-.043),smoothstep(.15,.70,y));
    if(grade==4) return (mix(vec3(y),c,.47)-.46)*1.16+.46;
    if(grade==5) return c+mid*mix(vec3(-.027,-.017,.06),vec3(.048,.05,-.05),y);
    return vec3(dot(c,vec3(.30,.57,.13)));
}
vec3 graded(vec2 uv,float gain) {
    vec3 c=sampleLight(uv);
    return colorLook(toDisplay(c*gain/(1.+c*max(gain-1.,0.))),int(Style.x));
}
void main() {
    vec2 size=vec2(textureSize(InSampler,0)); int medium=int(Style.y), frame=int(Style.z);
    ivec2 pos=ivec2(gl_FragCoord.xy); vec2 uv=texCoord;
    if(medium==3) {
        uv.x+=(noise(ivec2(0,pos.y/7),frame)-.5)*1.4/size.x;
        vec2 grid=min(size,vec2(768,576));uv=(floor(uv*grid)+.5)/grid;
    }
    float gain=texelFetch(NativeSampler,ivec2(0),0).g;vec3 c=graded(uv,gain);
    if(medium!=0) {
        float y=dot(c,luma); float grain=noise(pos,frame)-.5;
        if(medium<=2) {
            if(medium==2) c=vec3(y);
            c+=grain*(medium==2?.075:.043)*(.25+.75*sin(clamp(y,0.,1.)*3.14159));
        } else {
            vec3 neighbor=graded(uv-vec2(2.5/size.x,0),gain);
            c=vec3(y)+mix(c-y,neighbor-dot(neighbor,luma),.46);
            float line=float((pos.y&1)*2-1);
            float dark=1.-smoothstep(.02,.48,y), sensitivity=min(3.,sqrt(Camera.w));
            float fixedNoise=noise(ivec2(pos.x,0),0)-.5, hot=step(.99992,noise(pos,0));
            vec2 chroma=vec2(noise(ivec2(pos.x/4,pos.y),frame+1),noise(ivec2(pos.x/4,pos.y),frame+2))-.5;
            float drop=noise(ivec2(pos.x/64,pos.y/2),frame);
            c=c*(1.+.025*line)+sensitivity*((.012+.025*dark)*grain+dark*(.009*fixedNoise+.13*hot));
            c+=sensitivity*.018*dark*vec3(chroma.x,-.28*chroma.x-.11*chroma.y,chroma.y);
            c+=texture(SceneSampler,vec2(uv.x,.5)).rgb*(medium==3?.36:.15);
            if(medium==3 && drop>.9997)c=mix(c,vec3(y),.8)+.045;
            if(medium==4) c*=.965+.035*cos((gl_FragCoord.x+vec3(0.,1.,2.))*2.0944);
        }
    }
    fragColor=vec4(c,1.);
}
