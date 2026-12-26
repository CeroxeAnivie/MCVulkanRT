// Coordinates are raster NDC (reverse Z) and top-down native cell indices.
// The opaque draw and the fractional draw describe the same current frame.
struct SurfaceDescriptor {
    vec3 visible;
    vec3 rest;
    vec4 packet;
    vec4 material;
    float coverage;
};
vec2 gridPosition(vec2 ndc,ivec2 grid){return (ndc*vec2(.5,-.5)+.5)*vec2(grid)-.5;}
bool inside(ivec2 p,ivec2 extent){return all(greaterThanEqual(p,ivec2(0)))&&all(lessThan(p,extent));}
bool finite4(vec4 v){return !any(isnan(v))&&!any(isinf(v));}
bool validPoint(vec3 p){
    return p.z>0. && p.z<=1. && all(lessThan(abs(p.xy),vec2(1.)));
}
#if OPTICAL_DIFFUSE || defined(RASTER_FILL)
#ifdef RASTER_FILL
// Both samples are from the same deformed raster, not a separate RT grid.
vec3 translateReceiver(vec3 p,vec2 displacement){return p;}
#else
vec3 translateReceiver(vec3 p,vec2 displacement){
    if(all(equal(displacement,vec2(0.))))return p;
    vec4 clip=vec4(p,1.);
    clip+=ClipFromWorldVector*vec4(displacement.x,0.,displacement.y,0.)*(ViewFromClip*clip).w;
    return clip.w>0. && finite4(clip)?clip.xyz/clip.w:vec3(0.);
}
vec4 loadReceiverPlane(ivec2 p){
#ifdef INLINE_RECEIVER_PLANE
    return opticalReceiverPlane(ReceiverDistanceSampler,p);
#else
    return texelFetch(ReceiverPlaneSampler,p,0);
#endif
}
#endif
float planeSupport(vec4 plane,vec3 point,vec2 pixel){
    // Reverse depth is affine on a plane. Include the slope over the raster
    // subpixel quantization interval as well as the hit-distance error.
    float residual=abs(dot(plane.xyz,vec3(point.xy,1.))-point.z);
    float tolerance=max(1.e-8,point.z*2.e-4+dot(abs(plane.xy),pixel)/128.);
    return 1.-smoothstep(.4*tolerance,tolerance,residual);
}
float witness(SurfaceDescriptor s,vec4 plane,vec2 pixel,vec3 visible,vec4 packet,float coverage,vec3 endpoint,bool visibilityOnly){
    if(!(coverage>0.)||!finite4(packet)||packet.y*s.packet.y<=0.
            ||(packet.a<0.)!=(s.packet.a<0.)||receiverAxis(packet.rg)!=receiverAxis(s.packet.rg)
            ||packet.r==POINT_MASK_GAP)return 0.;
    // A geometric witness may carry visibility across a texture seam,
    // never a neighbour's gain, indirect light or reflection.
    if(visibilityOnly){
        if(packet.b<=0.||receiverTag(packet)==0u||coverage!=1.||packet.r!=s.packet.r)return 0.;
    }else if(packet.b!=s.packet.b)return 0.;
    // Oblique and synchronously deformed sheets carry a geometric normal.
    if(encodedSheet(s.packet.rg)!=encodedSheet(packet.rg)
            ||(encodedSheet(s.packet.rg)&&packet.r!=s.packet.r))return 0.;
    vec3 rest=translateReceiver(visible,-receiverOffset(packet.rg));
    if(!validPoint(rest))return 0.;
    float support=min(coverage,planeSupport(plane,rest,pixel));
    if(packet.r!=s.packet.r){
        // A subpixel shift can cross the cell boundary even if the two
        // motions agree to half a pixel at the centre of this witness.
        if(endpoint.z>0.){
            vec3 actual=translateReceiver(endpoint,receiverOffset(packet.rg));
            vec2 offset=(actual.xy-visible.xy)/pixel;
            if(!validPoint(actual)||any(lessThan(offset,vec2(-.5)))||any(greaterThanEqual(offset,vec2(.5))))return 0.;
        }
        vec3 projected=translateReceiver(rest,receiverOffset(s.packet.rg));
        if(!validPoint(projected))return 0.;
        vec2 error=abs(projected.xy-visible.xy)/pixel;
        support*=1.-smoothstep(0.,.5,max(error.x,error.y));
    }
    return support;
}
float rasterWitness(SurfaceDescriptor s,vec4 plane,ivec2 p,vec3 endpoint,vec2 pixel,bool visibilityOnly){
    vec2 ndc=(vec2(p)+.5)*pixel-1.;
    float solid=texelFetch(DepthSampler,p,0).r;
#ifdef CUTOUT_LAYERS
    // Only immutable layer links are inspected. Never read the owner being
    // published by a neighbouring invocation, nor an unbounded overflow list.
    uint address=uint(p.y)*layerWidth+uint(p.x);
    uint head=firstNode[address];
    if(cutoutRasterFallback(address))return 0.;
    uint cursor=head&INDEX_MASK;
    // A filtered edge can end at a fully covered texel. It lives in the
    // raster, outside the partial-layer list, until owners are published.
    float support=solid>0.?witness(s,plane,pixel,vec3(ndc,solid),texelFetch(ReceiverMotionSampler,p,0),1.,endpoint,visibilityOnly):0.;
    uint count=head>>24;
    if(count>MAX_LAYERS)return 0.;
    // The immutable chain is front-to-back. Once below the plane's entire
    // acceptance interval no deeper layer can qualify, even for a long chain.
    float expected=dot(plane.xyz,vec3(ndc,1.));
    float pad=max(1.e-8,dot(abs(plane.xy),pixel)/128.);
    float lower=(expected-pad)/(1.+2.e-4);
    uint previous=0xffffffffu;
    for(uint i=0u;i<count && cursor!=0u;i++){
        if(cursor>uint(fragments.length()))return 0.;
        CutoutNode node=fragments[cursor-1u];
        cursor=node.next&INDEX_MASK;
        float z=uintBitsToFloat(node.depth);
        if(!(z>solid)||z<lower)return support;
        // Match the compositor's deterministic coplanar winner. A discarded
        // duplicate is neither another witness nor a competing surface.
        if(node.depth==previous)continue;
        previous=node.depth;
        vec4 packet=vec4(unpackHalf2x16(node.geometry),unpackHalf2x16(node.light));
        float w=witness(s,plane,pixel,vec3(ndc,z),packet,unpackUnorm4x8(node.colour).a,endpoint,visibilityOnly);
        if(w>0. && support>0.)return 0.;
        support=max(support,w);
    }
    return cursor==0u?support:0.;
#else
    if(!(solid>0.))return 0.;
    return witness(s,plane,pixel,vec3(ndc,solid),texelFetch(ReceiverMotionSampler,p,0),1.,endpoint,visibilityOnly);
#endif
}
// Supercover walk: include both side pixels when the segment crosses a
// corner. The total number of crossings is bounded even at grazing angles.
float continuousSupport(SurfaceDescriptor s,vec4 plane,vec2 tapNdc,ivec2 screen,vec2 origin,float support,bool visibilityOnly){
    if(receiverTag(s.packet)==0u || s.packet.r==POINT_MASK_GAP)return 0.;
    vec3 end=translateReceiver(vec3(tapNdc,plane.w),receiverOffset(s.packet.rg));
    if(!validPoint(end))return 0.;
    vec2 pixel=2./vec2(screen);
    vec2 destination=(end.xy*.5+.5)*vec2(screen);
    ivec2 p=ivec2(origin),target=ivec2(floor(destination));
    if(!inside(target,screen))return 0.;
    vec2 delta=destination-origin;
    ivec2 direction=ivec2(sign(delta));
    ivec2 remaining=abs(target-p);
    if(remaining.x+remaining.y>16)return 0.;
    vec2 stride=1./max(abs(delta),vec2(1.e-8)),next=.5*stride;
    support=min(support,s.coverage);
    for(int i=0;i<16 && any(notEqual(p,target));i++){
        bool x=p.x!=target.x && (p.y==target.y||next.x<=next.y);
        bool y=p.y!=target.y && (p.x==target.x||next.y<=next.x);
        if(x&&y){
            support=min(support,rasterWitness(s,plane,p+ivec2(direction.x,0),vec3(0.),pixel,visibilityOnly));
            support=min(support,rasterWitness(s,plane,p+ivec2(0,direction.y),vec3(0.),pixel,visibilityOnly));
        }
        p+=direction*ivec2(x,y);next+=stride*vec2(x,y);
        vec3 endpoint=all(equal(p,target))?vec3(tapNdc,plane.w):vec3(0.);
        support=min(support,rasterWitness(s,plane,p,endpoint,pixel,visibilityOnly));
        if(!(support>0.))return 0.;
    }
    return support;
}
float continuousSupport(SurfaceDescriptor s,vec4 plane,vec2 tapNdc,ivec2 screen,vec2 origin,float support){
    return continuousSupport(s,plane,tapNdc,screen,origin,support,false);
}
#if OPTICAL_DIFFUSE
float sameSurface(SurfaceDescriptor s,ivec2 tap,ivec2 grid,ivec2 screen,bool exact){
    if(!inside(tap,grid)||!validPoint(s.rest)||!finite4(s.packet)||s.packet.y==0.)return 0.;
    vec4 plane=loadReceiverPlane(tap);
    if(!finite4(plane)||!(plane.w>0.&&plane.w<=1.))return 0.;
    float support=planeSupport(plane,s.rest,2./vec2(screen));
    if(!(support>0.))return 0.;
    // A micro-normal does not specify a geometric slope. At an aligned hit
    // there is no extrapolation, so use its ray distance directly.
    if(exact && mappedReceiver(s.packet) && s.coverage==1. && s.packet.r!=POINT_MASK_GAP)return support;
    vec3 normal=receiverSheet(s.packet.rg);
    vec3 n=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
    float magnitude=length(n);
    if(!(magnitude>0.))return 0.;
    // Fade over the normal quantization band rather than popping at its edge.
    support*=smoothstep(.999,.99975,abs(dot(n,normal))/magnitude);
    if(!(support>0.))return 0.;
    if(exact)return support;
    vec2 tapNdc=(vec2(tap)+.5)/vec2(grid)*vec2(2.,-2.)+vec2(-1.,1.);
    return continuousSupport(s,plane,tapNdc,screen,gl_FragCoord.xy,support);
}
#endif
#endif
