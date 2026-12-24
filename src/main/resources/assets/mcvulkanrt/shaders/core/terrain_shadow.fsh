#version 330
#moj_import <minecraft:fog.glsl>
layout(std140) uniform OpticalFrame {
    mat4 ViewFromClip; mat4 ViewRotation; mat4 ClipFromWorldVector;
    float OpenSkyGainFloor; float ProbePlane; float SunSlope; float OverheadGain;
#ifdef WORLD_OCCLUSION
    vec4 ReceiverSun;
    uvec4 LightResponse[64];
    vec4 CasterU,CasterV;
    uvec4 FeatureBits[512];
#endif
};
#ifndef SHADOW_RECONSTRUCTION
#define SHADOW_RECONSTRUCTION 0
#endif
#ifndef DEBUG_SPECULAR
#define DEBUG_SPECULAR 0
#endif
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
uniform sampler2D DirectRefinementSampler;
#if DIRECTIONAL_SPECULAR
uniform sampler2D SpecularSampler;
#endif
#if SHADOW_RECONSTRUCTION && !defined(WORLD_OCCLUSION)
uniform sampler2D ReconstructionSampler;
#endif
#if SUN_PENUMBRA
uniform sampler2D PenumbraSampler;
#endif
#if OPTICAL_DIFFUSE
uniform sampler2D IndirectSampler;
#ifdef INLINE_RECEIVER_PLANE
uniform sampler2D ReceiverDistanceSampler;
#moj_import <mcvulkanrt:receiver_plane.glsl>
#else
uniform sampler2D ReceiverPlaneSampler;
#endif
#moj_import <mcvulkanrt:receiver_geometry.glsl>
uniform sampler2D ReceiverMotionSampler;
#endif
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
uniform sampler2D ReceiverMaterialSampler;
#endif
in vec2 texCoord;
out vec4 fragColor;
#ifndef RECEIVER_TRACE
#define RECEIVER_TRACE 0
#endif
#if RECEIVER_TRACE
vec4 traceTaps=vec4(0.),traceRing=vec4(0.),traceAnchor=vec4(-1.);
#if RECEIVER_TRACE == 5
vec4 probeGrid,probeScreen,probeR=vec4(0.),probeG=vec4(0.),probeB=vec4(0.);
vec4 probeBilinear=vec4(0.),probeMatch=vec4(0.),probeWeighted,probeEdge=vec4(0.);
vec4 probeLight,probeSpecular,probeIndirect;
#endif
float tracePath=0.;
#define PATH(id) tracePath=float(id);
#else
#define PATH(id)
#endif
vec3 decodeGain(vec3 encoded) {
#if FLOAT_GAIN
    return encoded;
#else
    vec3 code=encoded*255.0;
    if(all(lessThanEqual(code,vec3(128.0)))) return code/128.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
#endif
}
// A negative contour profile stores one measured interior dark gain in the
// otherwise unused axis. Invalid payloads leave ordinary reconstruction intact.
vec3 unpackInteriorGain(float payload){
    if(payload>=0.)return vec3(-1.);
    uint code=packHalf2x16(vec2(-payload,0.))&65535u;
    if(code<0x400u)return vec3(-1.);
    code-=0x400u;
    if(code>30302u)return vec3(-1.);
    if(code>=29791u)return vec3(float(code-29791u)/511.);
    return vec3(uvec3(code,code/31u,code/961u)%31u)/30.;
}
// The atlas is row-major, top down. A cell owns pixel *centres*, not a fixed
// 4x4 rectangle: ceil(viewport/4) can give shorter rows at either end.
vec3 displayDirectGain(vec3 coarse,ivec2 grid,ivec2 viewport,vec2 ndc,float depth){
    if(any(notEqual(textureSize(DirectRefinementSampler,0),grid)))return coarse;
    ivec2 pixel=ivec2(int(gl_FragCoord.x),viewport.y-1-int(gl_FragCoord.y));
    ivec2 cell=((2*pixel+1)*grid)/(2*viewport);
    int index=cell.y*grid.x+cell.x,header=index/4;
    vec4 pointers=texelFetch(DirectRefinementSampler,ivec2(header%grid.x,header/grid.x),0);
    int job=int(pointers[index%4])-1;
    if(job<0)return coarse;
    ivec2 first=(2*cell*viewport+grid-1)/(2*grid),offset=pixel-first;
    ivec2 stride=(viewport+grid-1)/grid;
    int address=(grid.x*grid.y+3)/4+job*stride.x*stride.y+offset.y*stride.x+offset.x;
    if(address>=grid.x*grid.y)return coarse;
    vec4 detail=texelFetch(DirectRefinementSampler,ivec2(address%grid.x,address/grid.x),0);
    vec4 v=ViewFromClip*vec4(ndc,depth,1.);
    float distance=length(v.xyz/v.w);
    if(detail.w<=0.)return coarse;
    if(abs(detail.w-distance)>max(.00025,.0002*distance))return coarse;
    PATH(25)
    return detail.rgb;
}
float lineCoverage(float distance,vec2 width) {
    float a=width.x,b=width.y;
    if(min(a,b)<1e-5) return clamp(.5+distance/max(max(a,b),1e-5),0.0,1.0);
    float z=clamp(distance+.5*(a+b),0.0,a+b);
    vec3 q=max(vec3(z-a,z-b,z-a-b),vec3(0));
    return clamp((z*z-q.x*q.x-q.y*q.y+q.z*q.z)/(2.0*a*b),0.0,1.0);
}
#if OPTICAL_DIFFUSE
vec4 loadReceiverPlane(ivec2 pixel) {
#ifdef INLINE_RECEIVER_PLANE
    return opticalReceiverPlane(ReceiverDistanceSampler, pixel);
#else
    return texelFetch(ReceiverPlaneSampler, pixel, 0);
#endif
}
float receiverWeight(ivec2 samplePixel, vec2 rasterNdc, float depth) {
    vec4 plane = loadReceiverPlane(samplePixel);
    if (plane.w <= 0.0) return 0.0;
    float error = abs(dot(plane.xyz, vec3(rasterNdc, 1.0)) - depth);
    // A grazing plane can span several percent of reverse depth per pixel. Bound
    // the raster/RT sample-position discrepancy in subpixels, not view depth.
    vec2 pixelNdc=2./vec2(textureSize(DepthSampler,0));
    float tolerance = max(1e-8, depth * 2e-4 + dot(abs(plane.xy),pixelNdc)/128.);
    return 1.0 - smoothstep(tolerance * .4, tolerance, error);
}
// A static crossing must cover the entire raster footprint around the ray.
// One visible sample, motion, or an unrelated foreground prevents replacement.
bool hiddenByCrossing(ivec2 p,ivec2 size,ivec2 screen,int axis){
    ivec2 first=ivec2(floor((vec2(p)+.5)*vec2(screen)/vec2(size)-.5));
    if(any(lessThan(first,ivec2(0))) || any(greaterThanEqual(first+1,screen)))return false;
    vec3 plane=loadReceiverPlane(p).xyz;
    for(int j=0;j<4;j++){
        ivec2 dst=first+ivec2(j&1,j>>1);
        dst.y=screen.y-1-dst.y;
        vec2 geometry=texelFetch(ReceiverMotionSampler,dst,0).rg;
        if(!staticReceiver(geometry) || geometry.y>=0. || receiverAxis(geometry)!=9-axis)return false;
        vec2 ndc=(vec2(dst)+.5)*2./vec2(screen)-1.;
        if(texelFetch(DepthSampler,dst,0).r<=dot(plane,vec3(ndc,1.)))return false;
    }
    return true;
}
// At the intersection of crossed blades, depth alone accepts both sheets.
// Recover the world normal from the same homogeneous plane used for depth.
float sheetWeight(ivec2 p,vec2 ndc,float depth,vec3 expected){
    float weight=receiverWeight(p,ndc,depth);
    if(weight<=0. || all(equal(expected,vec3(0.))))return weight;
    vec3 coeff=loadReceiverPlane(p).xyz;
    vec3 n=(vec4(coeff.xy,-1.,coeff.z)*ClipFromWorldVector).xyz;
    return abs(dot(n,expected))>=.999*length(n) ? weight : 0.;
}
bool foregroundGap(ivec2 base,ivec2 size,ivec2 screen,vec2 ndc,float depth){
    ivec2 peer=ivec2(gl_FragCoord.xy)^ivec2(1,0);
    if(peer.x>=screen.x)return false;
    vec2 packet=texelFetch(ReceiverMotionSampler,peer,0).rg;
    if(packet.x!=POINT_MASK_GAP || packet.y>=0.)return false;
    float z=texelFetch(DepthSampler,peer,0).r;
    if(z<=depth)return false;
    vec2 other=(vec2(peer)+.5)*2./vec2(screen)-1.;
    vec3 normal=receiverNormal(receiverAxis(packet));
    for(int j=0;j<4;j++){
        ivec2 p=base+ivec2(j&1,j>>1);
        if(any(lessThan(p,ivec2(0))) || any(greaterThanEqual(p,size)))continue;
        if(sheetWeight(p,other,z,normal)<=0.)continue;
        vec3 plane=loadReceiverPlane(p).xyz;
        float tolerance=z*2.e-4+dot(abs(plane.xy),2./vec2(screen))/128.;
        if(dot(plane,vec3(ndc,1.))>depth+tolerance)return true;
    }
    return false;
}
#if SUN_PENUMBRA
float sunDiskCoverage(float distance,float radius);
#if SHADOW_RECONSTRUCTION
uniform sampler2D EmitterCellSampler;
float emitterKind(ivec3 cell){
    ivec2 dims=textureSize(EmitterCellSampler,0);
    int count=dims.x*(dims.y>256?dims.y-256:dims.y);
    if(count<=1)return 0.;
    uvec3 c=uvec3(cell+ivec3(ViewRotation[0].w,ViewRotation[1].w,ViewRotation[2].w))&65535u;
    uint h=c.x*73856093u ^ c.y*19349663u ^ c.z*83492791u;
    int slot=int(h^(h>>16u))&(count-1);
    for(int i=0;i<count;i++){
        vec4 entry=texelFetch(EmitterCellSampler,ivec2(slot%dims.x,slot/dims.x),0);
        if(entry.a==0. || all(equal(entry.xyz,vec3(c))))return entry.a;
        slot=(slot+1)&(count-1);
    }
    return 0.;
}
bool solidEmitter(ivec3 cell){return emitterKind(cell)==1.;}
// A light and its neighbour may share a plane with no native contour tag.
// Choose the block behind the face, not the air cell at its rounded depth.
vec3 relativePoint(vec2 ndc,float depth){
    vec4 view=ViewFromClip*vec4(ndc,depth,1.);
    return transpose(mat3(ViewRotation))*(view.xyz/view.w);
}
ivec3 faceCell(vec2 ndc,float depth,int axis){
    vec3 ray=relativePoint(ndc,depth);
    vec3 pos=ray+ViewRotation[3].xyz;
    return ivec3(floor(pos+receiverNormal(axis)*sign(ray)*.001));
}
// The tail of the emitter table holds block coordinates and heights, never
// visibility or lighting. Validate the full column tag before using a ring slot.
vec2 columnRecord(ivec2 cell,int firstRow){
    ivec2 key=(cell+ivec2(ViewRotation[0].w,ViewRotation[2].w))&65535;
    vec4 entry=texelFetch(EmitterCellSampler,(key&255)+ivec2(0,firstRow),0);
    if(any(notEqual(ivec2(entry.xy),key)) || entry.z==0.)return vec2(-32768.);
    return entry.zw-32768.;
}
vec2 columnHeights(ivec2 cell,int firstRow){
    return floor(columnRecord(cell,firstRow));
}
// Fetch an existing coarse endpoint, not a visibility query. Both the
// receiver plane and the native contour sign must agree at the projected site.
bool stripEndpoint(vec3 site,ivec2 size,vec2 ndc,float depth,float side,out vec3 gain){
    vec4 clip=ClipFromWorldVector*vec4(site,1.);
    if(clip.w<=0.)return false;
    ivec2 tap=ivec2(floor((clip.xy/clip.w*vec2(.5,-.5)+.5)*vec2(size)));
    if(any(lessThan(tap,ivec2(0)))||any(greaterThanEqual(tap,size)))return false;
    vec2 signal=texelFetch(PenumbraSampler,tap,0).rg;
    if(signal.x!=side || signal.y<0. || receiverWeight(tap,ndc,depth)<.999)return false;
    vec4 raw=texelFetch(InSampler,tap,0);
    gain=decodeGain(raw.rgb);
    return raw.a>.75;
}
// One isolated solid column can project across several open columns. Its two
// boundaries must move together, even if only one fits the current RT halo.
bool projectedStrip(vec3 ray,vec3 p,float y,int firstRow,vec2 ndc,float depth,ivec2 screen,
                    vec3 low,vec3 high,out vec3 result){
    ivec2 cell=ivec2(floor(p.xz));
    int direction=SunSlope<0.?-1:1;
    for(int i=-1;i<=10;i++){
        ivec2 key=cell+ivec2(i*direction,0);
        vec2 column=columnRecord(key,firstRow);
        float tag=fract(column.x)*64.;
        if(tag==0. || column.y<y+2.)continue;
        float rise=floor(column.x)-y;
        vec2 heights=rise+vec2(1.-.5*floor(tag*.5),.5+.5*mod(tag,2.));
        if(heights.x<2.)continue;
        vec2 shift=-SunSlope*heights;
        vec2 bounds=float(key.x)+vec2(min(shift.x,shift.y),1.+max(shift.x,shift.y));
        vec2 d=vec2(bounds.x-p.x,p.x-bounds.y);
        float distance=max(d.x,d.y);
        if(distance>.65 || max(abs(shift.x),abs(shift.y))>9.)continue;
        if(columnHeights(key-ivec2(1,0),firstRow).x!=y-1. ||
           columnHeights(key+ivec2(1,0),firstRow).x!=y-1.)continue;
        // Differentiate the plane intersection, not the raster depth across a seam.
        vec2 stepNdc=2./vec2(screen);
        vec3 nx=relativePoint(ndc+vec2(stepNdc.x,0.),depth);
        vec3 ny=relativePoint(ndc+vec2(0.,stepNdc.y),depth);
        vec2 pixel=abs(vec2(nx.x*ray.y/nx.y,ny.x*ray.y/ny.y)-ray.x);
        float footprint=pixel.x+pixel.y;
        if(footprint<=0. || footprint>.25)return false;
        // Match the adaptive-visibility disk (0.70) and the three-pixel
        // contour support limit of the native display reference.
        float radius=.70*min(3.*length(pixel),heights.x*ViewRotation[3].w*(1.+SunSlope*SunSlope));
        // The old contour's support is measured in grid cells. Retiring it
        // at the display disk boundary would leave the outer portion visible
        // as a second, moving edge. Only restore a wholly lit footprint.
        if(distance>max(radius,2.5*footprint)){
            if(distance>3.*footprint*float(screen.y)/float(textureSize(InSampler,0).y) ||
               any(lessThan(low,vec3(.97))))return false;
            result=high;
            return true;
        }
        float coverage=lineCoverage(distance,pixel);
        if(radius>.5*footprint)coverage=mix(coverage,sunDiskCoverage(distance,radius),smoothstep(.5*footprint,footprint,radius));
        ivec2 size=textureSize(InSampler,0);
        // The penumbra frequently extends beyond the four original taps.
        // Read the missing endpoint on the same receiving sheet only.
        if(all(greaterThan(low,vec3(.97)))){
            vec3 center=ray;center.x+=.5*(bounds.x+bounds.y)-p.x;
            if(!stripEndpoint(center,size,ndc,depth,-1.,low))return false;
        }
        if(all(lessThan(high,vec3(.97)))){
            vec3 outside=ray;
            outside.x+=d.x>d.y?d.x-3.*footprint:-d.y+3.*footprint;
            if(!stripEndpoint(outside,size,ndc,depth,1.,high))return false;
        }
        if(any(lessThan(high-low,vec3(.22))) || any(greaterThan(high,vec3(1.06))) ||
           any(lessThan(low,vec3(.15))))return false;
        result=mix(low,high,coverage);
        return true;
    }
    return false;
}
vec3 overheadEdge(vec3 fallback,vec3 low,vec3 high,vec2 ndc,float depth,ivec2 screen){
    int firstRow=textureSize(EmitterCellSampler,0).y-256;
    if(firstRow<=0 || any(greaterThan(high,vec3(1.06))) || any(lessThan(low,vec3(.15))))return fallback;
    vec3 ray=relativePoint(ndc,depth),p=ray+ViewRotation[3].xyz;
    if(ray.y>=0. || abs(p.y-round(p.y))>.002)return fallback;
    float y=round(p.y)+float((int(ViewRotation[1].w)+32768)&65535)-32768.;
    vec3 projected;
    if(projectedStrip(ray,p,y,firstRow,ndc,depth,screen,low,high,projected))return projected;
    if(abs(SunSlope)>.045)return fallback;
    ivec2 cell=ivec2(floor(p.xz));
    vec2 center=columnHeights(cell,firstRow);
    bool open=center.x==y-1.;
    bool covered=center.y>=y+2.;
    if(!open&&!covered)return fallback;
    bool split=all(greaterThan(high-low,vec3(.22)));
    bool missed=all(greaterThan(low,vec3(.97)));
    if(!split && !(covered&&missed))return fallback;
    vec2 f=fract(p.xz);
    vec2 sides=vec2(f.x<.5?-1.:1.,f.y<.5?-1.:1.);
    vec2 a=columnHeights(cell+ivec2(sides.x,0),firstRow);
    vec2 b=columnHeights(cell+ivec2(0,sides.y),firstRow);
    bool edgeX=covered?a.x==y-1.:a.y>=y+2.;
    bool edgeZ=covered?b.x==y-1.:b.y>=y+2.;
    if(!edgeX&&!edgeZ)return fallback;
    float rise=(covered?center.y:(edgeX?a.y:b.y))-y;
    float shift=SunSlope*rise;
    if(abs(shift)>.45)return fallback;
    // Do not infer a new dark endpoint under a broad ceiling or from a
    // material discontinuity. A missed strip must have two exposed sides.
    if(!split){
        bool narrow=(edgeX&&columnHeights(cell-ivec2(sides.x,0),firstRow).x==y-1.) ||
                    (edgeZ&&columnHeights(cell-ivec2(0,sides.y),firstRow).x==y-1.);
        if(!narrow)return fallback;
        low=high*OverheadGain;
    }
    vec2 distanceToEdge=.5-abs(f-.5)-vec2(sides.x*shift,0.);
    vec2 dx=2./vec2(screen);
    vec2 ddx=relativePoint(ndc+vec2(dx.x,0.),depth).xz-ray.xz;
    vec3 next=relativePoint(ndc+vec2(0.,dx.y),depth);
    vec2 ddy=next.xz*(ray.y/next.y)-ray.xz;
    vec2 width=clamp(abs(ddx)+abs(ddy),vec2(.001),vec2(1.));
    vec2 amount=clamp(.5+distanceToEdge/width,0.,1.);
    float inside=min(edgeX?amount.x:1.,edgeZ?amount.y:1.);
    float occlusion=covered?inside:1.-inside;
    return mix(mix(high,low,occlusion),fallback,smoothstep(.25,.45,abs(shift)));
}
// At a silhouette a grazing RT hit can round onto the continuation of a
// face beyond its last raster pixel. Require a depth break across the tap
// and two consistent witnesses inside the actual receiver before replacing it.
vec3 silhouetteGain(vec3 gain,ivec2 tap,ivec2 size,vec2 ndc,float depth,int axis){
    vec2 uv=(vec2(tap)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
    vec4 plane=loadReceiverPlane(tap);
    vec3 pos=relativePoint(uv,plane.w)+ViewRotation[3].xyz;
    int across=axis==3?0:2;
    if(abs(pos[across]-round(pos[across]))>.001)return gain;
    ivec3 cell=faceCell(ndc,depth,axis);
    if(int(floor(pos[across]))==cell[across])return gain;
    ivec2 extent=textureSize(DepthSampler,0);
    ivec2 left=ivec2(floor((uv*.5+.5)*vec2(extent)-vec2(.5,0.)));
    if(left.x<0 || left.x+1>=extent.x || left.y<0 || left.y>=extent.y)return gain;
    float a=texelFetch(DepthSampler,left,0).r,b=texelFetch(DepthSampler,left+ivec2(1,0),0).r;
    if(abs(a-b)<.01*depth)return gain;
    for(int dir=-1;dir<=1;dir+=2){
        vec3 first=vec3(0.);
        for(int j=1;j<=2;j++){
            ivec2 q=tap+ivec2(0,dir*j);
            if(q.y<0 || q.y>=size.y || sheetWeight(q,ndc,depth,receiverNormal(axis))<.999)break;
            vec2 site=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
            if(any(notEqual(faceCell(site,loadReceiverPlane(q).w,axis),cell)))break;
            vec3 g=decodeGain(texelFetch(InSampler,q,0).rgb);
            if(j==1)first=g;
            else if(all(lessThan(abs(first-g),vec3(.06))) && all(greaterThan(abs(first-gain),vec3(.25))))return first;
        }
    }
    return gain;
}
// A silhouette or a projecting ledge can hide one end of a horizontal
// boundary. Verify both rows at the middle of the same block face, and
// require agreement with every visible local sample of those rows.
vec3 partialRow(vec3 fitted,ivec2 base,vec2 fraction,ivec2 size,vec2 ndc,float depth,int axis){
    vec3 ray=relativePoint(ndc,depth),pos=ray+ViewRotation[3].xyz;
    float boundary=round(pos.y);
    if(abs(pos.y-boundary)>=.25 || abs(pos[axis-1]-round(pos[axis-1]))>=.001)return fitted;
    ivec3 cell=ivec3(floor(pos+receiverNormal(axis)*sign(ray)*.001));
    vec3 site=vec3(cell)+.5;
    site.y=boundary;site[axis-1]=round(pos[axis-1]);
    vec4 clip=ClipFromWorldVector*vec4(site-ViewRotation[3].xyz,1.);
    if(clip.w<=0.)return fitted;
    vec2 samplePoint=(clip.xy/clip.w*vec2(.5,-.5)+.5)*vec2(size)-.5;
    if(any(greaterThanEqual(abs(samplePoint-vec2(base)-fraction),vec2(4.,1.))))return fitted;
    ivec2 inner=ivec2(floor(samplePoint));
    if(all(equal(inner,base)) || any(lessThan(inner,ivec2(0))) || any(greaterThanEqual(inner+1,size)))return fitted;
    ivec3 upper=ivec3(cell.x,int(boundary),cell.z),lower=upper-ivec3(0,1,0);
    vec3 samples[4];
    for(int k=0;k<4;k++){
        ivec2 q=inner+ivec2(k%2,k/2);
        if(sheetWeight(q,ndc,depth,receiverNormal(axis))<.999 || any(notEqual(texelFetch(PenumbraSampler,q,0),vec4(0.))))return fitted;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        if(any(notEqual(faceCell(uv,loadReceiverPlane(q).w,axis),k<2?upper:lower)))return fitted;
        samples[k]=decodeGain(texelFetch(InSampler,q,0).rgb);
    }
    vec3 a=samples[0],b=samples[1],c=samples[2],d=samples[3];
    vec3 gap=max(min(a,b)-max(c,d),min(c,d)-max(a,b));
    if(any(lessThanEqual(gap,max(abs(a-b),abs(c-d)))) || all(lessThanEqual(gap,vec3(.25))))return fitted;
    if(solidEmitter(upper) || solidEmitter(lower))return fitted;
    vec3 top=.5*(a+b),bottom=.5*(c+d);
    bool confirmed=false;
    for(int k=0;k<4;k++){
        ivec2 q=base+ivec2(k%2,k/2);
        if(any(lessThan(q,ivec2(0)))||any(greaterThanEqual(q,size)))continue;
        float match=sheetWeight(q,ndc,depth,receiverNormal(axis));
        if(match<=0.)continue;
        if(any(notEqual(texelFetch(PenumbraSampler,q,0),vec4(0.))))return fitted;
        if(match<.999)continue;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        ivec3 tap=faceCell(uv,loadReceiverPlane(q).w,axis);
        if(any(notEqual(tap,upper)) && any(notEqual(tap,lower)))continue;
        vec3 g=decodeGain(texelFetch(InSampler,q,0).rgb);
        if(any(greaterThanEqual(abs(g-(tap.y==upper.y?top:bottom)),.5*gap)))return fitted;
        confirmed=true;
    }
    return confirmed?(cell.y==upper.y?top:bottom):fitted;
}
vec3 resolveBlockEdge(vec3 fitted,ivec2 base,vec2 fraction,ivec2 size,vec2 ndc,float depth,int axis,bool primarySplit){
    ivec3 cell=faceCell(ndc,depth,axis);
    bool luminous=solidEmitter(cell),split=false;
    bool rows=primarySplit && !luminous && axis!=2;
    vec3 rowGain[4];int rowY[4];
    vec3 own=vec3(0.);float ownWeight=0.;
    for(int j=0;j<2;j++)for(int i=0;i<2;i++){
        ivec2 q=base+ivec2(i,j);
        if(any(lessThan(q,ivec2(0)))||any(greaterThanEqual(q,size))){rows=false;continue;}
        float match=sheetWeight(q,ndc,depth,receiverNormal(axis));
        if(match<.999)rows=false;
        if(match<=0.)continue;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        ivec3 tap=faceCell(uv,loadReceiverPlane(q).w,axis);
        if(any(notEqual(tap,cell)) && solidEmitter(tap)!=luminous){split=true;rows=false;continue;}
        vec2 w=1.-abs(vec2(i,j)-fraction);
        float weight=match*w.x*w.y;
        vec3 gain=decodeGain(texelFetch(InSampler,q,0).rgb);
        own+=weight*gain;ownWeight+=weight;
        if(rows){
            rows=all(equal(tap.xz,cell.xz)) && all(equal(texelFetch(PenumbraSampler,q,0),vec4(0.)));
            rowGain[2*j+i]=gain;rowY[2*j+i]=tap.y;
        }
    }
    if(split && primarySplit && ownWeight>1.e-5)return own/ownWeight;
    if(luminous || axis==2)return fitted;
    // Coplanar vertical faces share the same depth plane. Keep a horizontal
    // light step on the block boundary only when both columns straddle it
    // and the colour separation exceeds the variation along either row.
    if(rows && rowY[0]==rowY[1] && rowY[2]==rowY[3] && rowY[0]==rowY[2]+1 &&
            (cell.y==rowY[0] || cell.y==rowY[2])){
        vec3 a=rowGain[0],b=rowGain[1],c=rowGain[2],d=rowGain[3];
        vec3 gap=max(min(a,b)-max(c,d),min(c,d)-max(a,b));
        if(all(greaterThan(gap,max(abs(a-b),abs(c-d)))) && any(greaterThan(gap,vec3(.25))))
            return cell.y==rowY[0]?mix(a,b,fraction.x):mix(c,d,fraction.x);
    }else if(!split){
        fitted=partialRow(fitted,base,fraction,size,ndc,depth,axis);
    }
    // A diagonal box source casts through the shared corner. Require
    // both sides of its projected edge on this very block, even when the
    // bilinear footprint only sees one side at a silhouette.
    ivec3 tangent=axis==3?ivec3(1,0,0):ivec3(0,0,1);
    ivec3 outward=ivec3(-sign(relativePoint(ndc,depth))*receiverNormal(axis));
    ivec3 above=cell+outward+ivec3(0,1,0);
    bool right=solidEmitter(above+tangent),left=solidEmitter(above-tangent);
    float vertical=1.;
    if(!primarySplit && (left || right))return fitted;
    if(!left && !right){
        ivec3 below=cell+outward-ivec3(0,1,0);
        right=solidEmitter(below+tangent);left=solidEmitter(below-tangent);
        vertical=-1.;
    }
    if(right==left)return fitted;
    vec3 edge=vec3(tangent)*(right?1.:-1.)-vec3(0,vertical,0);
    vec3 origin=vec3(cell)+.5-ViewRotation[3].xyz;
    float side=dot(relativePoint(ndc,depth)-origin,edge);
    vec3 lo[2],hi[2],nearGain[2];float best[2];
    for(int i=0;i<2;i++){lo[i]=vec3(1.e5);hi[i]=vec3(0.);best[i]=1.e5;}
    for(int j=-1;j<=2;j++)for(int i=-1;i<=2;i++){
        ivec2 q=base+ivec2(i,j);
        if(any(lessThan(q,ivec2(0)))||any(greaterThanEqual(q,size)))continue;
        if(sheetWeight(q,ndc,depth,receiverNormal(axis))<=0.)continue;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        float z=loadReceiverPlane(q).w;
        if(any(notEqual(faceCell(uv,z,axis),cell)))continue;
        int group=dot(relativePoint(uv,z)-origin,edge)>0.?1:0;
        vec3 g=decodeGain(texelFetch(InSampler,q,0).rgb);
        lo[group]=min(lo[group],g);hi[group]=max(hi[group],g);
        vec2 offset=vec2(i,j)-fraction;float d=dot(offset,offset);
        if(d<best[group]){nearGain[group]=g;best[group]=d;}
    }
    if(max(best[0],best[1])>=1.e5)return fitted;
    // A lower source behind the side wall lights the lower, open half.
    // Opposite polarity is evidence of a different occluder or light.
    vec3 separation=vertical<0.?lo[0]-hi[1]:max(lo[0]-hi[1],lo[1]-hi[0]);
    if(any(lessThanEqual(separation,max(hi[0]-lo[0],hi[1]-lo[1]))))return fitted;
    return nearGain[side>0.?1:0];
}
#endif
// Signed face codes -5..-7 carry a unit emitter centre relative to a
// coplanar RT tap. Plane agreement alone cannot distinguish the next block.
bool onEmitterFace(vec4 face,ivec2 tap,ivec2 size,vec2 ndc,float depth){
    vec2 uv=(vec2(tap)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
    vec4 a=ViewFromClip*vec4(uv,loadReceiverPlane(tap).w,1.);
    vec4 b=ViewFromClip*vec4(ndc,depth,1.);
    vec3 delta=transpose(mat3(ViewRotation))*(b.xyz/b.w-a.xyz/a.w);
    vec2 offset=face.g==-5.?delta.yz:face.g==-6.?delta.xz:delta.xy;
    return all(lessThanEqual(abs(offset-face.ba),vec2(.5)));
}
// Nine visibility bits cover eight subintervals. Integrate actual lit runs,
// not the colours on either side of the low-resolution shadow boundary.
float segmentLight(int bits,float u,float halfWidth){
    float a=clamp((u-halfWidth)*8.+.5,0.,9.);
    float b=clamp((u+halfWidth)*8.+.5,0.,9.);
    float total=0.;
    for(int k=int(a);k<9 && float(k)<b;k++){
        if((bits&(1<<k))!=0)total+=min(b,float(k+1))-max(a,float(k));
    }
    return total/max(b-a,1.e-6);
}

// Each single crossing is halfway between its bracketing samples. Only
// extrapolate between crossings of like orientation. At a corner, connect
// the two adjacent edges rather than interpolating a whole row's brightness.
float crossingPosition(int bits){
    int transitions=(bits^(bits>>1))&255;
    if(transitions==0||(transitions&(transitions-1))!=0)return -1.;
    return (log2(float(transitions))+.5)/8.;
}
// Direct light has a different basis from irradiance. A ray on either side
// of a measured discontinuity is an endpoint, not a sample of a smooth field.
// Keep the link in receiver space even when a foreground surface hides the
// parallel row. A plain +/-1 peer can confirm the last bit without owning
// any outgoing link. Never extrapolate over an unknown *visible* corner.
struct DirectFootprint {
    vec4 state;
    vec4 runs; // horizontal top/bottom, vertical left/right
    int mask;
};
void recordDirectTap(inout DirectFootprint f,int i,float match,vec4 packet){
    if(match<.999)return;
    f.mask|=1<<i;
    f.state[i]=packet.r;
    if(abs(packet.r)!=1.5)return;
    if((i&1)==0)f.runs[i>>1]=packet.b;
    if(i<2)f.runs[2+i]=packet.a;
}
#if SHADOW_RECONSTRUCTION
// The sun moves in XY. An axis-aligned Z face therefore casts at constant
// world Z, even for a grazing view where a screen-column step also changes Z.
// Anchor only inside a measured 1/8 interval; every other same-sheet witness
// has veto power. No cached colour or dependence on a previous camera.
float groundLinkCoverage(DirectFootprint f,int i,int j,float crossing,vec2 uv,
                         vec2 pixel,vec2 ndc,float depth,vec2 grid){
    vec3 ray=relativePoint(ndc,depth);
    if(ray.y>=0.)return -1.;
    vec2 stepNdc=vec2(2.,-2.)/grid;
    vec3 dx=relativePoint(ndc+vec2(stepNdc.x,0.),depth)-ray;
    vec3 dy=relativePoint(ndc+vec2(0.,stepNdc.y),depth)-ray;
    // Z on the ground is rational in screen XY. Its signed distance from
    // any world-Z plane has a linear numerator, so integrate that line in
    // the display pixel, rather than interpolating a screen-space crossing.
    vec2 start=vec2(i&1,i>>1)-uv,stepUV=vec2(j-i==1,j-i==2);
    vec2 hit=start+stepUV*crossing;
    vec3 v=ray+dx*hit.x+dy*hit.y;
    if(v.y>=0.)return -1.;
    float origin=ViewRotation[3].z;
    float edge=round(origin+v.z*(ray.y/v.y));
    vec2 gradient=vec2(dx.z,dy.z)+(origin-edge)/ray.y*vec2(dx.y,dy.y);
    float distance=origin+ray.z-edge;
    float change=dot(gradient,stepUV);
    if(abs(change)<1.e-5 || abs(distance+dot(gradient,hit))>abs(change)*.0625)return -1.;
    float direction=sign(change*f.state[j]);
    for(int k=0;k<4;k++)if((f.mask&(1<<k))!=0){
        vec2 d=vec2(k&1,k>>1)-uv;
        if(ray.y+dx.y*d.x+dy.y*d.y>=0. ||
                (distance+dot(gradient,d))*direction*f.state[k]<=0.)return -1.;
    }
    return lineCoverage(distance*direction,abs(gradient)*pixel);
}
#endif
// Returns an actual display-pixel coverage pair or no estimate. No dependence
// on the relative amount of surviving bilinear support in the other axis.
vec4 directBasis(DirectFootprint f,vec2 uv,vec2 pixel,vec2 ndc,float depth,vec2 grid,int faceAxis){
    vec4 basis=vec4(0.);
    for(int axis=0;axis<2;axis++)for(int lane=0;lane<2;lane++){
        int bits=int(f.runs[2*axis+lane]);
        if(bits<=0 || bits>511)continue;
        int i=lane<<(1-axis),j=i+(1<<axis);
        int pair=(1<<i)|(1<<j);
        if((f.mask&pair)!=pair)continue;
        float a=f.state[i],b=f.state[j];
        if(a*b>=0. || abs(b)<1. || abs(b)>1.5 || ((bits&1)!=0)!=(a>0.) ||
                ((bits&256)!=0)!=(b>0.) || crossingPosition(bits)<0.)continue;
        int across=i^(1<<(1-axis)),opposite=j^(1<<(1-axis));
        // A complete quad needs its two-dimensional contour. For a clipped
        // quad, a third sample must agree with the side it would extend.
        if(f.mask!=pair){
            if(abs(b)!=1.)continue;
            int third=(f.mask&(1<<across))!=0?across:opposite;
            if(f.mask!=(pair|(1<<third)) || abs(f.state[third])!=1. ||
                    f.state[third]*(third==across?a:b)<=0.)continue;
        }
        if(any(greaterThan(basis,vec4(0.))))return vec4(0.);
        float lit=-1.;
#if SHADOW_RECONSTRUCTION
        if(faceAxis==2 && (SunSlope!=0. || OverheadGain!=0.))
            lit=groundLinkCoverage(f,i,j,crossingPosition(bits),uv,pixel,ndc,depth,grid);
#endif
        if(lit<0.)lit=segmentLight(bits,uv[axis],.5*pixel[axis]);
        basis[i]=a>0.?lit:1.-lit;
        basis[j]=1.-basis[i];
    }
    return basis;
}
#if SHADOW_RECONSTRUCTION
// A vertical sun plane preserves Z. Test both measured crossing brackets
// against the projected block faces before treating a chord as a corner.
float blockCorner(vec2 a,vec2 b,vec2 inside,vec2 uv,vec2 pixel,vec2 ndc,float depth,vec2 grid){
    if(SunSlope==0. && OverheadGain==0.)return -1.;
    vec3 ray=relativePoint(ndc,depth);
    vec3 p=ray+ViewRotation[3].xyz;
    if(ray.y>=0. || abs(p.y*2.-round(p.y*2.))>.004)return -1.;
    vec3 dx=relativePoint(ndc+vec2(2./grid.x,0.),depth);
    vec3 dy=relativePoint(ndc-vec2(0.,2./grid.y),depth);
    if(max(dx.y,dy.y)>=0.)return -1.;
    vec2 stepX=dx.xz*(ray.y/dx.y)-ray.xz,stepY=dy.xz*(ray.y/dy.y)-ray.xz;
    vec2 x=vec2(stepX.x,stepY.x),z=vec2(stepX.y,stepY.y);
    // a lies on a horizontal link; b lies on a vertical one. Only
    // accept two independent crossings, never a single continuous side.
    vec2 za=p.z+vec2(dot(z,a-uv),dot(z,b-uv));
    bvec2 onZ=lessThanEqual(abs(za-round(za)),abs(z)*.0625+.001);
    if(onZ.x==onZ.y)return -1.;
    vec2 xHit=onZ.x?b:a,zHit=onZ.x?a:b;
    float edgeZ=round(onZ.x?za.x:za.y);
    float sx=sign(dot(x,inside-xHit)),sz=sign(dot(z,inside-zHit));
    float dX=dot(x,uv-xHit)*sx,dZ=(p.z-edgeZ)*sz;
    if(dot(x,zHit-xHit)*sx<=0. || dot(z,xHit-zHit)*sz<=0.)return -1.;
    return min(lineCoverage(dX,abs(x)*pixel),lineCoverage(dZ,abs(z)*pixel));
}
#endif
float profileCoverage(vec4 states,vec4 runs,vec2 uv,vec2 pixel,float radius,vec2 ndc,float depth,vec2 grid){
    float top=crossingPosition(int(runs.x)),bottom=crossingPosition(int(runs.y));
    float left=crossingPosition(int(runs.z)),right=crossingPosition(int(runs.w));
    // A nonempty multi-crossing profile is not a missing link. Collapsing
    // it into an adjacent-edge corner would connect two separate shadows.
    if(any(notEqual(greaterThan(runs,vec4(0.)),greaterThan(vec4(top,bottom,left,right),vec4(0.)))))return -1.;
    vec2 a,b,inside;
    if(top>0.&&bottom>0.&&states.x*states.z>0.){
        a=vec2(top,0.);b=vec2(bottom,1.);inside=vec2(0.);
    }else if(left>0.&&right>0.&&states.x*states.y>0.){
        a=vec2(0.,left);b=vec2(1.,right);inside=vec2(0.);
    }else if((top>0.)!=(bottom>0.)&&(left>0.)!=(right>0.)){
        inside=vec2(float(right>0.),float(bottom>0.));
        a=vec2(max(top,bottom),inside.y);b=vec2(inside.x,max(left,right));
#if SHADOW_RECONSTRUCTION
        float corner=blockCorner(a,b,inside,uv,pixel,ndc,depth,grid);
        if(corner>=0.)return states[int(inside.x)+2*int(inside.y)]>0.?corner:1.-corner;
#endif
    }else return -1.;
    vec2 n=normalize(vec2(a.y-b.y,b.x-a.x));
    float side=states[int(inside.x)+2*int(inside.y)];
    float d=dot(uv-a,n)*sign(side*dot(inside-a,n));
    vec2 footprint=abs(n)*pixel;
    float coverage=lineCoverage(d,footprint);
    // For two parallel crossings the projected blocker radius is measured
    // along the probed axis. Use the same display support as the native disk.
    float pixelRadius=.5*(footprint.x+footprint.y);
    bool through=(top>0.&&bottom>0.)||(left>0.&&right>0.);
    radius=through?.70*min(radius*max(abs(n.x),abs(n.y)),3.*length(footprint)):min(radius,2.*pixelRadius);
    if(radius>pixelRadius)coverage=mix(coverage,sunDiskCoverage(d,radius),smoothstep(pixelRadius,2.*pixelRadius,radius));
    return coverage;
}

// A transition in the first eighth can have no interior blocker hit. Follow
// only contiguous, same-plane links; borrow the disk radius, never the gain.
float adjacentRadius(ivec2 base,ivec2 step,ivec2 size,vec2 ndc,float depth,float side,float crossing){
    for(int dir=-1;dir<=1;dir+=2){
        float last=crossing;
        for(int i=1;i<=4;i++){
            ivec2 t=base+step.yx*(dir<0?-i:i+1);
            if(any(lessThan(t,ivec2(0)))||any(greaterThanEqual(t+step,size)))break;
            vec4 packet=texelFetch(PenumbraSampler,t,0);
            if(packet.r!=side || (step.x==1?packet.a:packet.b)>0.)break;
            float next=crossingPosition(int(step.x==1?packet.b:packet.a));
            if(next<0.||abs(next-last)>.125||receiverWeight(t,ndc,depth)<.999||
                    receiverWeight(t+step,ndc,depth)<.999)break;
            if(packet.g>0.)return packet.g;
            last=next;
        }
    }
    return 0.;
}

vec3 resolveSegments(vec3 fallback,ivec2 base,vec2 uv,ivec2 size,ivec2 display,vec2 ndc,float depth){
    if(any(lessThan(base,ivec2(0)))||any(greaterThanEqual(base+1,size)))return fallback;
    vec4 p=texelFetch(PenumbraSampler,base,0);
    vec4 q=texelFetch(PenumbraSampler,base+ivec2(1,0),0);
    vec4 r=texelFetch(PenumbraSampler,base+ivec2(0,1),0);
    vec4 s=texelFetch(PenumbraSampler,base+1,0);
    bool across=abs(p.r)==1.5&&p.b>0.;bool below=abs(p.r)==1.5&&p.a>0.;
    bool right=abs(q.r)==1.5&&q.a>0.;bool bottom=abs(r.r)==1.5&&r.b>0.;
    if(!across&&!below&&!right&&!bottom){
        // The lower/right pair owns the outgoing links. A disk can reach
        // back into this cell even when all four of its centres are dark.
        if(max(max(p.r,q.r),max(r.r,s.r))>=0. || min(p.r,q.r)<-1.5)return fallback;
        bool down=r.r==-1.5&&s.r==-1.5&&r.a==510.&&s.a==510.&&uv.y>.5;
        bool east=q.r==-1.5&&s.r==-1.5&&q.b==510.&&s.b==510.&&uv.x>.5;
        if(down==east)return fallback;
        ivec2 offset=down?ivec2(0,1):ivec2(1,0);
        if(any(greaterThanEqual(base+1+offset,size))||receiverWeight(base,ndc,depth)<.999||
                receiverWeight(base+offset.yx,ndc,depth)<.999)return fallback;
        base+=offset;uv-=vec2(offset);
        p=down?r:q;
        q=down?s:texelFetch(PenumbraSampler,base+ivec2(1,0),0);
        r=down?texelFetch(PenumbraSampler,base+ivec2(0,1),0):s;
        s=texelFetch(PenumbraSampler,base+1,0);
        if(s.r<1.||(down?r.r:q.r)<1.)return fallback;
        right=below=down;bottom=across=east;
    }
    vec4 states=vec4(p.r,q.r,r.r,s.r);
    if(any(greaterThan(abs(states),vec4(1.5))))return fallback;
    if(any(lessThan(abs(states),vec4(1.)))){
        // A single link measures only its own row or column. It cannot
        // determine the slope of the boundary across a missing corner.
        if(int(across)+int(bottom)+int(below)+int(right)!=1)return fallback;
        bool alongY=below||right;
        if((alongY?uv.x:uv.y)>=.5 != (right||bottom))return fallback;
        ivec2 step=alongY?ivec2(0,1):ivec2(1,0);
        ivec2 owner=base+ivec2(right,bottom),peer=owner+step;
        vec4 packet=right?q:(bottom?r:p);
        float other=right||bottom?s.r:(alongY?r.r:q.r);
        int pattern=int(alongY?packet.a:packet.b);
        if(other!=-packet.r || crossingPosition(pattern)<0. || ((pattern&1)!=0)!=(packet.r>0.) ||
                receiverWeight(owner,ndc,depth)<.999 || receiverWeight(peer,ndc,depth)<.999)return fallback;
        float width=dot(vec2(step),vec2(size)/vec2(display));
        float extent=clamp(.7*packet.g,.5*width,width);
        float coverage=segmentLight(pattern,alongY?uv.y:uv.x,extent);
        vec3 a=decodeGain(texelFetch(InSampler,owner,0).rgb);
        vec3 b=decodeGain(texelFetch(InSampler,peer,0).rgb);
        PATH(26)
        return packet.r>0.?mix(b,a,coverage):mix(a,b,coverage);
    }
    bool vertical=(below&&right)||(!(across&&bottom)&&(below||right));
    ivec2 step=vertical?ivec2(0,1):ivec2(1,0);
    float u=vertical?uv.y:uv.x,v=vertical?uv.x:uv.y;
    vec2 bits=vertical?vec2(p.a,q.a):vec2(p.b,r.b);
    if(vertical){if(!below)bits.x=0.;if(!right)bits.y=0.;}
    else{if(!across)bits.x=0.;if(!bottom)bits.y=0.;}
    float width=dot(vec2(step),vec2(size)/vec2(display));
    float radius=max(p.g,vertical?q.g:r.g);
    // A packet can also own an unrelated crossing along the other axis.
    // Prefer a radius measured exclusively on this pair of links.
    if(vertical&&below&&right){if(!across)radius=p.g;else if(q.b<=0.)radius=q.g;}
    if(!vertical&&across&&bottom){if(!below)radius=p.g;else if(r.a<=0.)radius=r.g;}
    if(radius==0.&&bits.x==bits.y&&(bits.x==510.||bits.x==1.))
        radius=adjacentRadius(base,step,size,ndc,depth,p.r,.0625);
    vec4 runs=vec4(across?p.b:0.,bottom?r.b:0.,below?p.a:0.,right?q.a:0.);
    float coverage=profileCoverage(states,runs,uv,vec2(size)/vec2(display),radius,ndc,depth,vec2(size));
    if(coverage<0.){
        float extent=max(.5*width,min(.7*radius,width));
        float a=bits.x==0.?float(p.r>0.):segmentLight(int(bits.x),u,extent);
        float b=bits.y==0.?float((vertical?q.r:r.r)>0.):segmentLight(int(bits.y),u,extent);
        coverage=mix(a,b,v);
    }
    vec3 dark=vec3(0.),lit=vec3(0.);float wd=0.,wl=0.;
    for(int i=0;i<4;i++){
        ivec2 offset=ivec2(i&1,i>>1),tap=base+offset;
        if(receiverWeight(tap,ndc,depth)<.999)return fallback;
        vec2 local=clamp(uv,0.,1.);
        vec2 w=mix(1.-local,local,vec2(offset));float weight=max(.001,w.x*w.y);
        vec3 gain=decodeGain(texelFetch(InSampler,tap,0).rgb);
        if(states[i]>0.){lit+=weight*gain;wl+=weight;}else{dark+=weight*gain;wd+=weight;}
    }
    if(wd==0.){
        vec3 gp=unpackInteriorGain(vertical?p.b:p.a);
        vec3 other=unpackInteriorGain(vertical?q.b:r.a);
        if(bits.x!=0.&&gp.x>=0.){dark+=gp*(1.-v);wd+=1.-v;}
        if(bits.y!=0.&&other.x>=0.){dark+=other*v;wd+=v;}
    }
    // A thin shadow can have two lit endpoints. Reuse a missing gain only
    // from a certified neighbour of the same receiver plane.
    if(wl==0.||wd==0.){
        for(int i=0;i<4;i++){
            ivec2 tap=base+step*(i<2?-1:2)+step.yx*(i&1);
            if(any(lessThan(tap,ivec2(0)))||any(greaterThanEqual(tap,size)))continue;
            float state=texelFetch(PenumbraSampler,tap,0).r;
            if(abs(state)>1.5||state*states.x>=0.||receiverWeight(tap,ndc,depth)<.999)continue;
            vec3 gain=decodeGain(texelFetch(InSampler,tap,0).rgb);
            if(state>0.){lit=gain;wl=1.;}else{dark=gain;wd=1.;}
            break;
        }
    }
    if(wl==0.||wd==0.)return fallback;
    dark/=wd;lit/=wl;
    if(any(lessThan(lit-dark,vec3(-.015))))return fallback;
    PATH(14)
    return mix(dark,lit,coverage);
}
// A sub-cell sliver can have no same-plane sample anywhere. A null estimate
// is not full illumination: use only mutually consistent attenuation measured
// on nearby cutout sheets. Never transfer albedo, positive light or a wall's
// shadow through a gap. The packed display footprint certifies cutout hits.
vec3 cutoutAttenuation(ivec2 base,ivec2 size,vec2 ndc,float depth){
    vec4 v=ViewFromClip*vec4(ndc,depth,1.);
    vec3 center=v.xyz/v.w;
    vec3 sum=vec3(0.),squares=vec3(0.);
    float total=0.;int count=0;
    // The first four are the usual bilinear cell. Consult its cached outer
    // footprint only if the inner cell contains fewer than two witnesses.
    const ivec2 offsets[16]=ivec2[16](ivec2(0,0),ivec2(1,0),ivec2(0,1),ivec2(1,1),
        ivec2(-1,0),ivec2(-1,1),ivec2(2,0),ivec2(2,1),ivec2(0,-1),ivec2(1,-1),
        ivec2(0,2),ivec2(1,2),ivec2(-1,-1),ivec2(-1,2),ivec2(2,-1),ivec2(2,2));
    for(int i=0;i<16;i++){
        if(i==4 && count>=2)break;
        ivec2 p=base+offsets[i];
        if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,size)))continue;
        float z=loadReceiverPlane(p).w;
        if(z<=0.)continue;
        vec2 uv=(vec2(p)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec4 q=ViewFromClip*vec4(uv,z,1.);
        vec3 offset=q.xyz/q.w-center;
        float d2=dot(offset,offset);
        if(d2>=3.)continue;
        if(d2>1./256. && texelFetch(PenumbraSampler,p,0).r> -2048.){
            // Older backends mark a complex cell in gain.a without emitting a
            // footprint. Require an actual diagonal sheet in the same cell.
            if(d2>.25 || texelFetch(InSampler,p,0).a>=.5)continue;
            vec3 n=(vec4(loadReceiverPlane(p).xy,-1.,loadReceiverPlane(p).z)*ClipFromWorldVector).xyz;
            int orientation=receiverOrientation(n);
            if(orientation!=4 && orientation!=5)continue;
            vec3 world=transpose(mat3(ViewRotation))*center+ViewRotation[3].xyz;
            if(any(notEqual(floor(world),floor(world+transpose(mat3(ViewRotation))*offset))))continue;
        }
        vec3 gain=min(vec3(1.),decodeGain(texelFetch(InSampler,p,0).rgb));
        float weight=1./(.04+d2);
        squares+=gain*gain*weight;
        sum+=gain*weight;total+=weight;count++;
    }
    if(count<2)return vec3(1.);
    vec3 mean=sum/total;
    vec3 variance=max(vec3(0.),squares/total-mean*mean);
    vec3 tolerance=.06+.12*mean;
    vec3 disagreement=variance/(tolerance*tolerance);
    return mix(mean,vec3(1.),smoothstep(1.,4.,max(disagreement.r,max(disagreement.g,disagreement.b))));
}
#endif
// Opposing faces enclose a contact. At a convex silhouette the displacement
// has the opposite sign; the side's light must not leak onto the front.
vec4 contactEvidence(ivec2 base,ivec2 size,vec2 ndc,float depth,vec3 axis){
    vec4 view=ViewFromClip*vec4(ndc,depth,1.);
    vec3 center=transpose(mat3(ViewRotation))*(view.xyz/view.w);
    vec3 normal=-sign(dot(center,axis))*axis;
    vec3 sum=vec3(0.),low=vec3(1.),high=vec3(0.);
    float count=0.;
    for(int y=-1;y<=2;y++)for(int x=-1;x<=2;x++){
        ivec2 p=base+ivec2(x,y);
        if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,size)))continue;
        vec4 plane=loadReceiverPlane(p);
        if(plane.w<=0.)continue;
        vec2 uv=(vec2(p)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec4 q=ViewFromClip*vec4(uv,plane.w,1.);
        vec3 point=transpose(mat3(ViewRotation))*(q.xyz/q.w);
        vec3 delta=point-center;
        if(dot(delta,delta)>.25 || dot(normal,delta)<=0.)continue;
        vec3 n=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
        if(abs(dot(axis,n))>.001*length(n) || dot(point,n)*dot(delta,n)<=0.)continue;
        vec3 gain=decodeGain(texelFetch(InSampler,p,0).rgb);
        low=min(low,gain);high=max(high,gain);sum+=gain;count++;
    }
    if(count<2. || any(greaterThan(high-low,.06+.12*low)))return vec4(0.);
    return vec4(min(vec3(1.),sum/count),1.);
}
#if SUN_PENUMBRA && SHADOW_RECONSTRUCTION
// A frontmost step may be entirely between rays. Probe the wall at the
// back of the step, above its foot, where the ray footprint does not also
// span the seam. Do not combine different walls or extrapolate their light.
vec3 shelteredStep(vec2 ndc,float depth,ivec2 size){
    vec3 center=relativePoint(ndc,depth),pos=center+ViewRotation[3].xyz;
    if(abs(pos.y-round(pos.y))>.001)return vec3(1.);
    vec3 result=vec3(1.);
    for(int a=0;a<=2;a+=2){
        float boundary=round(pos[a]),offset=boundary-pos[a];
        if(abs(offset)>.35 || center[a]*offset<=0.)continue;
        vec3 site=center+vec3(0,.35,0);site[a]+=offset;
        vec4 clip=ClipFromWorldVector*vec4(site,1.);
        if(clip.w<=0.)continue;
        ivec2 extent=textureSize(DepthSampler,0);
        bool continuous=true;
        for(int h=0;h<2;h++){
            vec4 sampleClip=h==0?ClipFromWorldVector*vec4(site-vec3(0,.20,0),1.):clip;
            vec2 uv=sampleClip.xy/sampleClip.w*.5+.5;
            ivec2 pixel=ivec2(floor(uv*vec2(extent)));
            if(sampleClip.w<=0. || any(lessThan(pixel,ivec2(0)))||any(greaterThanEqual(pixel,extent))){continuous=false;break;}
            vec2 raster=(vec2(pixel)+.5)*2./vec2(extent)-1.;
            float z=texelFetch(DepthSampler,pixel,0).r;
            if(z<=0. || abs(relativePoint(raster,z)[a]-site[a])>.002){continuous=false;break;}
        }
        if(!continuous)continue;
        ivec2 first=ivec2(floor((clip.xy/clip.w*vec2(.5,-.5)+.5)*vec2(size)-.5));
        vec3 sum=vec3(0.),lo=vec3(1.),hi=vec3(0.);float count=0.;
        for(int j=0;j<2;j++)for(int i=0;i<2;i++){
            ivec2 q=first+ivec2(i,j);
            if(any(lessThan(q,ivec2(0)))||any(greaterThanEqual(q,size)))continue;
            vec4 plane=loadReceiverPlane(q);
            if(plane.w<=0.)continue;
            vec3 n=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
            if(abs(n[a])<.999*length(n))continue;
            vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
            vec3 point=relativePoint(uv,plane.w);
            vec3 delta=point-site;
            if(abs(delta[a])>.002 || dot(delta,delta)>.16 || point.y<=center.y)continue;
            vec3 gain=decodeGain(texelFetch(InSampler,q,0).rgb);
            lo=min(lo,gain);hi=max(hi,gain);sum+=gain;count++;
        }
        if(count>=2. && all(lessThan(hi,vec3(.6))) && all(lessThanEqual(hi-lo,.06+.12*lo)))
            result=min(result,sum/count);
    }
    return result;
}
#endif
// At grazing incidence a single step can lose every ray on its top.
// Project one block down. Require multiple matching, horizontal neighbours
// near the foot, with consistent attenuation and no direct light transfer.
vec3 stepAttenuation(vec2 ndc,float depth,ivec2 size){
    vec4 view=ViewFromClip*vec4(ndc,depth,1.);
    vec3 foot=transpose(mat3(ViewRotation))*(view.xyz/view.w)-vec3(0,1,0);
    vec4 clip=ClipFromWorldVector*vec4(foot,1.);
    if(clip.w<=0.)return vec3(1.);
    ivec2 base=ivec2(floor((clip.xy/clip.w*vec2(.5,-.5)+.5)*vec2(size)-.5));
    vec3 sum=vec3(0.),low=vec3(1.),high=vec3(0.);float count=0.;
    for(int y=-1;y<=2;y++)for(int x=-1;x<=2;x++){
        ivec2 p=base+ivec2(x,y);
        if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,size)))continue;
        vec4 plane=loadReceiverPlane(p);
        if(plane.w<=0.)continue;
        vec3 n=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
        if(abs(n.y)<.999*length(n))continue;
        vec2 uv=(vec2(p)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec4 q=ViewFromClip*vec4(uv,plane.w,1.);
        vec3 delta=transpose(mat3(ViewRotation))*(q.xyz/q.w)-foot;
        if(abs(delta.y)>.002 || dot(delta,delta)>1.)continue;
        vec3 gain=decodeGain(texelFetch(InSampler,p,0).rgb);
        low=min(low,gain);high=max(high,gain);sum+=gain;count++;
    }
    if(count<2. || any(greaterThan(high-low,.06+.12*low)))return vec3(1.);
    return min(vec3(1.),sum/count);
}
// A sub-texel face at a block corner can fall between *all* RT rays. Borrow
// only a common incident gain, never surface radiance, across a depth bracket.
vec3 cornerGain(ivec2 base, ivec2 size, vec2 ndc, float depth) {
    if(any(lessThan(base,ivec2(0))) || any(greaterThanEqual(base+1,size)))return vec3(1.);
    float nearZ=0.,farZ=1.;vec3 low=vec3(1e5),high=vec3(0.),sum=vec3(0.);
    // Require actual raster witnesses on opposite sides of the missing face.
    // This rejects an unrelated thin foreground object in front of both taps.
    ivec2 pixel=ivec2(gl_FragCoord.xy), extent=textureSize(DepthSampler,0);
    if(any(lessThan(pixel,ivec2(2)))||any(greaterThanEqual(pixel+2,extent)))return vec3(1.);
    vec2 stepNdc=2./vec2(extent);
    vec4 raster=vec4(texelFetchOffset(DepthSampler,pixel,0,ivec2(-1,0)).r,
                     texelFetchOffset(DepthSampler,pixel,0,ivec2(1,0)).r,
                     texelFetchOffset(DepthSampler,pixel,0,ivec2(0,-1)).r,
                     texelFetchOffset(DepthSampler,pixel,0,ivec2(0,1)).r);
    // A face two raster pixels wide can still fit between adjacent coarse rays.
    vec4 rim=vec4(texelFetchOffset(DepthSampler,pixel,0,ivec2(-2,0)).r,
                  texelFetchOffset(DepthSampler,pixel,0,ivec2(2,0)).r,
                  texelFetchOffset(DepthSampler,pixel,0,ivec2(0,-2)).r,
                  texelFetchOffset(DepthSampler,pixel,0,ivec2(0,2)).r);
    bvec4 witnessed=bvec4(false),outerWitness=bvec4(false);
    vec4 centerView=ViewFromClip*vec4(ndc,depth,1.);
    vec3 center=centerView.xyz/centerView.w;
    for(int i=0;i<4;i++){
        ivec2 p=base+ivec2(i%2,i/2);vec4 plane=loadReceiverPlane(p);
        float z=dot(plane.xyz,vec3(ndc,1));
        if(plane.w<=0.)return vec3(1.);
        vec2 tapNdc=(vec2(p)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec4 tapView=ViewFromClip*vec4(tapNdc,plane.w,1.);
        vec3 delta=tapView.xyz/tapView.w-center;
        if(dot(delta,delta)>1.)return vec3(1.); // at most one block in view space
        vec4 dz=vec4(-plane.x,plane.x,-plane.y,plane.y)*stepNdc.xxyy;
        float arithmetic=dot(abs(plane.xy),stepNdc)/128.;
        bvec4 hit=lessThanEqual(abs(z+dz-raster),max(vec4(1e-8),raster*2e-4+arithmetic));
        witnessed=bvec4(witnessed.x||hit.x,witnessed.y||hit.y,witnessed.z||hit.z,witnessed.w||hit.w);
        hit=lessThanEqual(abs(z+2.*dz-rim),max(vec4(1e-8),rim*2e-4+arithmetic));
        outerWitness=bvec4(outerWitness.x||hit.x,outerWitness.y||hit.y,outerWitness.z||hit.z,outerWitness.w||hit.w);
        vec4 sampleGain=texelFetch(InSampler,p,0);if(sampleGain.a<.75)return vec3(1.);
        vec3 g=decodeGain(sampleGain.rgb);low=min(low,g);high=max(high,g);sum+=g;
        nearZ=max(nearZ,z);farZ=min(farZ,z);
    }
    bool bracket=all(witnessed.xy)||all(witnessed.zw)||all(outerWitness.xy)||all(outerWitness.zw);
    if(!bracket || depth<farZ-depth*2e-4 || depth>nearZ+depth*2e-4 || any(greaterThan(high-low,.06+.12*low)))return vec3(1.);
    return sum*.25;
}

#endif
#if SUN_PENUMBRA
// Approximate the visible area of a uniform circular source clipped by an edge.
float sunDiskCoverage(float distance,float radius) {
    float x=clamp(distance/radius,-1.0,1.0);
    return .5+x*(.63661977-.13661977*x*x);
}
#if OPTICAL_DIFFUSE && SHADOW_RECONSTRUCTION
// A lamp one cell to the side and two behind a shelf shines around
// the back wall. Its centre is (.5,.5,-1.5) from the exposed corner.
// Both the side and the top see that edge at the same 3:1 slope.
vec3 shelfShadow(vec3 fallback,vec2 ndc,float depth,ivec2 size){
    vec3 ray=relativePoint(ndc,depth),pos=ray+ViewRotation[3].xyz;
    if(ray.y>=0. || abs(pos.y-round(pos.y))>.001)return fallback;
    ivec3 cell=faceCell(ndc,depth,2);
    vec3 centre=vec3(cell)+vec3(.5,1.,.5);
    ivec3 toward=ivec3(-sign(ray));
    ivec3 side=ivec3(toward.x,0,0),front=ivec3(0,0,toward.z);
    if(side.x==0 || front.z==0)return fallback;
    if(emitterKind(cell+ivec3(0,1,0)+side-2*front)!=3.){
        ivec3 swap=front;front=side;side=swap;
        if(emitterKind(cell+ivec3(0,1,0)+side-2*front)!=3.)return fallback;
    }
    vec3 wall=centre-.5*vec3(front);
    ivec2 extent=textureSize(DepthSampler,0);
    for(int j=1;j<=2;j++){
        vec4 clip=ClipFromWorldVector*vec4(wall+vec3(0,.25*float(j),0)-ViewRotation[3].xyz,1.);
        if(clip.w<=0.)return fallback;
        ivec2 p=ivec2(floor((clip.xy/clip.w*.5+.5)*vec2(extent)));
        if(any(lessThan(p,ivec2(0))) || any(greaterThanEqual(p,extent)))return fallback;
        float z=texelFetch(DepthSampler,p,0).r;
        vec2 m=texelFetch(ReceiverMotionSampler,p,0).rg;
        if(z<=0. || !staticReceiver(m) || m.y<=0. || receiverAxis(m)!=(front.x!=0?1:3))return fallback;
        vec2 uv=(vec2(p)+.5)*2./vec2(extent)-1.;
        if(abs(dot(relativePoint(uv,z)+ViewRotation[3].xyz-wall,vec3(front)))>.002)return fallback;
    }
    vec3 rim=centre+.5*vec3(side),corner=rim-.5*vec3(front);
    vec4 clip=ClipFromWorldVector*vec4(rim-ViewRotation[3].xyz,1.);
    if(clip.w<=0.)return fallback;
    ivec2 base=ivec2(floor((clip.xy/clip.w*vec2(.5,-.5)+.5)*vec2(size)-.5));
    vec3 lo[2],hi[2],sum[2];vec2 count=vec2(0.);
    for(int i=0;i<2;i++){lo[i]=vec3(1e5);hi[i]=sum[i]=vec3(0.);}
    for(int j=-1;j<=2;j++)for(int i=-1;i<=2;i++){
        ivec2 q=base+ivec2(i,j);
        if(any(lessThan(q,ivec2(0))) || any(greaterThanEqual(q,size)))continue;
        vec4 plane=loadReceiverPlane(q);
        if(plane.w<=0.)continue;
        vec3 normal=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
        bool top=abs(normal.y)>=.999*length(normal);
        if(!top && abs(dot(normal,vec3(side)))<.999*length(normal))continue;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec3 point=relativePoint(uv,plane.w)+ViewRotation[3].xyz;
        vec3 delta=point-corner;
        if(abs(top?delta.y:dot(delta,vec3(side)))>.001)continue;
        if(any(notEqual(faceCell(uv,plane.w,top?2:(side.x!=0?1:3)),cell)))continue;
        vec4 raw=texelFetch(InSampler,q,0);
        if(raw.a!=1. || any(notEqual(texelFetch(PenumbraSampler,q,0),vec4(top?-1.:0.,0,0,0))))return fallback;
        int group=dot(delta,vec3(front))+3.*(top?dot(delta,vec3(side)):delta.y)>0.?1:0;
        vec3 g=decodeGain(raw.rgb);
        lo[group]=min(lo[group],g);hi[group]=max(hi[group],g);sum[group]+=g;count[group]++;
    }
    if(min(count.x,count.y)==0. || any(lessThanEqual(lo[1]-hi[0],max(hi[0]-lo[0],hi[1]-lo[1]))))return fallback;
    int group=dot(pos-corner,vec3(front)+3.*vec3(side))>0.?1:0;
    return sum[group]/count[group];
}
// The top of an isolated 4/16-wide post is 1 block above the receiver,
// half a block below the torch centre. Its half-width projects to 3/8;
// the 1/16 emitter radius projects to 1/8 at the base. Only reconstruct
// when the original rays actually describe both sides of that shadow.
vec3 postPenumbra(vec3 fallback,ivec2 base,ivec2 size,vec2 ndc,float depth){
    vec3 ray=relativePoint(ndc,depth),pos=ray+ViewRotation[3].xyz;
    if(ray.y>=0. || abs(pos.y-round(pos.y))>.001)return fallback;
    vec2 local=fract(pos.xz)-.5;
    float edge=max(abs(local.x),abs(local.y))-.375;
    if(edge<=-.125)return fallback;
    ivec3 source=ivec3(floor(pos.x),round(pos.y)+1.,floor(pos.z));
    if(emitterKind(source)!=2.)return fallback;
    vec3 dark=vec3(-1.),lit=vec3(-1.);
    for(int y=-1;y<=2;y++)for(int x=-1;x<=2;x++){
        ivec2 q=base+ivec2(x,y);
        if(any(lessThan(q,ivec2(0))) || any(greaterThanEqual(q,size)))continue;
        if(sheetWeight(q,ndc,depth,vec3(0,1,0))<.999)continue;
        vec2 uv=(vec2(q)+.5)/vec2(size)*vec2(2.,-2.)+vec2(-1.,1.);
        vec2 offset=abs(relativePoint(uv,loadReceiverPlane(q).w).xz-ray.xz+local);
        float extent=max(offset.x,offset.y);
        if(extent>=.5)continue;
        if(any(notEqual(texelFetch(PenumbraSampler,q,0),vec4(-1,0,0,0))))return fallback;
        vec3 g=decodeGain(texelFetch(InSampler,q,0).rgb);
        bool visible=extent>.375;
        vec3 prior=visible?lit:dark;
        if(prior.r>=0. && any(notEqual(prior,g)))return fallback;
        if(visible)lit=g;else dark=g;
    }
    if(lit.r<0. || dark.r<0. || any(lessThanEqual(lit,dark)))return fallback;
    float coverage=sunDiskCoverage(edge,.125);
    return mix(dark,lit,smoothstep(0.,1.,coverage));
}
#endif
float penumbraDepth(ivec2 p,ivec2 size) {
    vec2 uv=(vec2(p)+.5)/vec2(size);
    return texture(DepthSampler,vec2(uv.x,1.0-uv.y)).r;
}
#if OPTICAL_DIFFUSE
bool secondaryReceiverGain(ivec2 anchor, vec4 packet, ivec2 dst, ivec2 size, ivec2 nativeSize, float depth, vec2 rasterNdc, out vec3 gain) {
    ivec2 first=(2*anchor*nativeSize+size-1)/(2*size), sub=dst-first;
    if(any(lessThan(sub,ivec2(0)))||any(greaterThan(sub,ivec2(2))))return false;
    if(packet.r<=-2048.) {
        if(receiverWeight(anchor,rasterNdc,depth)<=0.)return false;
        uvec4 fp=floatBitsToUint(abs(packet));
        uvec4 halves=(((fp>>23u)-112u)<<10u)|((fp>>13u)&1023u);
        uvec3 payload=(halves.yzw-0x400u)|(uvec3(lessThan(packet.yzw,vec3(0.)))<<14u);
        uint codes=(halves.x-0x6800u)|(payload.x<<12u);
        uint level=(codes>>uint(3*(sub.x+3*sub.y)))&7u;
        if(level==0u)return false;
        vec3 low=vec3(uvec3(payload.y,payload.y>>5u,payload.y>>10u)&31u)/15.5;
        vec3 high=vec3(uvec3(payload.z,payload.z>>5u,payload.z>>10u)&31u)/15.5;
        gain=mix(low,high,float(level-1u)/6.);
        // Five-bit endpoint quantization can round dim foliage channels to zero.
        // Preserve a small transfer floor so a valid cutout hit never erases raster color.
        gain=max(gain,vec3(1./31.));
        return true;
    }
    uint mask=uint(-packet.r-2.);
    if((mask & (1u<<uint(sub.x+3*sub.y)))==0u)return false;
    uint word=uint(packet.b)|(uint(packet.a)<<11u);
    vec3 normal=vec3(1.,0.,(word&(1u<<21u))!=0u?-1.:1.)*.7071067812;
    vec4 v=ViewFromClip*vec4(rasterNdc,depth,1.);
    float plane=dot(mat3(ViewRotation)*normal,v.xyz/v.w);
    // G is the half-float rest-plane offset, not a coarse depth tolerance.
    float halfUlp=exp2(floor(log2(max(abs(packet.g),exp2(-14.))))-11.);
    if(abs(plane-packet.g)>halfUlp+2.e-5)return false;
    gain=vec3(uvec3(word,word>>7u,word>>14u)&127u)*(2./127.);
    return true;
}
float cutoutFloor=0.;
// Only challenge a centre measurement on a demonstrably flat incident
// field. Use the producer's flatness tolerance and minimum support. A
// same-plane shadow boundary wins, even at a silhouette.
bool flatIncidentField(ivec2 cell,ivec2 size,vec2 ndc,float depth,vec3 primary){
    int witnesses=0;
    for(int j=-1;j<=1;j++)for(int i=-1;i<=1;i++){
        if(i==0 && j==0)continue;
        ivec2 q=cell+ivec2(i,j);
        if(any(lessThan(q,ivec2(0))) || any(greaterThanEqual(q,size)))continue;
        if(receiverWeight(q,ndc,depth)<=0.)continue;
        if(any(greaterThanEqual(abs(texelFetch(InSampler,q,0).rgb-primary),vec3(.025))))return false;
        witnesses++;
    }
    return witnesses>=3;
}
// Reconstruct one shadow-pixel footprint from display samples on the visible
// plane. A zero code is a hole in the packet, not a zero-light measurement.
float cutoutFootprint(ivec2 owner,vec2 displayPos,ivec2 size,ivec2 nativeSize,vec2 ndc,float depth,int ring,out vec3 gain,out bool twoSided){
    twoSided=false;
    vec4 squareSums=vec4(0.);
    vec3 sum=vec3(0.);float total=0.;
    float radius=3.*float(ring);
    vec4 sectors[4];for(int i=0;i<4;i++)sectors[i]=vec4(0.);
    for(int y=-ring;y<=ring;y++)for(int x=-ring;x<=ring;x++){
        ivec2 cell=owner+ivec2(x,y);
        if(any(lessThan(cell,ivec2(0)))||any(greaterThanEqual(cell,size)))continue;
        vec4 p=texelFetch(PenumbraSampler,cell,0);
        if(p.r> -2048. || receiverWeight(cell,ndc,depth)<=0.)continue;
        uvec4 fp=floatBitsToUint(abs(p));
        uvec4 halves=(((fp>>23u)-112u)<<10u)|((fp>>13u)&1023u);
        uvec3 payload=(halves.yzw-0x400u)|(uvec3(lessThan(p.yzw,vec3(0.)))<<14u);
        uint codes=(halves.x-0x6800u)|(payload.x<<12u);
        vec3 lo=vec3(uvec3(payload.y,payload.y>>5u,payload.y>>10u)&31u)/15.5;
        vec3 hi=vec3(uvec3(payload.z,payload.z>>5u,payload.z>>10u)&31u)/15.5;
        // The secondary packet can carry a valid mask but an impossible
        // endpoint. Recover only that endpoint from this cell's independent
        // primary ray, already certified on this plane. Keep its 5-bit scale
        // so switching between measurements does not pulse on a flat blade.
        bool badLo=any(lessThan(lo,vec3(cutoutFloor)));
        bool badHi=any(lessThan(hi,vec3(cutoutFloor)));
        // The central measurement also seeds coverage-only sites. Check
        // it against the primary footprint, never a lone sliver or hole.
        uint centre=(codes>>12u)&7u;
        bool checkCentre=cutoutFloor>0. && centre!=0u && (codes&~(7u<<12u))!=0u;
        if(badLo || badHi || checkCentre){
            vec3 primary=texelFetch(InSampler,cell,0).rgb;
            vec3 replacement=roundEven(primary*15.5)/15.5;
            vec3 delta=mix(lo,hi,(float(centre)-1.)/6.)-primary;
            // Allow one full 5-bit step. A chromatic change or a real
            // gradient must not be classified as a flat brightness conflict.
            bool conflict=all(lessThan(delta,vec3(-1./15.5))) || all(greaterThan(delta,vec3(1./15.5)));
            bool contradicted=checkCentre && conflict && flatIncidentField(cell,size,ndc,depth,primary);
            if(badLo || contradicted)lo=replacement;
            if(badHi || contradicted)hi=replacement;
        }
        ivec2 first=(2*cell*nativeSize+size-1)/(2*size);
        // Nine identical covered samples: sum the same separable tent in
        // two axes. Ring two still needs individual sector membership.
        if(ring==1 && codes==0x1249249u){
            vec2 d=vec2(first)+1.5-displayPos;
            vec2 taps=max(vec2(0.),1.-abs(d-1.)/3.)+max(vec2(0.),1.-abs(d)/3.)+max(vec2(0.),1.-abs(d+1.)/3.);
            float w=taps.x*taps.y;
            sum+=w*lo;total+=w;
            continue;
        }
        for(int bit=0;bit<9;bit++){
            uint level=(codes>>uint(bit*3))&7u;if(level==0u)continue;
            vec2 delta=abs(vec2(first+ivec2(bit%3,bit/3))+.5-displayPos);
            vec2 axis=max(vec2(0.),1.-delta/radius);float w=axis.x*axis.y;
            vec3 value=mix(lo,hi,float(level-1u)/6.);
            sum+=w*value;total+=w;
            if(ring==2){
                vec2 relative=vec2(first+ivec2(bit%3,bit/3))+.5-displayPos;
                int sector=int(relative.x>=0.)+2*int(relative.y>=0.);
                sectors[sector]+=vec4(value,1.)*w;
                squareSums[sector]+=dot(value,value)*w;
            }
        }
    }
    gain=sum/max(total,1.e-7);
    if(ring==2 && min(min(sectors[0].a,sectors[1].a),min(sectors[2].a,sectors[3].a))>.02){
        gain=vec3(0.);
        for(int i=0;i<4;i++)gain+=.25*sectors[i].rgb/sectors[i].a;
    }
    if(ring==2){
        float best=1.e20;
        for(int axis=0;axis<2;axis++){
            int other=axis==0?2:1;
            vec4 a=sectors[0]+sectors[other],b=sectors[3]+sectors[3-other];
            if(min(a.a,b.a)<1.)continue;
            vec3 low=a.rgb/a.a,high=b.rgb/b.a;
            float error=max(0.,(squareSums[0]+squareSums[other])/a.a-dot(low,low))
                       +max(0.,(squareSums[3]+squareSums[3-other])/b.a-dot(high,high));
            if(error<best && error<.0008 && dot(low-high,low-high)>.09){
                gain=.5*(low+high);best=error;twoSided=true;
            }
        }
    }
    if(total>0.)gain=max(gain,vec3(1./31.));
    return total;
}
#endif
vec3 softenSunEdge(vec3 factor,ivec2 anchor,vec4 evidence,vec2 samplePosition,ivec2 size,ivec2 nativeSize,float depth,vec2 rasterNdc) {
#if OPTICAL_DIFFUSE
    // Wind reprojection is continuous. A native display ray belongs to the
    // cell containing its pixel centre, which can differ from the contour cell.
    if(all(equal((nativeSize+2)/3,size))) {
        ivec2 dst=ivec2(floor((rasterNdc*vec2(.5,-.5)+.5)*vec2(nativeSize)));
        if(all(greaterThanEqual(dst,ivec2(0)))&&all(lessThan(dst,nativeSize))) {
            ivec2 owner=((2*dst+1)*size)/(2*nativeSize);
            vec4 packet=evidence;
            if(any(notEqual(owner,anchor)))packet=texelFetch(PenumbraSampler,owner,0);
            vec3 cutoutGain;
            if(packet.r<=-2048. || (abs(packet.r)<=1. && packet.g==0.)) {
                vec2 pos=(rasterNdc*vec2(.5,-.5)+.5)*vec2(nativeSize);
                bool twoSided=false;
                float support=cutoutFootprint(owner,pos,size,nativeSize,rasterNdc,depth,1,cutoutGain,twoSided);
                if(support>0.){
                    // Incomplete coverage at a cutout tip can leave only one lit
                    // side of a shadow. Extend on the same receiver plane only.
                    if(support<6.){
                        vec3 wide;
                        if(cutoutFootprint(owner,pos,size,nativeSize,rasterNdc,depth,2,wide,twoSided)>0.)
                            cutoutGain=twoSided?wide:mix(wide,cutoutGain,smoothstep(3.,6.,support));
                    }
                    PATH(13)
                    return cutoutGain;
                }
            }
            if(packet.r < -2. && secondaryReceiverGain(owner,packet,dst,size,nativeSize,depth,rasterNdc,cutoutGain)) {
                PATH(13)
                return cutoutGain;
            }
        }
    }
#endif
    // Legacy edge filtering still owns the continuous-coordinate contour.
    if(evidence.r < -2.||abs(evidence.r)==1.5)return factor;
#if OPTICAL_DIFFUSE
    if(evidence.r>=2.){
        // A footprint belongs to its own raster pixels, never to a neighboring
        // receiver. Decode finite normal half floats without a packing extension.
        PATH(1)
        if(any(notEqual((nativeSize+2)/3,size)))return factor;
        ivec2 dst=clamp(ivec2((rasterNdc*.5+.5)*vec2(nativeSize)),ivec2(0),nativeSize-1);dst.y=nativeSize.y-1-dst.y;
        ivec2 owner=((2*dst+1)*size)/(2*nativeSize);
        if(any(notEqual(owner,anchor)))return factor;
        ivec2 first=(2*anchor*nativeSize+size-1)/(2*size);
        ivec2 sub=dst-first;
        if(any(lessThan(sub,ivec2(0)))||any(greaterThan(sub,ivec2(2))))return factor;
        uvec4 fp=floatBitsToUint(abs(evidence));
        uvec4 code=(((fp>>23u)-112u)<<10u)|((fp>>13u)&1023u);
        if(evidence.g<0.){
            code-=uvec4(0x4000u,0x400u,0x400u,0x400u);
            uint rgb=code.x|((code.y&7u)<<13u);
            uvec3 rows=uvec3((code.y>>3u)|((code.z&3u)<<10u),
                (code.z>>2u)|((code.w&1u)<<11u),code.w>>1u);
            uint index=(rows[sub.y]>>uint(4*sub.x))&15u;
            PATH(2)
            if(index>9u)return factor;
            vec3 gain;
            if(index==9u) {
                // This payload is the direct gain traced at this exact display pixel.
                // Coarse receiver planes can miss a thin cutout that the pixel ray hit.
                gain=vec3(uvec3(rgb,rgb>>5u,rgb>>11u)&uvec3(31u,63u,31u))/vec3(31.,63.,31.);
                PATH(3)
                return gain;
            }
            // Neighbor-cell gains still require a receiver-depth match.
            float match=receiverWeight(anchor,rasterNdc,depth);
            if(match<=0.)return factor;
            gain=decodeGain(texelFetch(InSampler,anchor+ivec2(index%3u,index/3u)-1,0).rgb);
            PATH(4)
            return mix(factor,gain,match);
        }
        if(evidence.r>=32768.){
            code-=uvec4(0x7800u,0x400u,0x400u,0x400u);
            uint secondary=code.x&7u;if(secondary>=4u)secondary++;
            uint bit=1u<<uint(sub.x+3*sub.y);
            if((code.w&0x2000u)!=0u){
                uvec3 rows=uvec3((code.x>>3u)|((code.y&31u)<<7u),code.z,code.w&4095u);
                uint v=(rows[sub.y]>>uint(4*sub.x))&15u;
                PATH(5)
                if(v==15u)return factor;
                ivec2 plane=anchor;
                if(((code.y>>5u)&bit)!=0u)plane+=ivec2(secondary%3u,secondary/3u)-1;
                PATH(6)
                return mix(factor,vec3(float(v)/14.),receiverWeight(plane,rasterNdc,depth));
            }
            ivec2 plane=anchor;
            if(((code.y>>1u)&bit)!=0u)plane+=ivec2(secondary%3u,secondary/3u)-1;
            float match=receiverWeight(plane,rasterNdc,depth);if(match<=0.)return factor;
            uint a=(code.x>>3u)&15u,b=(code.x>>7u)|((code.y&1u)<<3u);
            vec3 lo=decodeGain(texelFetch(InSampler,anchor+ivec2(a%3u,a/3u)-1,0).rgb);
            vec3 hi=decodeGain(texelFetch(InSampler,anchor+ivec2(b%3u,b/3u)-1,0).rgb);
            uvec3 rows=uvec3((code.y>>10u)|((code.z&31u)<<4u),code.z>>5u,code.w);
            float t=float((rows[sub.y]>>uint(3*sub.x))&7u)/7.;
            PATH(7)
            return mix(factor,mix(lo,hi,t),match);
        }
        if(evidence.r>=8192.){
            code-=uvec4(0x7000u,0x400u,0x400u,0x400u);
            uint direction=code.x|((code.y&63u)<<11u);
            vec3 axis=vec3(uvec3(direction,direction>>6u,direction>>12u)&uvec3(63u,63u,31u))/vec3(31.,31.,15.)-1.;
            uvec3 rows=uvec3((code.y>>6u)|((code.z&15u)<<8u),(code.z>>4u)|((code.w&3u)<<10u),code.w>>2u);
            float weight=(float((rows[sub.y]>>uint(4*sub.x))&15u)-7.)/7.;
            vec3 exact=max(vec3(0.),decodeGain(texelFetch(InSampler,anchor,0).rgb)+axis*weight);
            PATH(8)
            return mix(factor,exact,receiverWeight(anchor,rasterNdc,depth));
        }
        if(evidence.r>=512.){
            code-=uvec4(0x6000u,0x400u,0x400u,0x400u);
            uvec3 rows=uvec3(code.x|((code.y&63u)<<12u),(code.y>>6u)|((code.z&1023u)<<8u),
                (code.z>>10u)|(code.w<<4u));
            float gain=float((rows[sub.y]>>uint(6*sub.x))&63u)/63.;
            // This compact payload stores one independently traced gain per display pixel.
            PATH(9)
            return vec3(gain);
        }
        code-=uvec4(0x4000u,0x400u,0x400u,0x400u);
        uint bit=1u<<uint(3*sub.y+sub.x);
        vec3 exact=decodeGain(texelFetch(InSampler,anchor,0).rgb);
        if(((code.x|code.y)&bit)!=0u){
            uint rgb=(code.x&bit)!=0u?(code.z<<4u)|(code.x>>9u):(code.w<<4u)|(code.y>>9u);
            exact=vec3(uvec3(rgb,rgb>>6u,rgb>>12u)&63u)/63.;
        }
        PATH(10)
        return mix(factor,exact,receiverWeight(anchor,rasterNdc,depth));
    }
#endif
    if(evidence.g<=-8.0){
        // Only certified per-emitter transitions carry a tap pair. Neither
        // the edge position nor the lit side is inferred from the gain colors.
        int pair=int(-evidence.g)-8,stepIndex=pair/9;
        ivec2 dark=anchor+ivec2(pair%3,(pair/3)%3)-ivec2(1);
        ivec2 step=stepIndex==0?ivec2(1,0):stepIndex==1?ivec2(-1,0):stepIndex==2?ivec2(0,1):ivec2(0,-1);
        ivec2 lit=dark+step;
#if OPTICAL_DIFFUSE
        float support=min(receiverWeight(anchor,rasterNdc,depth),min(receiverWeight(dark,rasterNdc,depth),receiverWeight(lit,rasterNdc,depth)));
        if(support<=0.0)return factor;
#else
        float z0=penumbraDepth(dark,size),z1=penumbraDepth(lit,size);
        if(min(z0,z1)<=0.0||max(abs(z0-depth),abs(z1-depth))>.03*depth)return factor;
        float support=1.0;
#endif
        float r=length(evidence.ba);vec2 axis=evidence.ba/r;
        float dist=r-3.0+dot(samplePosition-vec2(anchor),axis);
        float covered=lineCoverage(dist,abs(axis)*vec2(size)/vec2(nativeSize));
        float radius=1.5*fract(-evidence.g);
        vec2 footprint=abs(axis)*vec2(size)/vec2(nativeSize);
        float pixelRadius=.5*(footprint.x+footprint.y);
        if(radius>pixelRadius)covered=mix(covered,sunDiskCoverage(dist,radius),smoothstep(pixelRadius,2.*pixelRadius,radius));
        vec3 a=decodeGain(texelFetch(InSampler,dark,0).rgb),b=decodeGain(texelFetch(InSampler,lit,0).rgb);
        PATH(11)
        return mix(factor,mix(a,b,covered),support);
    }
    float encodedLength=length(evidence.ba);
    if(evidence.g==0.0||encodedLength<4.0-0.015)return factor;
    vec2 axis=evidence.ba*(evidence.r/encodedLength);
    float centerDistance=evidence.r*(encodedLength-4.0);
    float distance=centerDistance+dot(samplePosition-vec2(anchor),axis);
    float pixelRadius=.5*dot(abs(axis),vec2(size)/vec2(nativeSize));
    bool geometric=evidence.g<0.0;
    float radius=geometric?max(0.0,-evidence.g-1.0):evidence.g;
    if(geometric){if(abs(distance)>max(radius+pixelRadius,1.42))return factor;}
    else if(radius<=pixelRadius||abs(distance)>=radius)return factor;
    vec2 boundary=samplePosition-axis*distance;
    ivec2 step=abs(axis.x)>=abs(axis.y)?ivec2(int(sign(axis.x)),0):ivec2(0,int(sign(axis.y)));
    ivec2 dark=ivec2(floor(boundary+.5));
    if(dot(vec2(dark)-boundary,axis)>=0.0) dark-=step;
    ivec2 lit=dark+step;
    if(any(lessThan(min(dark,lit),ivec2(0)))||any(greaterThanEqual(max(dark,lit),size)))return factor;
    float darkState=texelFetch(PenumbraSampler,dark,0).r;
    if(darkState < -2. || darkState>=0. || texelFetch(PenumbraSampler,lit,0).r<=0.)return factor;
#if OPTICAL_DIFFUSE
    float receiverSupport=min(receiverWeight(anchor,rasterNdc,depth),
        min(receiverWeight(dark,rasterNdc,depth),receiverWeight(lit,rasterNdc,depth)));
    if(receiverSupport<=0.0)return factor;
#else
    float z0=penumbraDepth(dark,size),z1=penumbraDepth(lit,size);
    if(min(z0,z1)<=0.0||max(abs(z0-depth),abs(z1-depth))>.03*depth)return factor;
#endif
    vec3 darkGain=decodeGain(texelFetch(InSampler,dark,0).rgb);
    vec3 litGain=decodeGain(texelFetch(InSampler,lit,0).rgb);
    if(any(lessThan(litGain-darkGain,vec3(-.015)))||dot(litGain-darkGain,vec3(.2126,.7152,.0722))<=.003)return factor;
    float coverage=radius>0.0?sunDiskCoverage(distance,radius):float(distance>=0.0);
    float weight=smoothstep(pixelRadius,pixelRadius+.25,radius);
    if(geometric){
        float pixelCoverage=lineCoverage(distance,abs(axis)*vec2(size)/vec2(nativeSize));
        coverage=mix(pixelCoverage,coverage,smoothstep(pixelRadius,2.0*pixelRadius,radius));
        weight=1.0;
    }else weight*=1.0-smoothstep(max(0.0,radius-.5),radius,abs(distance));
#if OPTICAL_DIFFUSE
    weight*=receiverSupport;
#endif
    PATH(12)
    return mix(factor,mix(darkGain,litGain,coverage),weight);
}
#endif
vec3 addedRadiance(vec3 specular, vec3 indirect,out float shelter) {
    shelter=0.;
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
    vec4 material = texelFetch(ReceiverMaterialSampler,ivec2(gl_FragCoord.xy),0);
    vec3 albedo = material.rgb * material.rgb;
    // Emission belongs to this raster texel, not to the downsampled incident light or its gain.
    int response=int(round(material.a*255.));
    shelter=float(response>>4)/15.;
    indirect = albedo * (indirect + float(response&15)/15.);
#endif
#if DIRECTIONAL_SPECULAR
    const float MAX_LINEAR_REFLECTION=.12;
    vec3 reflection=clamp(specular,vec3(0.0),vec3(MAX_LINEAR_REFLECTION));
    indirect += reflection;
#endif
    return indirect;
}
vec3 displaySpecularDiagnostic(vec3 specular) {
    vec3 compressed=max(specular,vec3(0.0))/(vec3(0.15)+max(specular,vec3(0.0)));
    return mix(compressed*12.92,1.055*pow(compressed,vec3(1.0/2.4))-.055,greaterThan(compressed,vec3(.0031308)));
}
vec3 lightRasterReceiver(vec3 raster, vec3 gain, vec3 specular, vec3 indirect, vec2 ndc, float depth) {
    float shelter;
    vec3 added = addedRadiance(specular, indirect,shelter);
    if (FogAirExtinction <= 0.0) {
        vec3 diffuse = raster * gain;
        return any(greaterThan(added, vec3(0))) ? linear_to_srgb(srgb_to_linear(diffuse) + added) : diffuse;
    }
    if (shelter==0. && all(equal(gain, vec3(1))) && all(equal(added, vec3(0)))) return raster;
    vec4 v = ViewFromClip * vec4(ndc, depth, 1.0);
    vec3 pos = transpose(mat3(ViewRotation)) * (v.xyz / v.w);
    float edge = linear_fog_value(fog_cylindrical_distance(pos), FogRenderDistanceStart, FogRenderDistanceEnd) * FogColor.a;
    float t = air_transmission(length(pos));
    if (edge >= 1.0 || t < 1e-5) return raster;
    // Remove the display-space edge first. The lighting delta then acts only on transmitted surface radiance.
    vec3 throughAir = (raster - edge * FogColor.rgb) / (1.0 - edge);
    vec3 observed = srgb_to_linear(throughAir);
    vec3 delta = added;
    if (any(notEqual(gain, vec3(1)))) {
        vec3 surface = max((observed - (1.0 - t) * FogAirMedium.rgb) / t, vec3(0));
        delta += srgb_to_linear(linear_to_srgb(surface) * gain) - surface;
    }
    // The raster already contains the eye's air. A roofed receiver sees less sky
    // illuminating that segment. Remove only in-scattering, never surface light or extinction.
    vec3 shelteredAir=FogAirMedium.rgb*((1.-t)*(.93*shelter));
    return mix(linear_to_srgb(max(observed + t * delta-shelteredAir, vec3(0))), FogColor.rgb, edge);
}
#if RECEIVER_TRACE
vec4 traceOutput(vec3 gain,vec3 base,float weight){
#if RECEIVER_TRACE == 1
    return vec4(base,weight);
#elif RECEIVER_TRACE == 2
    return vec4(gain,tracePath);
#elif RECEIVER_TRACE == 3
    return traceTaps;
#elif RECEIVER_TRACE == 4
    return traceRing;
#else
    if(ProbePlane==1.)return probeGrid;
    if(ProbePlane==2.)return probeScreen;
    if(ProbePlane==3.)return probeR;
    if(ProbePlane==4.)return probeG;
    if(ProbePlane==5.)return probeB;
    if(ProbePlane==6.)return probeBilinear;
    if(ProbePlane==7.)return probeMatch;
    if(ProbePlane==8.)return probeWeighted;
    if(ProbePlane==9.)return probeEdge;
    if(ProbePlane==10.)return probeLight;
    if(ProbePlane==11.)return probeSpecular;
    if(ProbePlane==12.)return probeIndirect;
    return traceAnchor;
#endif
}
#endif
#ifdef WORLD_OCCLUSION
#moj_import <mcvulkanrt:world_occlusion.glsl>
#endif
void main() {
    // Minecraft uses reverse depth: untouched sky has zero depth.
    float centerDepth = texture(DepthSampler, texCoord).r;
    if (centerDepth <= 0.0) discard;
    ivec2 maskSize = textureSize(InSampler, 0), nativeSize = textureSize(DepthSampler, 0);
    vec2 maskUv = vec2(texCoord.x, 1.0-texCoord.y);
    vec3 nativeColor=texelFetch(NativeSampler,ivec2(gl_FragCoord.xy),0).rgb,specular=vec3(0.0);
    vec3 indirect=vec3(0.0);
#ifdef INLINE_RECEIVER_PLANE
    const bool sameSize=true;
#else
    bool sameSize=all(equal(maskSize,nativeSize));
#endif
    vec2 rasterNdc=texCoord*2.0-1.0;
    vec2 visibleNdc=rasterNdc; float visibleDepth=centerDepth;
#if OPTICAL_DIFFUSE
    // RT sees the rest mesh. Undo the visible fragment's interpolated vertex
    // displacement before choosing taps AND comparing receiver planes.
    vec4 receiverPacket=texelFetch(ReceiverMotionSampler,ivec2(gl_FragCoord.xy),0);
    vec2 geometry=receiverPacket.rg;
    bool cutout=geometry.y<0.;
    int faceAxis=receiverAxis(geometry);
    bool crossed=cutout && (faceAxis==4 || faceAxis==5);
    bool solidFace=!cutout && faceAxis>=1 && faceAxis<=3;
#ifdef WORLD_OCCLUSION
    vec3 sheet=receiverNormal(faceAxis);
#else
    vec3 sheet=crossed || solidFace ? receiverNormal(faceAxis) : vec3(0.);
#endif
#if SUN_PENUMBRA
    cutoutFloor=openSkyCutout(geometry)?OpenSkyGainFloor:0.;
#endif
    vec2 shift=receiverOffset(geometry);
    if(any(notEqual(shift,vec2(0.)))) {
        vec4 clip=vec4(rasterNdc,centerDepth,1.);
        float invW=(ViewFromClip*clip).w;
        clip-=(ClipFromWorldVector*vec4(shift.x,0.,shift.y,0.))*invW;
        rasterNdc=clip.xy/clip.w;
        centerDepth=clip.z/clip.w;
        maskUv=clamp(rasterNdc*vec2(.5,-.5)+.5, .5/vec2(nativeSize),1.-.5/vec2(nativeSize));
    }
#endif
#if SUN_PENUMBRA
    // A planar fit is already stored on both sides of the edge. Point-select
    // on the correct receiver instead of mixing parameters across edges.
    ivec2 sunAnchor=clamp(ivec2(maskUv*vec2(maskSize)),ivec2(0),maskSize-1);
    vec4 sunEvidence=texelFetch(PenumbraSampler,sunAnchor,0);
    vec2 sunSample=maskUv*vec2(maskSize)-vec2(.5);
#endif
#if RECEIVER_TRACE == 5
    probeGrid=vec4(maskUv*vec2(maskSize)-.5,vec2(maskSize));
    probeScreen=vec4(gl_FragCoord.xy,visibleDepth,centerDepth);
#endif
#ifndef WORLD_OCCLUSION
    if (sameSize) {
#if OPTICAL_DIFFUSE
        ivec2 point=ivec2(maskUv*vec2(maskSize));
        float match=receiverWeight(point,rasterNdc,centerDepth);
        ivec2 inner=clamp(point,ivec2(0),maskSize-1);
        indirect=texelFetch(IndirectSampler,inner,0).rgb*match;
#else
        float match=1.0;
#endif
#if DIRECTIONAL_SPECULAR
        vec4 reflection=texture(SpecularSampler,maskUv);
        specular=reflection.rgb*(reflection.a*match);
#endif
#if DEBUG_SPECULAR
        fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
        return;
#endif
        vec3 gain=mix(vec3(1.0),decodeGain(texture(InSampler,maskUv).rgb),match);
#if RECEIVER_TRACE
        vec3 baseGain=gain;
        traceTaps.x=match;traceRing.x=match;traceAnchor=vec4(vec2(point),float(match>0.),match);
#endif
#if SUN_PENUMBRA
        gain=softenSunEdge(gain,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth,rasterNdc);
#endif
#if RECEIVER_TRACE
        #if RECEIVER_TRACE == 5
        vec3 raw=decodeGain(texelFetch(InSampler,inner,0).rgb);
        probeGrid.xy=vec2(inner);probeR.x=raw.r;probeG.x=raw.g;probeB.x=raw.b;
        probeBilinear.x=1.;probeMatch.x=match;probeWeighted=vec4(baseGain,match);
        probeSpecular=vec4(specular,0.);probeIndirect=vec4(indirect,0.);
        probeLight=vec4(lightRasterReceiver(nativeColor,gain,specular,indirect,visibleNdc,visibleDepth),1.);
        #endif
        fragColor=traceOutput(gain,baseGain,match);
        return;
#endif
        fragColor = vec4(lightRasterReceiver(nativeColor,gain,specular,indirect,visibleNdc,visibleDepth),1.0);
        return;
    }
#endif
    vec2 samplePosition = maskUv * vec2(maskSize) - vec2(0.5);
    ivec2 base = ivec2(floor(samplePosition));
    vec2 fraction = fract(samplePosition);
    vec3 factor;
#if RECEIVER_TRACE
    vec3 baseGain;
#endif
#ifdef WORLD_OCCLUSION
    vec3 worldRay=relativePoint(visibleNdc,visibleDepth);
    vec3 physicalNormal=cross(dFdxFine(worldRay),dFdyFine(worldRay));
    vec3 facing=dot(sheet,sheet)>0.?sheet:normalize(physicalNormal);
    if(dot(facing,worldRay)>0.)facing=-facing;
#endif
    vec3 sum=vec3(0.0); float weights=0.0,indirectWeights=0.0;
#if OPTICAL_DIFFUSE && SUN_PENUMBRA
    float bestContourWeight=0.;ivec2 receiverAnchor=sunAnchor;
    bool hasOwner=false;
    float foreignWeight=0.;vec3 foreignGain=vec3(0.);
    float emitterWeight=0.;vec3 emitterGain=vec3(0.);
    bool segments=false, outsideEmitter=false;
    DirectFootprint footprint=DirectFootprint(vec4(0.),vec4(0.),0);
#endif
#if !OPTICAL_DIFFUSE
    vec3 nearest=vec3(1.0); float bestDifference=1.0e20;
#endif
#if DIRECTIONAL_SPECULAR
    float specularWeights=0.0;
#endif
#if SHADOW_RECONSTRUCTION
    vec3 low=vec3(1e20),high=vec3(-1e20),line=vec3(0.0);float lineDistance=1e20;
    float stableDistance=0.,stableWeight=0.;
#endif
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        ivec2 p = clamp(base+ivec2(x,y), ivec2(0), maskSize-ivec2(1));
        vec2 axis = mix(vec2(1.0)-fraction, fraction, vec2(x,y));
        float bilinear=axis.x*axis.y;
#if OPTICAL_DIFFUSE
        // All planes come from the RT receiver. Raster depth at the tap can
        // belong to a different surface (e.g. a cutout or a thin silhouette).
#ifdef WORLD_OCCLUSION
        float match;
        if(fieldControl.z>0.){
            vec2 uv=(vec2(p)+.5)/vec2(maskSize);
            float d=textureLod(DepthSampler,vec2(uv.x,1.-uv.y),0.).r;
            float relative=abs(d-centerDepth)/max(d,centerDepth);
            match=relative<.03?exp2(-64.*relative):0.;
        }else match=sheetWeight(p,rasterNdc,centerDepth,sheet);
#else
        float match=sheetWeight(p,rasterNdc,centerDepth,sheet);
#endif
        float weight=bilinear*match;
#if RECEIVER_TRACE
        traceTaps[2*y+x]=weight;
        #if RECEIVER_TRACE == 5
        int k=2*y+x;
        vec3 raw=decodeGain(texelFetch(InSampler,p,0).rgb);
        probeR[k]=raw.r;probeG[k]=raw.g;probeB[k]=raw.b;
        probeBilinear[k]=bilinear;probeMatch[k]=match;
        #endif
#endif
        if(weight<=0.0) continue;
#if SUN_PENUMBRA
        if(all(equal(p,sunAnchor)))hasOwner=true;
        if(weight>bestContourWeight){bestContourWeight=weight;receiverAnchor=p;}
#endif
        float indirectWeight=weight;
#ifdef WORLD_OCCLUSION
        if(fieldControl.z==0.)
#endif
        {indirect+=texelFetch(IndirectSampler,p,0).rgb*indirectWeight;indirectWeights+=indirectWeight;}
#ifdef WORLD_OCCLUSION
        weights+=weight;
#if DIRECTIONAL_SPECULAR
        vec4 reflection=texelFetch(SpecularSampler,p,0);
        specular+=reflection.rgb*(reflection.a*weight);specularWeights+=weight;
#endif
#else
        vec3 factor=decodeGain(texelFetch(InSampler,p,0).rgb);
#if SHADOW_RECONSTRUCTION
#if SUN_PENUMBRA
        if(solidFace && faceAxis!=2 && all(equal(p,sunAnchor)) && sunEvidence.r==0.)
            factor=silhouetteGain(factor,p,maskSize,rasterNdc,centerDepth,faceAxis);
#endif
        low=min(low,factor);high=max(high,factor);
        vec4 edge=texelFetch(ReconstructionSampler,p,0);
        if(edge.a>0.0) {
            float distance=dot(edge.xy,samplePosition-vec2(p))+edge.z;
            if(stableWeight==0. || (dot(line.xy,edge.xy)>.98&&abs(line.z-distance)<.5)) {
                stableDistance+=distance*bilinear;stableWeight+=bilinear;
            }
            if(abs(distance)<lineDistance) {
                lineDistance=abs(distance);line=vec3(edge.xy,distance);
            }
        }
#endif
#if SUN_PENUMBRA
        // A cell containing distinct display samples is not a bilinear tap for
        // adjacent cells. Exclude its gain only; indirect light, specular and
        // receiver support still use the normal reconstruction weights.
        if(sunEvidence.r<2.){
            vec4 packet=all(equal(p,sunAnchor))?sunEvidence:texelFetch(PenumbraSampler,p,0);
            if(solidFace)recordDirectTap(footprint,2*y+x,match,packet);
            segments=segments||abs(packet.r)==1.5;
            bool foreign=packet.r>=2.;
            if(packet.r==0.&&packet.g<=-5.&&packet.g>=-7.){
                if(onEmitterFace(packet,p,maskSize,rasterNdc,centerDepth)){
                    emitterWeight+=weight;emitterGain+=factor*weight;
                }else if(!cutout){
                    foreign=true;outsideEmitter=true;
                }
            }
            if(foreign){foreignWeight+=weight;foreignGain+=factor*weight;}
        }
#endif
#endif
#else
        vec2 uv = (vec2(p)+vec2(0.5))/vec2(maskSize);
        uv.y = 1.0-uv.y;
        float depth = texture(DepthSampler, uv).r;
        if (depth <= 0.0) continue;
        float difference = abs(depth-centerDepth)/max(depth, centerDepth);
#if SHADOW_RECONSTRUCTION
        vec4 reconstruction=texelFetch(ReconstructionSampler,p,0);
        vec3 factor=reconstruction.a>0.0?decodeGain(texelFetch(InSampler,p,0).rgb):reconstruction.rgb;
        if(difference<.03){low=min(low,factor);high=max(high,factor);}
        if(reconstruction.a>0.0 && difference<.03) {
            float distance=dot(reconstruction.xy,samplePosition-vec2(p))+reconstruction.z;
            if(stableWeight==0. || (dot(line.xy,reconstruction.xy)>.98&&abs(line.z-distance)<.5)) {
                stableDistance+=distance*bilinear;stableWeight+=bilinear;
            }
            if(abs(distance)<lineDistance) {
                lineDistance=abs(distance);line=vec3(reconstruction.xy,distance);
            }
        }
#else
        vec3 factor = decodeGain(texelFetch(InSampler, p, 0).rgb);
#endif
        if (difference < bestDifference) { bestDifference = difference; nearest = factor; }
        float weight = bilinear*exp2(-64.0*difference);
#endif
#ifndef WORLD_OCCLUSION
        sum += factor*weight; weights += weight;
#if DIRECTIONAL_SPECULAR
#if !OPTICAL_DIFFUSE
        if(difference<.03){
#endif
            vec4 reflection=texelFetch(SpecularSampler,p,0);
            specular+=reflection.rgb*(reflection.a*weight);specularWeights+=weight;
#if !OPTICAL_DIFFUSE
        }
#endif
#endif
#endif
    }
#if OPTICAL_DIFFUSE
    // Tiny amounts of valid support fade to neutral instead of flashing to a
    // full-strength sample as it enters/leaves the reconstruction footprint.
    float support=smoothstep(0.0,.4,weights);
    indirect*=support/max(indirectWeights,1e-6);
#ifdef WORLD_OCCLUSION
    Surface surface=surfaceAt(visibleNdc,visibleDepth,facing,nativeSize);
    factor=worldDirect(surface,receiverPacket.ba);
#if RECEIVER_TRACE
    baseGain=factor;
#if RECEIVER_TRACE == 5
    probeWeighted=vec4(factor,weights);
#endif
#endif
#else
    float normalization=support/max(weights,1e-6);
    factor=vec3(1.0-support)+sum*normalization;
#if SUN_PENUMBRA
    bool measuredDirect=false;
    if(solidFace && segments && footprint.mask!=15 && !outsideEmitter && foreignWeight==0. && emitterWeight==0.){
        vec4 basis=directBasis(footprint,fraction,vec2(maskSize)/vec2(nativeSize),
                               rasterNdc,centerDepth,vec2(maskSize),faceAxis);
        measuredDirect=any(greaterThan(basis,vec4(0.)));
        if(measuredDirect){
            factor=vec3(0.);
            for(int i=0;i<4;i++)if(basis[i]>0.){
                ivec2 p=clamp(base+ivec2(i&1,i>>1),ivec2(0),maskSize-1);
                factor+=basis[i]*decodeGain(texelFetch(InSampler,p,0).rgb);
            }
            PATH(27)
#if RECEIVER_TRACE
            traceTaps=basis;
#endif
        }
    }
#endif
#if RECEIVER_TRACE == 5
    probeWeighted=vec4(factor,weights);
#endif
#if SUN_PENUMBRA
    if(hasOwner&&!outsideEmitter&&foreignWeight>0.&&weights-foreignWeight>1.e-5)
        factor=vec3(1.0-support)+(sum-foreignGain)*(support/(weights-foreignWeight));
#endif
    // Normalize with the edge-aware luminance weights rather than receiver
    // support. The denominator is accumulated separately to avoid frame-rate
    // or sub-pixel camera motion changing caustic brightness.
    // A thin silhouette can hide every coarse tap while leaving parts of
    // the surface visible. Recover direct light from the surrounding ring,
    // using the same plane test; never borrow the foreground or widen flux.
#if RECEIVER_TRACE
    traceRing.x=support;
#endif
#if SHADOW_RECONSTRUCTION && SUN_PENUMBRA
    vec3 edgeLow=low,edgeHigh=high;
#endif
    if(weights<.4
#if SUN_PENUMBRA
            && !measuredDirect
#endif
    ){
        vec3 outer=vec3(0.0);float outerWeight=0.0;
        for(int y=-1;y<=2;++y)for(int x=-1;x<=2;++x){
            // A narrow sheet or rod can have just one valid tap. Retain it
            // in the recovery footprint as it crosses the bilinear boundary.
            if(!crossed && !solidFace && x>=0&&x<=1&&y>=0&&y<=1)continue;
            ivec2 p=base+ivec2(x,y);
            if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,maskSize)))continue;
#if SUN_PENUMBRA
            vec4 packet=texelFetch(PenumbraSampler,p,0);
            // A coplanar luminous face is not a lit sample of the receiver
            // behind it. Never let the sparse receiver fallback borrow it.
            if(packet.r==0.&&packet.g<=-5.&&packet.g>=-7.)continue;
#endif
            vec2 distance=abs(vec2(x,y)-fraction);
            vec2 kernel=max(vec2(1.0)-.5*distance,vec2(0.0));
            float w=kernel.x*kernel.y*sheetWeight(p,rasterNdc,centerDepth,sheet);
            if(w<=0.0)continue;
            vec3 ringGain=decodeGain(texelFetch(InSampler,p,0).rgb);
#if SHADOW_RECONSTRUCTION && SUN_PENUMBRA
            if(solidFace && faceAxis!=2){edgeLow=min(edgeLow,ringGain);edgeHigh=max(edgeHigh,ringGain);}
#endif
            outer+=ringGain*w;
            outerWeight+=w;
        }
        // A centre ray stopped on the front mask. A remote sample on the
        // exposed sheet behind it cannot describe this gap's direct gain.
        if(crossed && staticReceiver(geometry) && weights==0. && outerWeight>0. &&
           foregroundGap(base,maskSize,nativeSize,rasterNdc,centerDepth))outer=vec3(outerWeight);
        float recovered=(1.0-support)*smoothstep(0.0,.18,outerWeight);
        factor+=(outer/max(outerWeight,1e-6)-vec3(1.0))*recovered;
        float missing=1.-support-recovered;
        if(solidFace && missing>.001 && outerWeight>1.e-5){
            factor+=missing*(outer/outerWeight-vec3(1.));
            missing=0.;
        }
        if(cutout && missing>.001){
            // A visible cutout, moving or static, can fall between grid centres. Low
            // spatial weight is not evidence that the receiver is fully lit.
            vec3 local=sum+outer;
            float valid=weights+outerWeight;
            // Follow the projected vertical through a slit instead of expanding a
            // square across the occluder. Side taps allow the slit to open up.
            // The plane test still runs at the original, unshifted receiver.
            int axis=faceAxis;
            bool vertical=axis==1 || axis==3 || axis==4 || axis==5;
            vec4 up=ClipFromWorldVector[1];
            vec2 along=(up.xy-rasterNdc*up.w)*vec2(maskSize)*vec2(1.,-1.);
            float scale=max(abs(along.x),abs(along.y));
            along=scale>1.e-5 ? along/scale : vec2(0.,1.);
            vec2 across=vec2(-along.y,along.x);
            vec3 expected=receiverNormal(axis);
            float invW=(ViewFromClip*vec4(rasterNdc,centerDepth,1.)).w;
            // At grazing angles the visible strip can be diagonal as well as
            // vertical. Only crossed sheets with no nearby support need it.
            int lastRing=crossed?7:(vertical?2:4);
            bool checking=false;
            vec3 savedGain=vec3(0.);
            float savedWeight=0.;
            for(int ring=2;ring<=lastRing && valid<.01;++ring){
                int samples=0;
                ivec2 singleTap=ivec2(0);
                bool unresolved=false;
                vec3 ringMin=vec3(1e10),ringMax=vec3(-1e10);
                for(int side=0;side<4;++side)for(int k=-ring;k<=ring;++k){
                    ivec2 off=side==0?ivec2(k,-ring):side==1?ivec2(ring+1,k):side==2?ivec2(1-k,ring+1):ivec2(-ring,1-k);
                    ivec2 p=base+off;
                    if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,maskSize)))continue;
                    float w=sheetWeight(p,rasterNdc,centerDepth,sheet)/(1.+dot(vec2(off)-fraction,vec2(off)-fraction));
                    if(w<=0.)continue;
                    // A nearly edge-on blade can project into a diagonal slit. Its
                    // nearest valid tap need not lie on the projected vertical.
                    if(crossed && ring>2){
                        vec2 uv=(vec2(p)+.5)/vec2(maskSize)*vec2(2.,-2.)+vec2(-1.,1.);
                        vec4 q=ViewFromClip*vec4(uv,loadReceiverPlane(p).w,1.);
                        vec4 v=ViewFromClip*vec4(rasterNdc,centerDepth,1.);
                        vec3 delta=q.xyz/q.w-v.xyz/v.w;
                        // A blade can span a block diagonal. Fade the evidence
                        // instead of dropping its entire shadow at half a block.
                        w*=1.-smoothstep(.25,1.,dot(delta,delta));
                    }
                    if(w<=0.)continue;
                    vec4 raw=texelFetch(InSampler,p,0);
                    vec3 g=decodeGain(raw.rgb);
                    valid+=w;local+=g*w;
                    samples++;singleTap=p;unresolved=unresolved || raw.a==0.;
                    if(checking){ringMin=min(ringMin,g);ringMax=max(ringMax,g);}
                }
                if(checking){
                    // The next ring must form one group distinctly separated
                    // from the hidden observation. Otherwise keep that ray.
                    vec3 prior=savedGain/savedWeight,spread=ringMax-ringMin;
                    if(samples<2 || unresolved || valid<.01 ||
                       !(all(greaterThan(ringMin-prior,spread)) || all(greaterThan(prior-ringMax,spread)))){
                        local=savedGain;valid=savedWeight;
                    }
                    break;
                }
                if(crossed && staticReceiver(geometry) && weights+outerWeight==0. && ring==2 &&
                   samples==1 && unresolved && valid>=.01 && hiddenByCrossing(singleTap,maskSize,nativeSize,axis)){
                    savedWeight=valid;savedGain=local;checking=true;
                    valid=0.;local=vec3(0.);
                }
            }
            if(vertical && valid<.01){
                const float ranges[5]=float[5](4.,6.,9.,12.,16.);
                for(int r=0;r<5 && valid<.01;r++){
                    float reach=ranges[r];
                    // Never carry an estimate along more than half a block.
                    if(reach>scale*invW*.25)break;
                    for(int signum=-1;signum<=1;signum+=2)for(int side=-1;side<=1;side++){
                        vec2 offset=float(signum)*reach*along+float(side)*across*max(1.,reach*.125);
                        // Reproject the search site, not a rounded representative.
                        // Each neighbour must independently belong to this blade.
                        vec2 site=samplePosition+offset;
                        ivec2 first=ivec2(floor(crossed?site:site+.5));
                        for(int i=0;i<(crossed?4:1);i++){
                            ivec2 p=first+ivec2(i%2,i/2);
                            if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,maskSize)))continue;
                            float w=sheetWeight(p,rasterNdc,centerDepth,expected);
                            if(w<=0.)continue;
                            vec2 coverage=1.-abs(site-vec2(p));
                            if(crossed)w*=coverage.x*coverage.y;
                            w/=1.+abs(float(side));
                            valid+=w;local+=decodeGain(texelFetch(InSampler,p,0).rgb)*w;
                        }
                    }
                }
            }
            if(valid>1.e-5){factor+=missing*(local/valid-vec3(1.));missing=0.;}
#if SUN_PENUMBRA
            else if(axis==4 || axis==5)factor+=missing*(cutoutAttenuation(base,maskSize,rasterNdc,centerDepth)-1.);
#endif
        }
#if RECEIVER_TRACE
        traceRing=vec4(support,outerWeight,recovered,missing);
#endif
        // Contact shadow on a supporting top surface can only attenuate.
        // A neighbouring floor says nothing about light on a vertical rim.
        if(solidFace && faceAxis==2 && weights==0. &&
                (transpose(mat3(ViewRotation))*(ViewFromClip*vec4(rasterNdc,centerDepth,1.)).xyz).y<0.){
            vec4 contact=contactEvidence(base,maskSize,rasterNdc,centerDepth,sheet);
            if(contact.w>0. && any(lessThan(contact.rgb,factor))){factor=min(factor,contact.rgb);missing=0.;}
            else if(missing>.001){
                vec3 stepGain=stepAttenuation(rasterNdc,centerDepth,maskSize);
#if SUN_PENUMBRA && SHADOW_RECONSTRUCTION
                if(all(equal(stepGain,vec3(1.))))stepGain=shelteredStep(rasterNdc,centerDepth,maskSize);
#endif
                if(any(lessThan(stepGain,vec3(1.)))){factor+=missing*(stepGain-1.);missing=0.;}
            }
        }
        if(missing>.001 && !cutout)factor+=missing*(cornerGain(base,maskSize,rasterNdc,centerDepth)-1.);
    }
#endif
#else
    factor = weights > 1.0e-6 ? sum/weights : nearest;
#endif
#ifndef WORLD_OCCLUSION
#if SHADOW_RECONSTRUCTION
#if OPTICAL_DIFFUSE
    if(lineDistance<1e10 && weights>1e-6 && stableWeight>1e-5) {
        line.z=stableDistance/stableWeight;
        vec2 width=abs(line.xy)*vec2(maskSize)/vec2(nativeSize);
        factor=mix(low,high,lineCoverage(line.z,width));
        #if RECEIVER_TRACE == 5
        probeEdge=vec4(line,lineCoverage(line.z,width));
        #endif
    }
#else
    if(lineDistance<1e10 && weights>1e-6 && bestDifference<.03) {
        if(stableWeight>1e-5)line.z=stableDistance/stableWeight;
        vec2 width=abs(line.xy)*vec2(maskSize)/vec2(nativeSize);
        float coverage=lineCoverage(line.z,width);
        factor=mix(low,high,coverage);
    }
#endif
#endif
#if OPTICAL_DIFFUSE && SUN_PENUMBRA
    // A coplanar emitter produces a gain discontinuity, not a shadow line.
    // Resolve its actual face before applying independent shadow evidence.
    if(outsideEmitter&&weights-foreignWeight>1.e-5)
        factor=vec3(1.0-support)+(sum-foreignGain)*(support/(weights-foreignWeight));
#if SHADOW_RECONSTRUCTION
    bool primarySplit=support==1. && any(greaterThan(high-low,vec3(.25)));
    bool ringSplit=lineDistance>=1e10 && any(greaterThan(edgeHigh-edgeLow,vec3(.25)));
    // An unresolved anchor on an occluder has no say over the wall behind it.
    // partialRow still checks every contributing packet on the wall itself.
    bool partialWall=faceAxis!=2 && weights>0. && weights<.999 &&
            (sunEvidence.r==0. || (!hasOwner && all(equal(sunEvidence,vec4(-1,0,0,0)))));
    if(solidFace && !segments && !outsideEmitter && emitterWeight==0. && foreignWeight==0.){
        if(primarySplit || ringSplit)
            factor=resolveBlockEdge(factor,base,fraction,maskSize,rasterNdc,centerDepth,faceAxis,primarySplit);
        else if(partialWall)
            factor=partialRow(factor,base,fraction,maskSize,rasterNdc,centerDepth,faceAxis);
        // At the rim, the anchor can hit the post or the floor below the base.
        // Only the packets on the base itself can certify its two endpoints.
        if(faceAxis==2 && (all(equal(sunEvidence,vec4(-1,0,0,0))) ||
                (!hasOwner && all(equal(sunEvidence,vec4(0.))))))
            factor=postPenumbra(factor,base,maskSize,rasterNdc,centerDepth);
        if(faceAxis==2 && weights<.999 && (all(equal(sunEvidence,vec4(-1,0,0,0))) ||
                (!hasOwner && all(equal(sunEvidence,vec4(0.))))))
            factor=shelfShadow(factor,rasterNdc,centerDepth,maskSize);
    }
#endif
#endif
#if RECEIVER_TRACE
    baseGain=factor;
#endif
#if SUN_PENUMBRA
    // At a silhouette the nearest coarse ray can belong to the back wall.
    // Re-anchor only a certified contour on the visible face; its dark and lit
    // endpoints are checked against this raster depth inside softenSunEdge.
#if OPTICAL_DIFFUSE
    if(!hasOwner&&sunEvidence.r<32768.&&bestContourWeight>0.){
        vec4 candidate=texelFetch(PenumbraSampler,receiverAnchor,0);
        if(candidate.r>=-2.&&candidate.g<=-8.){sunAnchor=receiverAnchor;sunEvidence=candidate;}
    }
#endif
#if RECEIVER_TRACE
    traceAnchor=vec4(vec2(sunAnchor),hasOwner?1.:0.,bestContourWeight);
#endif
    factor=softenSunEdge(factor,sunAnchor,sunEvidence,sunSample,maskSize,nativeSize,centerDepth,rasterNdc);
#if OPTICAL_DIFFUSE
    if(segments&&!cutout)factor=resolveSegments(factor,base,fraction,maskSize,nativeSize,rasterNdc,centerDepth);
#if SHADOW_RECONSTRUCTION
    if(OverheadGain>0. && solidFace && faceAxis==2 && weights>.999 && !segments &&
            !outsideEmitter && emitterWeight==0. && foreignWeight==0. && abs(sunEvidence.r)==1. && sunEvidence.g>=0.)
        factor=overheadEdge(factor,low,high,rasterNdc,centerDepth,nativeSize);
#endif
    // Only direct gain belongs to the emitter; keep incident fill and specular.
    if(emitterWeight>1.e-5)factor=emitterGain/emitterWeight;
#endif
#endif
#endif
#if OPTICAL_DIFFUSE
    // A shifted or cutout receiver does not own the static display-centre ray.
    if(!cutout&&all(equal(shift,vec2(0.))))
#endif
        factor=displayDirectGain(factor,maskSize,nativeSize,visibleNdc,visibleDepth);
#if DIRECTIONAL_SPECULAR
    specular/=max(specularWeights,1.0e-6);
#if OPTICAL_DIFFUSE
    specular*=support;
#endif
#endif
#if DEBUG_SPECULAR
    fragColor=vec4(displaySpecularDiagnostic(specular),1.0);
    return;
#endif
#if RECEIVER_TRACE
    #if RECEIVER_TRACE == 5
    probeSpecular=vec4(specular,0.);probeIndirect=vec4(indirect,0.);
    probeLight=vec4(lightRasterReceiver(nativeColor,factor,specular,indirect,visibleNdc,visibleDepth),1.);
    #endif
    fragColor=traceOutput(factor,baseGain,weights);
    return;
#endif
    fragColor = vec4(lightRasterReceiver(nativeColor,factor,specular,indirect,visibleNdc,visibleDepth),1.0);
}
