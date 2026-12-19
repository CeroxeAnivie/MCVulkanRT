#version 330
#moj_import <mcvulkanrt:sensor_controls.glsl>
uniform sampler2D InSampler;
uniform sampler2D HistorySampler;
out vec4 fragColor;

// Two texels for the entire camera: one exposure solution and one shutter clock.
// Meter in log light, not display-space averages. Sampling is independent of screen resolution.
void main() {
    int mode=int(Camera.x);
    float n=Camera.y, t=Camera.z, gain=1., logLight=0.;
    if(mode>=1 && mode<=3) {
        float s=0., w=0.;
        for(int y=0;y<7;++y) for(int x=0;x<7;++x) {
            vec2 p=(vec2(x,y)+.5)/7.-.5;
            float weight=Timing.z==1.?exp2(-18.*dot(p,p)):1.;
            vec3 c=toLight(textureLod(InSampler,.5+p*(Timing.z==2.?.12:1.),0.).rgb);
            s+=weight*log2(max(dot(c,vec3(.2126,.7152,.0722)),.0004)); w+=weight;
        }
        logLight=s/w;
        if(Timing.y<.5) {
            float last=texelFetch(HistorySampler,ivec2(0),0).r;
            logLight=mix(last,logLight,1.-exp2(-Timing.x*Style.z*(logLight>last?3.:1.3)));
        }
        float desired=clamp(.18*exp2(Timing.w-logLight),.125,16.);
        // Reference exposure is f/5.6, 1/125 s, ISO 100. Priority modes solve for the other control.
        float ratio=desired/(125.*5.6*5.6*Camera.w);
        if(mode==1) n=clamp(5.6*pow(1./desired,.22),1.4,16.);
        if(mode!=3) t=clamp(ratio*n*n,.001,1.);
        else n=clamp(sqrt(t/ratio),1.4,16.);
    }
    if(mode>0) gain=clamp(125.*5.6*5.6*t*Camera.w/(n*n) * (mode==4?exp2(Timing.w):1.),1./128.,128.);
    if(gl_FragCoord.x<1.) { fragColor=vec4(logLight,gain,n,t); return; }
    vec4 old=vec4(0);
    if(Timing.y<.5) old=texelFetch(HistorySampler,ivec2(1,0),0);
    float prior=old.z>.5?0.:old.x;
    float add=min(Timing.x,max(0.,t-prior));
    float elapsed=prior+add;
    float closed=float(elapsed>=t-.00001);
    fragColor=vec4(elapsed,add/max(.000001,elapsed),closed,max(closed,old.w));
}
