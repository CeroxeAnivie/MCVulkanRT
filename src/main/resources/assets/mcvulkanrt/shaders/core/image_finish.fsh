#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
uniform sampler2D InSampler;
in vec2 texCoord;
out vec4 fragColor;
const vec3 luma=vec3(.2126,.7152,.0722);
void main() {
    vec2 px=1./vec2(textureSize(InSampler,0));
    vec4 original=texture(InSampler,texCoord);
    vec3 c=original.rgb; float y=dot(c,luma);
    if(Finish.x>=2.) {
        vec3 l=texture(InSampler,texCoord-vec2(px.x,0)).rgb, r=texture(InSampler,texCoord+vec2(px.x,0)).rgb;
        vec3 u=texture(InSampler,texCoord+vec2(0,px.y)).rgb, d=texture(InSampler,texCoord-vec2(0,px.y)).rgb;
        vec2 gradient=vec2(dot(r-l,luma),dot(u-d,luma));float extent=length(gradient);
        if(extent>.025) {
            vec2 stepUv=px*normalize(vec2(-gradient.y,gradient.x))*.76;
            vec3 along=.5*(texture(InSampler,texCoord-stepUv).rgb+texture(InSampler,texCoord+stepUv).rgb);
            float diagonal=2.*abs(gradient.x*gradient.y)/(extent*extent);
            vec3 fine=c-(l+r+u+d)*.25;
            c=mix(c+clamp(fine*.14,vec3(-.012),vec3(.012)),along,smoothstep(.09,.36,extent)*diagonal*.72);
        }
    }
    if(Finish.x==1. || Finish.x==3.) {
        // Range weighting keeps lit windows and the dark sky independent at their shared silhouette.
        vec2 radius=px*(.012*float(textureSize(InSampler,0).y));
        const vec2 taps[4]=vec2[4](vec2(.93,.37),vec2(-.37,.93),vec2(-.93,-.37),vec2(.37,-.93));
        float sum=y,weight=1.;
        for(int i=0;i<4;i++) {
            float v=dot(texture(InSampler,texCoord+taps[i]*radius).rgb,luma);
            float w=exp2(-22.*(v-y)*(v-y));sum+=v*w;weight+=w;
        }
        float exposure=exp2(clamp((.39-sum/weight)*.92,-.55,.34));
        c=exposure*c/(1.+(exposure-1.)*clamp(c,0.,1.));
    }
    fragColor=vec4(c,original.a);
}
