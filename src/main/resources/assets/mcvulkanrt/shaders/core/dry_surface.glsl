#ifdef DRY_RELIEF
uniform sampler2D HistorySampler;
layout(std140) uniform DrySurfaceFrame {
    vec4 DrySun;  // direction to the sun, clear-weather daylight
    vec4 WindEye; // world-periodic horizontal eye, two independent wind phases
    vec4 RainEye; // world-periodic horizontal eye, precipitation amount and age
    vec4 DryMaterial; // mineral glow enabled, atmospheric relief enabled
};
in vec3 dryPosition;
in float drySkyLight;

#ifndef ALPHA_CUTOUT
// Surface film on exposed horizontal ground. No extra textures or liquid geometry.
vec3 rainFilm(vec3 base) {
    if(RainEye.z<=.01)return base;
    vec3 n=cross(dFdx(dryPosition),dFdy(dryPosition));
    float area=length(n);
    if(area<1.e-9 || drySkyLight<.86)return base;
    // The derivative winding follows framebuffer orientation. Use the visible face's normal.
    n*=(dot(n,dryPosition)>0.?-1.:1.)/area;
    if(n.y<.93)return base;
    float reach=1.-smoothstep(22.,42.,length(dryPosition));
    if(reach<=0.)return base;
    const float turn=6.28318530718;
    vec2 p=(RainEye.xy+dryPosition.xz)*(turn/512.);
    vec2 warp=sin(p.yx*vec2(16,13));
    float shape=.58*sin(dot(p,vec2(29,24))+warp.x)
               +.27*sin(dot(p,vec2(69,-37))+warp.y)
               +.15*cos(dot(p,vec2(14,70)));
    float film=smoothstep(.35,.66,shape)*reach*RainEye.z*smoothstep(.86,.98,drySkyLight);
    if(film<=.001)return base;
    float grazing=1.-clamp(dot(n,-normalize(dryPosition)),0.,1.);
    float fresnel=.02+.48*grazing*grazing*grazing;
    // Two rain fronts decorrelate the highlights, with derivatives rejecting sub-pixel ripples.
    vec2 rippleUv=p*vec2(571,733)+warp.yx*1.3;
    float phase=RainEye.w*(turn/256.);
    float ripples=sin(rippleUv.x+sin(rippleUv.y)-phase*701.)*sin(rippleUv.y+phase*520.);
    float rippleContrast=1.-smoothstep(.07,.3,length(dryPosition)/32.);
    vec3 overcast=vec3(.41,.49,.55)*clamp(.28+.72*max(DrySun.y,0.),.08,1.);
    return mix(base,base*.76+overcast*fresnel*(.85+.15*ripples*rippleContrast),film);
}
#endif

vec2 drySurface(vec2 uv,out float light,out float emission) {
    light=1.; emission=0.;
    vec3 dp=dFdx(dryPosition),dq=dFdy(dryPosition);
    vec2 du=dFdx(uv),dv=dFdy(uv);
    vec2 atlas=vec2(textureSize(HistorySampler,0));
    float footprint=max(length(du*atlas),length(dv*atlas));
    float detail=(1.-smoothstep(.75,1.75,footprint))*(1.-smoothstep(14.,30.,length(dryPosition)));
    if(detail<=0.) return uv;
    vec4 m=textureLod(HistorySampler,uv,0.);
    int layer=int(round(m.b*255.));
    if(layer==0)return uv;
    if(layer<128 && (layer&64)!=0) emission=detail*DryMaterial.x;
    if(DryMaterial.y==0.)return uv;
    float det=du.x*dv.y-du.y*dv.x;
    if(abs(det)<1e-16)return uv;
    vec3 tx=normalize((dp*dv.y-dq*du.y)*sign(det)),ty=normalize((dq*du.x-dp*dv.x)*sign(det));
    vec3 n=normalize(cross(dp,dq)),eye=-normalize(dryPosition); if(dot(n,eye)<0.) n=-n;
    int margin=(layer&(layer<128?63:127))-1;
    vec2 shifted=uv;
    if(layer<128 && margin>0 && m.a<.996 && length(dryPosition)<14.) {
        // Intersect a shallow height field. The encoded margin prevents entering the neighbouring atlas sprite.
        vec2 offset=vec2(dot(eye,tx),dot(eye,ty))*(2.25*detail/max(dot(n,eye),.25));
        offset*=min(1.,float(margin)/max(.001,length(offset)));
        vec2 stride=-offset/(5.*atlas);float prev=1.-m.a;
        for(int i=1;i<=5;i++) {
            vec2 p=uv+float(i)*stride;float diff=1.-textureLod(HistorySampler,p,0.).a-float(i)*.2;
            if(diff<=0.) {shifted=p-stride*(1.-prev/max(.00001,prev-diff));break;}
            prev=diff;
        }
    } else if(layer>=128 && layer<255 && margin>0) {
        // Rustling stays within the authored outline; no moving geometry detached from its traced shadow.
        vec2 world=WindEye.xy+dryPosition.xz;
        float wave=sin(dot(world,vec2(.19634954,.09817477))+WindEye.z)+.38*sin(dot(world,vec2(-.29452431,.39269908))+WindEye.w);
        shifted+=vec2(.36,.13)*wave*detail/atlas;
    }
    m=textureLod(HistorySampler,shifted,0.);
    // Parallax must move mineral emission and albedo together, including at vein boundaries.
    int shiftedLayer=int(round(m.b*255.));
    emission=shiftedLayer<128 && (shiftedLayer&64)!=0 ? detail*DryMaterial.x : 0.;
    vec2 xy=(m.rg*255.-128.)/127.; vec3 normal=normalize(n*sqrt(max(.015,1.-dot(xy,xy)))+tx*xy.x-ty*xy.y);
    float sky=DrySun.w*drySkyLight*detail;
    light+=sky*.38*(max(0.,dot(normal,DrySun.xyz))-max(0.,dot(n,DrySun.xyz)));
    if(layer>=128) light+=sky*.17*max(0.,-dot(n,DrySun.xyz))*max(0.,dot(-eye,DrySun.xyz));
    return shifted;
}
#endif
