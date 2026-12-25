uniform sampler2D LabPageSampler;
uniform sampler2D LabBoundsSampler;
uniform sampler2D LabNormalSampler;
uniform sampler2D LabSpecSampler;
in vec3 dryPosition;
in float drySkyLight;
float labEmission=0.,labPorosity=0.;
bool labDisplaced=false,labMappedNormal=false;
vec3 labReflection=vec3(0.);
#ifdef GRASS_DIAGNOSTIC
vec4 pbrLod=vec4(-1.),pbrUv=vec4(-1.),pbrHit=vec4(-1.),pbrNormal=vec4(0.);
#endif

ivec4 labPage(vec2 uv){return ivec4(round(textureLod(LabPageSampler,uv,0.)*65535.));}
vec3 labF0(int code){
    if(code<230)return vec3(float(code)/255.);
    if(code==230)return vec3(.56,.57,.58);
    if(code==231)return vec3(1.,.71,.29);
    if(code==232)return vec3(.913,.922,.924);
    if(code==233)return vec3(.55,.556,.554);
    if(code==234)return vec3(.955,.638,.538);
    if(code==235)return vec3(.632,.626,.641);
    if(code==236)return vec3(.673,.637,.585);
    if(code==237)return vec3(.972,.96,.915);
    return vec3(1.);
}
// Continuous opaque faces repeat at the sprite boundary. Stop only for silhouettes
// or models: clamping a repeating floor to the last texel creates a flat strip.
// Keep even the bilinear footprint inside this sprite, never wrap the atlas itself.
vec2 labTile(vec2 p,vec4 bounds){
    #if !defined(LAB_MODEL) && !defined(ALPHA_CUTOUT)
    vec2 origin=bounds.xy-.5;
    p=origin+mod(p-origin,bounds.zw-bounds.xy+1.);
    #endif
    return p;
}
vec4 labNormalTap(vec2 p,vec4 bounds,vec2 invSize){
    vec2 centre=clamp(p,bounds.xy,bounds.zw);
    vec4 value=textureLod(LabNormalSampler,centre*invSize,0.);
    #if !defined(LAB_MODEL) && !defined(ALPHA_CUTOUT)
    // Only a footprint straddling the wrap requires the texel from the far edge.
    // Without this half-texel interpolation a height jump has no continuous root,
    // so successive ray refinements can alternate between opposite sides of a seam.
    vec2 weight=abs(p-centre);
    if(any(greaterThan(weight,vec2(0.)))){
        vec2 opposite=mix(bounds.xy,bounds.zw,lessThan(p,bounds.xy));
        if(weight.x>0.)value=mix(value,textureLod(LabNormalSampler,vec2(opposite.x,centre.y)*invSize,0.),weight.x);
        if(weight.y>0.){
            vec4 other=textureLod(LabNormalSampler,vec2(centre.x,opposite.y)*invSize,0.);
            if(weight.x>0.)other=mix(other,textureLod(LabNormalSampler,opposite*invSize,0.),weight.x);
            value=mix(value,other,weight.y);
        }
    }
    #endif
    return value;
}
float labDepth(vec2 p,vec4 bounds,vec2 invSize){
    return 1.-labNormalTap(labTile(p,bounds),bounds,invSize).a;
}
float labTrace(vec2 p,vec2 travel,float maxDepth,float start,vec4 bounds,vec2 invSize){
    float span=max(abs(travel.x),abs(travel.y))*maxDepth;
    if(span<.125)return start;
    float limit=maxDepth;
    #if defined(LAB_MODEL) || defined(ALPHA_CUTOUT)
    vec2 edge=mix(bounds.xy,bounds.zw,greaterThanEqual(travel,vec2(0.)));
    vec2 reach=mix(abs(edge-p)/max(abs(travel),vec2(1.e-7)),vec2(1.),lessThan(abs(travel),vec2(1.e-7)));
    limit=min(maxDepth,min(reach.x,reach.y));
    #endif
    float count=clamp(ceil(span*1.35),5.,64.);
    float lo=0.,hi=0.,above=start,below=0.;
    for(int i=1;i<=64;i++){
        hi=min(limit,maxDepth*(float(i)/count));
        below=labDepth(p+travel*hi,bounds,invSize)-hi;
        if(below<=0.||hi>=limit)break;
        lo=hi;above=below;
    }
    if(below>0.)return limit;
    for(int j=0;j<4;j++){
        float mid=.5*(lo+hi);
        float gap=labDepth(p+travel*mid,bounds,invSize)-mid;
        if(gap>0.){lo=mid;above=gap;}else{hi=mid;below=gap;}
    }
    return mix(lo,hi,above/max(above-below,1.e-7));
}
float labShadow(vec2 p,vec2 towardSun,float depth,vec4 bounds,vec2 invSize){
    float count=clamp(ceil(length(towardSun)*depth),3.,16.);
    float blocked=0.;
    for(int i=1;i<=16;i++){
        if(float(i)>count)break;
        float rise=depth*float(i)/(count+1.);
        vec2 tap=p+towardSun*rise;
        #if defined(LAB_MODEL) || defined(ALPHA_CUTOUT)
        if(any(lessThan(tap,bounds.xy))||any(greaterThan(tap,bounds.zw)))break;
        #endif
        float obstacle=depth-rise-labDepth(tap,bounds,invSize);
        blocked=max(blocked,smoothstep(.005,.018+.08*rise,obstacle));
        if(blocked>.995)break;
    }
    return blocked;
}
vec2 labSurface(vec2 uv,ivec4 page,vec3 dp,vec3 dq,vec2 du,vec2 dv,out vec3 light){
    vec2 atlas=vec2(textureSize(Sampler0,0));
    ivec2 offset=(page.xy<<16)>>16;
    ivec2 pixel=clamp(ivec2(uv*atlas),ivec2(0),ivec2(atlas)-1)+offset;
    bool hasN=(page.z&1)!=0,hasS=(page.z&2)!=0;
    labMappedNormal=hasN;
    float footprint=max(length(du*atlas),length(dv*atlas));
    int mip=min(textureQueryLevels(LabNormalSampler)-1,int(log2(max(1.,footprint))+.5));
    #ifdef GRASS_DIAGNOSTIC
    pbrLod=vec4(page.w|(((page.z>>2)&63)<<16),page.z,footprint,mip);
    pbrUv=vec4(uv*atlas+vec2(offset),uv*atlas+vec2(offset));
    #endif
    vec4 m=hasN?texelFetch(LabNormalSampler,pixel>>mip,mip):vec4(.5,.5,1.,1.);
    vec3 area=cross(dp,dq),eye=-normalize(dryPosition);
    float det=du.x*dv.y-du.y*dv.x;
    vec3 n=area*inversesqrt(max(dot(area,area),1.e-24));if(dot(n,eye)<0.)n=-n;
    float detail=1.-smoothstep(3.,12.,footprint);
    float sky=clamp(DrySun.w*drySkyLight,0.,1.);
    float shade=0.,cavity=0.;
    vec3 normal=n;
    if(hasN&&abs(det)>1.e-18&&dot(area,area)>1.e-24&&detail>0.){
        vec3 tu=(dp*dv.y-dq*du.y)/(det*atlas.x);
        vec3 tv=(dq*du.x-dp*dv.x)/(det*atlas.y);
        vec3 tx=normalize(tu),ty=normalize(cross(n,tx))*sign(dot(cross(n,tx),tv));
        float fade=(1.-smoothstep(12.,24.,length(dryPosition)))*(1.-smoothstep(1.5,5.,footprint));
        if(page.z>=256&&fade>0.){
            int tag=page.w|(((page.z>>2)&63)<<16),stride=textureSize(LabBoundsSampler,0).x;
            vec4 tile=round(texelFetch(LabBoundsSampler,ivec2(tag%stride,tag/stride),0)*65535.);
            vec4 bounds=vec4(tile.xy+.5,tile.xy+tile.zw-.5);
            vec2 invSize=1./vec2(textureSize(LabNormalSampler,0));
            vec2 p=uv*atlas+vec2(offset);
            float start=labDepth(p,bounds,invSize);
            #ifdef GRASS_DIAGNOSTIC
            pbrHit.xy=vec2(start,0.);
            #endif
            if(start>0.){
                // World-space depth is a fraction of the mapped side, not a fixed texel
                // count. The dual basis also handles mirroring, non-square and sheared UVs.
                float slab=.20*min(1.,min(length(tu)*tile.z,length(tv)*tile.w))*fade;
                vec3 u=cross(tv,n),v=cross(n,tu);
                float scale=slab/dot(tu,u);
                vec2 travel=-vec2(dot(eye,u),dot(eye,v))*scale/max(.13,dot(n,eye));
                float depth=labTrace(p,travel,float(page.z>>8)/255.,start,bounds,invSize);
                vec2 hit=labTile(p+travel*depth,bounds);
                p=clamp(hit,bounds.xy,bounds.zw);
                #ifdef GRASS_DIAGNOSTIC
                pbrHit.y=depth;pbrUv.zw=p;
                #endif
                labDisplaced=true;
                uv=(p-vec2(offset))/atlas;
                pixel=ivec2(p);
                vec4 resolved=labNormalTap(hit,bounds,invSize);
                m=mip==0?resolved:mix(texelFetch(LabNormalSampler,pixel>>mip,mip),resolved,1.-smoothstep(1.,2.,footprint));
                float cosine=dot(n,DrySun.xyz);
                if(depth>.006&&sky>.005&&cosine>.01){
                    vec2 sun=vec2(dot(DrySun.xyz,u),dot(DrySun.xyz,v))*scale/max(.08,cosine);
                    shade=labShadow(hit,sun,depth,bounds,invSize)*fade;
                }
                // Local horizon contrast, not an offset based on albedo or global depth.
                if(depth>.008){
                    vec2 radius=max(tile.zw*.015625,vec2(1.));
                    float rim=labDepth(p+vec2(radius.x,0.),bounds,invSize)+labDepth(p-vec2(radius.x,0.),bounds,invSize)
                             +labDepth(p+vec2(0.,radius.y),bounds,invSize)+labDepth(p-vec2(0.,radius.y),bounds,invSize);
                    cavity=fade*clamp((depth-rim*.25)*4.,0.,.48);
                }
            }
        }
        vec2 xy=m.rg*2.-1.;
        normal=normalize(mix(n,normalize(tx*xy.x-ty*xy.y+n*sqrt(max(0.,1.-dot(xy,xy)))),detail));
    }
    float ndl=dot(normal,DrySun.xyz);
    #ifdef GRASS_DIAGNOSTIC
    pbrHit.zw=vec2(shade,cavity);pbrNormal=vec4(normal,m.b);
    #endif
    float diffuse=(.32+.68*max(ndl,0.))/(.32+.68*max(0.,dot(n,DrySun.xyz)));
    light=vec3(mix(1.,diffuse*(1.-.72*shade),sky)*sqrt(m.b)*(1.-cavity));
    if(hasS){
        vec4 s=texelFetch(LabSpecSampler,pixel>>mip,mip);
        ivec3 code=ivec3(round(s.gba*255.));
        labEmission=code.z==255?0.:float(code.z)/254.;
        labPorosity=code.y<=64?float(code.y)/64.:0.;
        float scatter=max(0.,float(code.y-65)/190.);
        float wrap=max(0.,(ndl+.5)/1.5)-max(0.,ndl);
        float transmission=pow(max(0.,dot(eye,-DrySun.xyz)),4.)*max(-ndl,0.);
        light=mix(light,vec3(sqrt(m.b)*(1.-.25*cavity)),.38*scatter);
        light+=sky*scatter*(.52*wrap+.32*max(-ndl,0.)+.55*transmission);
        float grazing=1.-clamp(dot(normal,eye),0.,1.);
        vec3 f=mix(labF0(code.x),vec3(1.),pow(grazing,5.));
        float skyReturn=sky*(.13+.4*smoothstep(-.3,.55,reflect(-eye,normal).y))*s.r*s.r*(1.-cavity)*(1.-.65*shade);
        if(code.x>=238)light*=.42+skyReturn;
        else {light*=code.x>=230?.35:1.-.22*f.r;labReflection=f*skyReturn;}
    }
    return uv;
}
