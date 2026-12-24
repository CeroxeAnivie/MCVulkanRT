// A page contains the foremost geometric depth along a light direction.
// Neither its lattice, its footprint nor its contents depend on screen UV.
layout(std140) uniform ShadowMotion {
    vec4 lowerPage,upperPage;  // direction.xy, fixed world lattice phase, layer
    vec4 localEye;             // eye relative to integral origin, angular fraction
    vec4 extent;               // samples/block, half size, depth span, reserved
    vec4 fieldControl;         // moon strength, feature availability, reserved, source sets
};
layout(binding=12,location=12) uniform sampler2DArray CasterDepth;
layout(binding=13,location=13) uniform sampler2DArray LocalDepth;
layout(binding=14,location=14) uniform sampler2DArray SkyFilter;
layout(binding=15,location=15) uniform sampler2DArray LocalFilter;
layout(std430,binding=2) readonly buffer ProjectedFeatures {
    uvec4 featureHeader;
    uint featureTiles[65536];
    float featureFront[];
};
layout(std430,binding=3) readonly buffer ReceiverSources { uint sources[]; };

// Project the native pixel parallelogram onto the authored surface, not
// the unrelated depth at the next pixel. Works for either face winding.
struct Surface {
    vec3 p,normal,dx,dy;
};
Surface surfaceAt(vec2 ndc,float depth,vec3 normal,ivec2 display){
    vec3 p=relativePoint(ndc,depth);
    vec2 pixel=2./vec2(display);
    vec3 dx=relativePoint(ndc+vec2(pixel.x,0.),depth)-p;
    vec3 dy=relativePoint(ndc+vec2(0.,pixel.y),depth)-p;
    float h=dot(normal,p);
    if(abs(h)>.00001){dx-=p*(dot(normal,dx)/h);dy-=p*(dot(normal,dy)/h);}
    return Surface(p,normal,dx,dy);
}
vec4 depths(vec2 uv,int layer){
    ivec2 q=ivec2(floor(uv));
    ivec2 size=textureSize(CasterDepth,0).xy;
    q=clamp(q,ivec2(0),size-2);
    // Four physical texel centres in (00,10,01,11) order.
    return (textureGather(CasterDepth,vec3((vec2(q)+1.)/vec2(size),layer)).wzxy-.5)*extent.z;
}
float interpolateSites(vec4 v,vec2 f){
    return mix(mix(v.x,v.y,f.x),mix(v.z,v.w,f.x),f.y);
}
float blockerCoverage(Surface s,vec4 page){
    vec3 l=vec3(page.xy,0.);vec3 u=vec3(page.y,-page.x,0.);
    vec3 local=s.p+localEye.xyz;
    vec2 uv=vec2(dot(local,u)+page.z,local.z)*extent.x+(extent.y-.5);
    if(any(lessThan(uv,vec2(0)))||any(greaterThan(uv,vec2(2.*extent.y-1.))))return 0.;
    float receiver=dot(local,l),cosine=dot(s.normal,l);
    vec2 slope=abs(cosine)>.0001?-vec2(dot(s.normal,u),s.normal.z)/(extent.x*cosine):vec2(0.);
    // Evaluate the receiver plane at the four native light-space sites. A
    // sloping plane must not cast on itself; a parallel neighbour still can.
    vec2 f=fract(uv);
    vec4 gap=depths(uv,int(page.w))-receiver+dot(slope,f)-vec4(0.,slope.x,slope.y,slope.x+slope.y);
    vec4 blocked=step(vec4(.001),gap);
    vec2 axisX=vec2(dot(s.dx,u),s.dx.z)*extent.x,axisY=vec2(dot(s.dy,u),s.dy.z)*extent.x;
    vec2 footprint=abs(axisX)+abs(axisY);
    // Integrate blocker heights on a fixed world lattice. Both moments
    // vanish continuously as a site leaves support, including the last one.
    float sum=0.,area=0.;
    vec4 plane=vec4(0.,slope.x,slope.y,slope.x+slope.y);
    for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++){
        vec2 offset=vec2(x,y)*1.5;
        vec2 q=uv+offset,w=fract(q);
        vec4 h=(x==0&&y==0)?gap:depths(q,int(page.w))-receiver+dot(slope,w-offset)-plane;
        vec4 hit=step(vec4(.001),h);
        float weight=1.-float(x*x+y*y)*.25;
        area+=weight*interpolateSites(hit,w);
        sum+=weight*interpolateSites(h*hit,w);
    }
    float disk=ViewRotation[3].w*extent.x*sum/max(area,.2);
    vec2 width=max(footprint*.5,vec2(disk));
    float span=max(width.x,width.y),narrow=0.;
    if(span<.5){
        vec2 w=max(vec2(.001),footprint);
        // The pixel integral of a straight boundary is an exact ramp only
        // when one projected derivative vanishes. Use the full parallelogram.
        vec2 a=vec2(lineCoverage(f.x-.5,abs(vec2(axisX.x,axisY.x))),
                    lineCoverage(f.y-.5,abs(vec2(axisX.y,axisY.y))));
        if(disk>0.){
            vec2 solar=vec2(sunDiskCoverage(f.x-.5,disk),sunDiskCoverage(f.y-.5,disk));
            a=mix(a,solar,smoothstep(.25*w,.75*w,vec2(disk)));
        }
        narrow=interpolateSites(blocked,a);
        if(span<=.35)return narrow;
    }
    // The extended footprint integrates depth tests, never scene colors. The
    // same light-space support is used at every camera sample of this point.
    vec2 weights=vec2(0.);
    vec2 radius=max(width,vec2(.5));
    for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++){
        vec2 d=vec2(x,y)*radius*.75;
        vec2 q=uv+d,cell=fract(q);
        vec4 h=depths(q,int(page.w))-receiver+dot(slope,cell-d)-vec4(0.,slope.x,slope.y,slope.x+slope.y);
        vec4 v=step(vec4(.001),h);
        float area=mix(mix(v.x,v.y,cell.x),mix(v.z,v.w,cell.x),cell.y);
        float w=1.-.25*float(x*x+y*y);
        weights+=vec2(area,1.)*w;
    }
    return mix(narrow,weights.x/weights.y,smoothstep(.35,.5,span));
}

float featureCoverage(Surface s){
    if(fieldControl.y==0.||CasterU.w<=0.||featureHeader.x==0u)return 0.;
    vec2 phase=vec2(CasterU.w-1.,CasterV.w-(CasterV.w>=2.?2.:0.));
    vec2 uv=vec2(dot(CasterU.xyz,s.p),dot(CasterV.xyz,s.p))+phase;
    ivec2 site=ivec2(floor(uv)),cell=site&255;
    int word=cell.y*8+(cell.x>>5);
    if((FeatureBits[word>>2][word&3]&(1u<<uint(cell.x&31)))==0u)return 0.;
    float distance=dot(s.p,normalize(cross(CasterU.xyz,CasterV.xyz)))+.001;
    vec2 a=vec2(dot(CasterU.xyz,s.dx),dot(CasterV.xyz,s.dx));
    vec2 b=vec2(dot(CasterU.xyz,s.dy),dot(CasterV.xyz,s.dy));
    float shadow=0.;
    for(int i=0;i<int(featureHeader.z);i++){
        int base=int(featureHeader.y)*256+i*16;
        float front=featureFront[base+3];
        if(front<=distance)continue;
        vec2 local=uv-vec2(featureFront[base],featureFront[base+1]);
        float area=1.;
        for(int j=base+4;j<base+16;j+=4){
            vec2 normal=vec2(featureFront[j],featureFront[j+1]);
            if(normal==vec2(0.))continue;
            float radius=featureFront[j+2],offset=abs(dot(local,normal));
            vec2 width=abs(vec2(dot(normal,a),dot(normal,b)));
            area=min(area,lineCoverage(radius-offset,width)-lineCoverage(-radius-offset,width));
        }
        shadow=max(shadow,area);
    }
    int slot=cell.y*256+cell.x;
    uint entry=featureTiles[slot];
    uint key=(uint(site.y&1023)<<22)|(uint(site.x&1023)<<12);
    for(uint i=0u;entry!=0u&&(entry&~4095u)!=key;i++){
        if(i>=featureHeader.y)return shadow;
        slot=(slot+1)&65535;entry=featureTiles[slot];
    }
    if(entry==0u)return shadow;
    ivec2 offset=ivec2(fract(uv)*16.);
    int address=int((entry&4095u)-1u)*256+offset.y*16+offset.x;
    float front=featureFront[address];
    if(front<=distance)return shadow;
    if((floatBitsToUint(front)&1u)==0u)return 1.;
    uint packed=floatBitsToUint(featureFront[featureHeader.w+uint(address>>2)]);
    return shadow+(1.-shadow)*float((packed>>uint(8*(address&3)))&255u)/255.;
}

vec3 lightTexel(ivec2 p){
    int i=min(15,p.x)+16*min(15,p.y);
    uint rgba=LightResponse[i>>2][i&3];
    return vec3(uvec3(rgba,rgba>>8u,rgba>>16u)&255u);
}
vec3 lightAtSky(int block,float sky){
    ivec2 p=ivec2(block,int(sky));
    return mix(lightTexel(p),lightTexel(p+ivec2(0,1)),fract(sky));
}
vec3 lightmap(float block,float sky){
    return mix(lightAtSky(int(block),sky),lightAtSky(int(block)+1,sky),fract(block));
}
vec3 sourceVector(uint k){return uintBitsToFloat(uvec3(sources[k],sources[k+1],sources[k+2]));}
// Compare reciprocal depth against the receiver plane at the actual texel
// centres of a point light. Negative X,Y,Z occupy the upper atlas row.
vec3 faceAperture(vec3 radial,vec3 normal,int layer,int axis){
    vec3 v=axis==0?radial.yzx:axis==1?radial.zxy:radial;
    vec3 n=axis==0?normal.yzx:axis==1?normal.zxy:normal;
    int size=textureSize(LocalDepth,0).x/3;
    ivec2 origin=ivec2(axis,v.z<0.?1:0)*size;
    vec2 uv=clamp((v.xy/abs(v.z)*.5+.5)*size-.5,vec2(0.),vec2(size-1.));
    ivec2 p=min(ivec2(uv),ivec2(size-2));
    vec2 f=uv-vec2(p);
    vec4 d=textureGather(LocalDepth,vec3((vec2(origin+p)+1.)/vec2(textureSize(LocalDepth,0).xy),layer)).wzxy;
    vec2 slope=n.xy*(.25/(size*dot(n,v)));
    vec4 receiver=.125/abs(v.z)-dot(slope,f)+vec4(0.,slope.x,slope.y,slope.x+slope.y);
    vec4 blocked=step(max(vec4(.125/24.),receiver)+.000016,d);
    vec3 colour=extent.w==0.?vec3(1.):textureLod(LocalFilter,vec3((vec2(origin)+uv+.5)/vec2(textureSize(LocalDepth,0).xy),layer),0.).rgb;
    return colour*(1.-interpolateSites(blocked,f));
}
vec3 aperture(vec3 radial,Surface s,int layer){
    vec3 a=abs(radial);
    int axis=a.x>=a.y&&a.x>=a.z?0:a.y>=a.z?1:2;
    float scale=a[axis];
    vec3 result=faceAperture(radial,s.normal,layer,axis);
    // A cube edge bisects two faces. Integrate the native receiver's
    // projected parallelogram there, including the half-texel border on
    // both sides. At corners, normalize all three incident face weights.
    float total=1.;
    for(int j=1;j<=2;j++){
        int k=(axis+j)%3;
        float gap=scale-a[k];
        vec2 spread=abs(sign(radial[axis])*vec2(s.dx[axis],s.dy[axis])-sign(radial[k])*vec2(s.dx[k],s.dy[k]));
        float radius=scale/float(textureSize(LocalDepth,0).x/3);
        if(gap>=max(.5*(spread.x+spread.y),radius)||a[k]<1.e-6)continue;
        float fraction=max(lineCoverage(-gap,spread),.5-.5*gap/radius);
        float weight=fraction/max(1.-fraction,.5);
        result+=weight*faceAperture(radial,s.normal,layer,k);total+=weight;
    }
    return result/total;
}
vec3 availableLight(Surface s,float baked){
    vec3 local=s.p+ViewRotation[3].xyz;
    ivec3 origin=ivec3(ViewRotation[0].w,ViewRotation[1].w,ViewRotation[2].w);
    ivec3 cell=((origin+ivec3(floor(local)))>>3)&1023;
    uint key=uint(cell.x|(cell.y<<10)|(cell.z<<20));
    uint mask=sources[0],hash=key*0x9e3779b9u,slot=(hash^(hash>>16))&mask;
    uint offset=4+slot*3;
    for(uint probes=0u;sources[offset+2]!=0 && sources[offset]!=key;probes++){
        if(probes>=mask)return vec3(baked);
        slot=(slot+1)&mask;offset=4+slot*3;
    }
    uint first=sources[offset+1],count=sources[offset+2];
    vec3 maximum=vec3(0.);bool covered=false;
    for(uint i=0u;i<count;i++){
        uint k=sources[first+i],flags=sources[k+11];
        vec3 delta=sourceVector(k)-vec3(origin & ivec3(8191))-local;
        delta-=8192.*round(delta/8192.);
        vec3 halfSize=sourceVector(k+4),gap=max(abs(delta)-halfSize,vec3(0.));
        float range=uintBitsToFloat(sources[k+3]);
        float rest=range-dot(gap,vec3(1.));
        if(rest<=0.)continue;
        bool moving=(flags&65536u)!=0u;
        vec3 upper=sourceVector(k+8)*(15.*uintBitsToFloat(sources[k+7])*rest/range);
        int layer=int(flags&65535u)-1;
        if(layer<0)continue;
        covered=covered||!moving;
        if(all(lessThanEqual(upper,maximum)))continue;
        bool contact=(flags&131072u)!=0u?length(delta)<=halfSize.x+(moving?.005:-.010625):all(lessThanEqual(gap,vec3(.00015)));
        if(!contact&&dot(delta,s.normal)<=.0001*length(delta))continue;
        vec3 visibility=contact?vec3(1.):aperture(-delta,s,layer);
        maximum=max(maximum,upper*visibility);
    }
    return clamp(maximum,vec3(covered?0.:baked),vec3(15.));
}
vec3 skyFilter(vec3 p,vec4 page){
    vec2 pos=vec2(dot(p.xy,vec2(page.y,-page.x))+page.z,p.z)*extent.x+extent.y;
    return textureLod(SkyFilter,vec3(pos/(2.*extent.y),page.w),0.).rgb;
}
vec3 worldDirect(Surface s,vec2 light){
    // Host visibility starts at one. There is no directional subtraction on
    // a back face, even when the block itself is present in the depth field.
    float strength=dot(s.normal,ReceiverSun.xyz)>0.?max(ReceiverSun.w,fieldControl.x):0.;
    float shadow=0.,a0=0.,a1=0.,features=0.;
    if(strength>0.&&light.y>0.){
        a0=blockerCoverage(s,lowerPage);a1=blockerCoverage(s,upperPage);
        shadow=mix(a0,a1,localEye.w);
        features=featureCoverage(s);shadow+=features*(1.-shadow);
    }
    vec3 base=lightmap(light.x,light.y);
    float shaded=light.y*(1.-strength*(1.-light.x/15.));
    vec3 replacement=fieldControl.w>0.?availableLight(s,light.x):vec3(light.x);
    vec3 occluded=vec3(shadow);
    if(extent.w>0.&&strength>0.&&light.y>0.&&shadow<1.){
        vec3 p=s.p+localEye.xyz;
        occluded=1.-(1.-features)*mix((1.-a0)*skyFilter(p,lowerPage),(1.-a1)*skyFilter(p,upperPage),localEye.w);
    }
    if(fieldControl.x>0.)occluded*=vec3(.8,.9,1.);
    vec3 levels=mix(vec3(light.y),vec3(shaded),occluded),lit;
    for(int i=0;i<3;i++)lit[i]=lightmap(replacement[i],levels[i])[i];
    PATH(40)
#if RECEIVER_TRACE
    traceAnchor=vec4(1.-shadow,light,strength);
    traceRing=vec4(a0,a1,features,localEye.w);
#if RECEIVER_TRACE == 5
    if(ProbePlane==13.)traceAnchor=vec4(s.normal,shadow);
    if(ProbePlane==14.)traceAnchor=vec4(lit,shaded);
    if(ProbePlane==15.)traceAnchor=vec4(base,light.y);
    if(ProbePlane==16.)traceAnchor=vec4(s.p,levels.r);
    if(ProbePlane==17.)traceAnchor=vec4(replacement,shaded);
#endif
#endif
    return mix(vec3(1.),lit/max(base,vec3(1.e-6)),greaterThan(base,vec3(0.)));
}
