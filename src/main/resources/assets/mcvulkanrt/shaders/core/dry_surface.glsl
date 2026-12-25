#ifdef DRY_RELIEF
uniform sampler2D HistorySampler;
layout(std140) uniform DrySurfaceFrame {
    vec4 DrySun;  // direction to the sun, clear-weather daylight
    vec4 WindEye; // world-periodic horizontal eye, two independent wind phases
    vec4 RainEye; // world-periodic horizontal eye, precipitation amount and age
    vec4 DryMaterial; // mineral glow enabled, atmospheric relief enabled
    vec4 NightSky;
    vec4 LabFrame;
};
#moj_import <mcvulkanrt:lab_material.glsl>
#ifndef ALPHA_CUTOUT
struct RainTile { ivec4 location; uvec4 heights[32]; };
layout(std140) uniform RainColumns { RainTile rainTiles[25]; };
bool receivesRain(){
    vec3 relative=dryPosition-CameraOffset;
    ivec3 block=CameraBlockPos+ivec3(floor(relative-vec3(0,.002,0)));
    ivec2 chunk=block.xz>>4;
    ivec2 slot=chunk-5*ivec2(floor(vec2(chunk)/5.));
    int tile=slot.y*5+slot.x;
    ivec4 loc=rainTiles[tile].location;
    if(loc.z==0 || any(notEqual(loc.xy,chunk)))return false;
    int column=(block.z&15)*16+(block.x&15);
    uint pair=rainTiles[tile].heights[column>>3][(column>>1)&3];
    int height=int((pair>>uint((column&1)*16))&65535u)-32768;
    return block.y>=height;
}
vec3 rainFilm(vec3 base) {
    if(RainEye.z<=.01)return base;
    vec3 n=cross(dFdx(dryPosition),dFdy(dryPosition));
    float area=length(n);
    if(area<1.e-9)return base;
    // The derivative winding follows framebuffer orientation. Use the visible face's normal.
    n*=(dot(n,dryPosition)>0.?-1.:1.)/area;
    if(n.y<.93)return base;
    float reach=1.-smoothstep(24.,32.,length(dryPosition));
    if(reach<=0. || !receivesRain())return base;
    const float turn=6.28318530718;
    vec2 p=(RainEye.xy+dryPosition.xz)*(turn/512.);
    vec2 warp=sin(p.yx*vec2(16,13));
    float shape=.58*sin(dot(p,vec2(29,24))+warp.x)
               +.27*sin(dot(p,vec2(69,-37))+warp.y)
               +.15*cos(dot(p,vec2(14,70)));
    float puddle=smoothstep(.24,.68,shape);
    float film=mix(.60,1.,puddle)*reach*RainEye.z*(1.-.8*labPorosity);
    if(film<=.001)return base;
    float grazing=1.-clamp(dot(n,-normalize(dryPosition)),0.,1.);
    float fresnel=.02+.48*grazing*grazing*grazing;
    // Two rain fronts decorrelate the highlights, with derivatives rejecting sub-pixel ripples.
    vec2 rippleUv=p*vec2(571,733)+warp.yx*1.3;
    float phase=RainEye.w*(turn/256.);
    float ripples=sin(rippleUv.x+sin(rippleUv.y)-phase*701.)*sin(rippleUv.y+phase*520.);
    float rippleContrast=1.-smoothstep(.07,.3,length(dryPosition)/32.);
    vec3 overcast=vec3(.41,.49,.55)*(.43+.57*max(DrySun.y,0.));
    return mix(base,base*(.72-.10*puddle)+overcast*fresnel*(.85+.15*ripples*rippleContrast),film);
}
#endif

// Frozen surfaces retain their body response at distance. Only the texture-scale normal fades.
// This modulates the installed albedo, so the normal lighting/RT visibility still gates the result.
vec3 frozenResponse(int layer,vec3 n,vec3 eye) {
    float sun=max(0.,dot(n,DrySun.xyz));
    float sky=DrySun.w*drySkyLight*drySkyLight;
    if(layer<=252) {
        float wrap=clamp((dot(n,DrySun.xyz)+.55)/1.55,0.,1.)-sun;
        float powder=layer==252?1.:0.;
        // Keep texture headroom on the top of a sunlit drift; vertical and sheltered faces
        // keep the broad return from the snow body rather than acquiring an icy highlight.
        return vec3(1.)+sky*(wrap*(.24+.11*powder)*vec3(.69,.87,1.)
                    - max(0.,n.y)*vec3(.12,.15,.17) - (1.-sun)*vec3(.035,.022,.008));
    }
    bool blue=layer==254;
    float g=1.-clamp(dot(n,eye),0.,1.);
    float grazing=g*g*g;
    // A deeper path through the frozen body loses more red/green. At shallow viewing angles
    // the broad sky reflection returns part of that energy; native RT supplies resolved highlights.
    vec3 loss=blue?vec3(.20,.18,.046):vec3(.22,.21,.101);
    float body=(1.-.30*grazing)*(.83-.69*sky*sun);
    float skyReflection=sky*grazing*max(reflect(-eye,n).y,0.);
    float side=1.-abs(n.y);
    // A diffuse side return survives in thick ice. Compress the directly lit cap, not all
    // of the blue body colour; the native specular reflection is kept separate.
    // Light scattered back towards a side face is not limited to direct sun. Scale the
    // underlying incident light (including block lights); never add an emissive colour.
    // The albedo already contains the blue of the ice. A second blue daylight boost
    // clips its brightest channel and erases the cracks even at normal incidence.
    vec3 sideReturn=side*mix(vec3(.20,.17,.035),vec3(.30,.265,.075),sky);
    vec3 bulk=vec3(1.)-body*loss;
    bulk.b*=1.-.11*sky;
    return bulk+sideReturn-sky*max(0.,n.y)*vec3(.09,.11,.13)+skyReflection*vec3(.065,.083,.094);
}

// Replace the diffuse daylight already present in the raster, rather than adding a white
// sheen on top. The coarse traced specular term is composited downstream and stays visible.
vec3 conductorResponse(int layer,vec3 n,vec3 eye){
    float metal=layer==247?.94:layer==248?.88:layer==249?.58:.12;
    vec3 r=reflect(-eye,n);
    float patina=1.-metal;
    float upper=smoothstep(-.19-patina*.40,.22+patina*.46,r.y);
    float daylight=drySkyLight*DrySun.w;
    float lobe=max(0.,dot(r,DrySun.xyz));float s2=lobe*lobe,s4=s2*s2,s8=s4*s4,s16=s8*s8;
    float glint=mix(s16*s16,s8,patina);
    float horizon=1.-smoothstep(.04,.57+patina*.23,abs(r.y));
    vec3 zenith=mix(vec3(.58,.59,.61),NightSky.yzw,.31);
    // A clear receiver sees a dark lower hemisphere, a wide horizon and a coloured upper
    // hemisphere. The two ends must actually differ for moving across a smooth face to read as metal.
    vec3 sky=mix(vec3(.62,.59,.55),zenith*.94,upper)+horizon*vec3(.29,.28,.26);
    vec3 reflectance=mix(vec3(.39),sky,daylight)+vec3(.98,.91,.79)*glint*daylight*max(0.,dot(n,DrySun.xyz));
    return mix(vec3(1.),reflectance,metal);
}

// Use the base texture only for body colour. A dielectric coating reflects the light colour;
// adding that return separately keeps green glaze glossy without making green wool glossy too.
vec3 substrateResponse(int layer,vec3 n,vec3 eye,float relief,float cavity,out float coat){
    float sun=clamp(dot(n,DrySun.xyz),0.,1.);
    float sky=DrySun.w*drySkyLight*drySkyLight;
    float side=1.-abs(n.y);
    float edge=1.-clamp(dot(eye,n),0.,1.);float edge2=edge*edge;
    float tooth=layer==231 || layer==233?.30:layer==234?.16:layer==235?.24:.09;
    // Daylight bounced onto a vertical receiver must not be removed along with its direct sun.
    float body=1.+tooth*cavity+(.64*relief+(layer==241?0.:.095)*side)*sky;
    coat=0.;
    if(layer==234){ // diffuse fibre and grazing nap, never a hard sun spot
        body+=sky*(.11*edge2-.025)*(1.-.45*sun);
    }else if(layer==233 || layer==231){
        body-=sky*(1.-sun)*(layer==233?.057:.037);
    }else if(layer==240){
        body+=sky*.15*max(-dot(n,DrySun.xyz),0.);
    }else{
        float finish=layer==237?.82:layer==241 || layer==243?.72:layer==242?.58:layer==238?.48:layer==232?.34:layer==235?.17:layer==236?.1:layer==239?.07:.045;
        vec3 r=reflect(-eye,n);float c=max(dot(r,DrySun.xyz),0.);
        float c2=c*c,c4=c2*c2,c8=c4*c4,c16=c8*c8;
        float spec=mix(c8,c16*c16,finish);
        float skySeen=smoothstep(-.22,.35,r.y);
        coat=sky*finish*(spec*sun*.46+(.015+.16*edge2*edge2)*skySeen);
        // Thick clear crystals return a neutral surface component over their coloured
        // body; do not turn the entire sun-facing cap into a second specular highlight.
        if(layer==241){coat+=sky*.095*side;body*=1.-sky*.13*max(n.y,0.);}
        // Only the specular share is diverted out of the diffuse lobe. A polished dielectric
        // remains bright away from its highlight, unlike a conductor.
        body*=1.-finish*(.026+.025*edge2);
    }
    return vec3(body);
}

vec2 drySurface(vec2 uv,out vec3 light,out float emission,out float coat,out float phosphor) {
    light=vec3(1.); emission=0.;coat=0.;phosphor=0.;
    vec3 dp=dFdx(dryPosition),dq=dFdy(dryPosition);
    vec2 du=dFdx(uv),dv=dFdy(uv);
    if(LabFrame.x>0.){
        ivec4 page=labPage(uv);
        if(page.z!=0)return labSurface(uv,page,dp,dq,du,dv,light);
    }
    #ifdef LAB_TRANSLUCENT
    return uv;
    #endif
    vec2 atlas=vec2(textureSize(HistorySampler,0));
    float footprint=max(length(du*atlas),length(dv*atlas));
    float detail=(1.-smoothstep(.75,1.75,footprint))*(1.-smoothstep(14.,30.,length(dryPosition)));
    if(detail<=0. && DryMaterial.x==0. && DryMaterial.y==0.) return uv;
    vec4 m=textureLod(HistorySampler,uv,0.);
    int layer=int(round(m.b*255.));
    if(layer==64) { phosphor=m.a*DryMaterial.y; emission=DryMaterial.x*DryMaterial.w*(1.-.72*phosphor); return uv; }
    if(layer==0 || layer==255)return uv; // 255 is a vertex wind weight, not a material.
    if(layer>=230 && layer<=254) {
        if(layer==243)emission=(1.-smoothstep(.70,1.55,footprint))*DryMaterial.x*DryMaterial.z;
        if(DryMaterial.y==0.)return uv;
        vec3 area=cross(dp,dq),eye=-normalize(dryPosition);
        float area2=dot(area,area);
        if(area2<1e-18)return uv;
        vec3 n=area*inversesqrt(area2);
        if(dot(n,eye)<0.)n=-n;
        float flatSun=max(0.,dot(n,DrySun.xyz));
        float resolved=1.-smoothstep(.4,1.3,footprint);
        float det=du.x*dv.y-du.y*dv.x;
        bool carved=layer==231 || layer==235 || layer==243;
        int packedHeight=int(round(m.a*255.));
        if(resolved>0. && abs(det)>1e-16) {
            vec3 tx=normalize(dp*dv.y-dq*du.y),ty=normalize(dq*du.x-dp*dv.x);
            if(carved && packedHeight>=16 && length(dryPosition)<14.){
                // The shallow local relief needs only one offset lookup. Cap by the sprite's
                // baked border clearance and fetch the vein mask at the displaced albedo UV.
                vec2 drift=-sign(det)*vec2(dot(eye,tx),dot(eye,ty))/max(dot(n,eye),.25);
                drift*=resolved*(.45-.026*float(packedHeight&15))*(1.-smoothstep(10.,14.,length(dryPosition)));
                uv+=drift*min(1.,float(packedHeight>>4)/max(.001,length(drift)))/atlas;
                m=textureLod(HistorySampler,uv,0.);layer=int(round(m.b*255.));packedHeight=int(round(m.a*255.));
                emission=layer==243?(1.-smoothstep(.70,1.55,footprint))*DryMaterial.x*DryMaterial.z:0.;
            }
            vec2 slope=(m.rg*255.-128.)/127.;
            n=normalize(n+resolved*sign(det)*(tx*slope.x-ty*slope.y));
        }
        float cavity=(carved?(float(packedHeight&15)-8.)/8.:(m.a*255.-128.)/127.)*resolved;
        if(layer<247)light=substrateResponse(layer,n,eye,max(0.,dot(n,DrySun.xyz))-flatSun,cavity,coat);
        else if(layer<=250)light=conductorResponse(layer,n,eye)*(1.+.18*cavity);
        else light=frozenResponse(layer,n,eye);
        return uv;
    }
    // Subpixel veins fade by projected texel size, not by world distance. Whole-sprite
    // sources above use mip-filtered albedo and do not need that fade.
    float vein=(1.-smoothstep(.70,1.55,footprint))*DryMaterial.x*DryMaterial.z;
    if(layer<128 && (layer&64)!=0) emission=vein;
    if(detail<=0. || DryMaterial.y==0.)return uv;
    float det=du.x*dv.y-du.y*dv.x;
    if(abs(det)<1e-16)return uv;
    vec3 tx=normalize((dp*dv.y-dq*du.y)*sign(det)),ty=normalize((dq*du.x-dp*dv.x)*sign(det));
    vec3 n=normalize(cross(dp,dq)),eye=-normalize(dryPosition); if(dot(n,eye)<0.) n=-n;
    int margin=(layer&(layer<128?63:127))-1;
    vec2 shifted=uv;
    vec2 flutter=vec2(0.);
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
    } else if(layer>=128 && layer<255) {
        // A crown is a rigid cutout hull with moving microfacets. Transport
        // the wind through the tangent frame, not through the atlas: scrolling
        // across a texel boundary would replace both pigment and visibility.
        vec2 world=WindEye.xy+dryPosition.xz;
        vec2 wave=sin(vec2(dot(world,vec2(.19634954,.09817477)),dot(world,vec2(-.29452431,.39269908)))+WindEye.zw);
        flutter=vec2(.18*wave.x+.07*wave.y,.065*wave.x-.09*wave.y);
    }
    if(any(notEqual(shifted,uv)))m=textureLod(HistorySampler,shifted,0.);
    // Parallax must move mineral emission and albedo together, including at vein boundaries.
    int shiftedLayer=int(round(m.b*255.));
    emission=shiftedLayer<128 && (shiftedLayer&64)!=0 ? vein : 0.;
    vec2 xy=(m.rg*255.-128.)/127.;
    vec3 normal=normalize(n*sqrt(max(.015,1.-dot(xy,xy)))+tx*(xy.x+flutter.x)-ty*(xy.y+flutter.y));
    float sky=DrySun.w*drySkyLight*detail;
    light+=sky*.38*(max(0.,dot(normal,DrySun.xyz))-max(0.,dot(n,DrySun.xyz)));
    if(layer>=128) light+=sky*.17*max(0.,-dot(n,DrySun.xyz))*max(0.,dot(-eye,DrySun.xyz));
    return shifted;
}
#endif
