#version 330
#moj_import <minecraft:fog.glsl>
layout(std140) uniform OpticalFrame {
    mat4 ViewFromClip; mat4 ViewRotation; mat4 ClipFromWorldVector;
    float Reserved; float ProbePlane; vec2 Padding;
#if OPTICAL_DIFFUSE
    ivec4 EvidenceFlags; // x: irradiance, y: motion reconstruction, z: reused packet
#if SUN_PENUMBRA
    vec4 PrimaryDimming;
    uvec4 HostLightmap[64];
#endif
#endif
};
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
#if SUN_PENUMBRA
uniform sampler2D PenumbraSampler;
#endif
#if OPTICAL_DIFFUSE
uniform sampler2D IndirectSampler;
#ifdef RECEIVER_IDENTITY
uniform usampler2D ReceiverIdentitySampler;
#endif
#ifdef INLINE_RECEIVER_PLANE
uniform sampler2D ReceiverDistanceSampler;
#moj_import <mcvulkanrt:receiver_plane.glsl>
#else
uniform sampler2D ReceiverPlaneSampler;
#endif
#moj_import <mcvulkanrt:receiver_geometry.glsl>
#endif
#if OPTICAL_DIFFUSE || defined(CUTOUT_LAYERS)
uniform sampler2D ReceiverMotionSampler;
#endif
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER) || defined(CUTOUT_LAYERS)
uniform sampler2D ReceiverMaterialSampler;
#endif
in vec2 texCoord;
out vec4 fragColor;
#ifndef RECEIVER_TRACE
#define RECEIVER_TRACE 0
#endif
#ifdef CUTOUT_LAYERS
#moj_import <mcvulkanrt:cutout_layers.glsl>
#define DEFER_LAYER_OWNER
vec4 layerMaterial;
#endif
#moj_import <mcvulkanrt:surface_correspondence.glsl>
#if RECEIVER_TRACE
vec3 probeBase=vec3(1.);
vec4 traceTaps=vec4(0.),traceRing=vec4(0.),traceAnchor=vec4(-1.);
#if RECEIVER_TRACE == 5
vec4 probeGrid,probeScreen,probeR=vec4(0.),probeG=vec4(0.),probeB=vec4(0.);
vec4 probeBilinear=vec4(0.),probeMatch=vec4(0.),probeWeighted,probeEdge=vec4(0.);
vec4 probeLight,probeSpecular,probeIndirect;
vec4 probeSurface,probeSupport,probeIdentity,probeMapping,probeValidity;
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
float evidenceSupport(float mass){return smoothstep(0.,.4,mass);}
vec3 supportedGain(vec3 sum,float mass){
    if(!(mass>0.))return vec3(1.);
    return mix(vec3(1.),sum/max(mass,1.e-6),evidenceSupport(mass));
}
// The atlas is row-major, top down. Cells own pixel centres, not fixed rectangles.
vec3 displayDirectGain(vec3 coarse,ivec2 grid,ivec2 viewport,vec2 ndc,float depth){
    if(all(equal(viewport,grid))||any(greaterThan(viewport,4*grid))||any(lessThan(viewport,grid))
            ||any(notEqual(textureSize(DirectRefinementSampler,0),grid)))return coarse;
    ivec2 pixel=ivec2(int(gl_FragCoord.x),viewport.y-1-int(gl_FragCoord.y));
    ivec2 cell=((2*pixel+1)*grid)/(2*viewport);
    int index=cell.y*grid.x+cell.x,header=index/4;
    vec4 pointers=texelFetch(DirectRefinementSampler,ivec2(header%grid.x,header/grid.x),0);
    float pointer=pointers[index%4];
    if(!(pointer>=1. && pointer<=float(grid.x*grid.y)) || floor(pointer)!=pointer)return coarse;
    int job=int(pointer)-1;
    ivec2 first=(2*cell*viewport+grid-1)/(2*grid),offset=pixel-first;
    ivec2 stride=(viewport+grid-1)/grid;
    if(any(lessThan(offset,ivec2(0)))||any(greaterThanEqual(offset,stride)))return coarse;
    int start=(grid.x*grid.y+3)/4;
    if(job>=(grid.x*grid.y-start)/(stride.x*stride.y))return coarse;
    int address=start+job*stride.x*stride.y+offset.y*stride.x+offset.x;
    if(address<start||address>=grid.x*grid.y)return coarse;
    vec4 detail=texelFetch(DirectRefinementSampler,ivec2(address%grid.x,address/grid.x),0);
    vec4 v=ViewFromClip*vec4(ndc,depth,1.);
    if(!(v.w>0.) || !(detail.w>0.) || !finite4(v) || !finite4(detail) || any(lessThan(detail.rgb,vec3(0.))))return coarse;
    float distance=length(v.xyz/v.w);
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
#if OPTICAL_DIFFUSE && SUN_PENUMBRA
// Every indirect reference in a native packet must name a qualified member
// of this footprint. A packet never confers membership on another cell.
struct DirectFootprint {
    ivec2 base;
    vec4 support;
    vec3 gain[4];
    vec4 contour[4];
};
int footprintIndex(DirectFootprint f,ivec2 q){
    ivec2 offset=q-f.base;
    return inside(offset,ivec2(2))?offset.x+2*offset.y:-1;
}
float memberWeight(DirectFootprint f,ivec2 q){
    int i=footprintIndex(f,q);
    if(i<0)return 0.;
    return f.support[i];
}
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
// Approximate the visible area of a uniform circular source clipped by an edge.
float sunDiskCoverage(float distance,float radius) {
    float x=clamp(distance/radius,-1.0,1.0);
    return .5+x*(.63661977-.13661977*x*x);
}
bool secondaryReceiverGain(SurfaceDescriptor s,ivec2 anchor, vec4 packet, ivec2 dst, ivec2 size, ivec2 nativeSize, out vec3 gain) {
    ivec2 first=(2*anchor*nativeSize+size-1)/(2*size), sub=dst-first;
    if(any(lessThan(sub,ivec2(0)))||any(greaterThan(sub,ivec2(2))))return false;
    if(packet.r<=-2048.) {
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
    // This second plane has its own per-pixel visibility mask, but no
    // independent temporal validity bit. Never replay it from an old frame.
    if(EvidenceFlags.z!=0||receiverTag(s.packet)==0u||s.packet.r==POINT_MASK_GAP)return false;
    if(packet.r< -513.||floor(packet.r)!=packet.r||floor(packet.b)!=packet.b||floor(packet.a)!=packet.a)return false;
    uint mask=uint(-packet.r-2.);
    if((mask & (1u<<uint(sub.x+3*sub.y)))==0u)return false;
    if(min(packet.b,packet.a)<0. || max(packet.b,packet.a)>2047.)return false;
    uint word=uint(packet.b)|(uint(packet.a)<<11u);
    vec3 normal=vec3(1.,0.,(word&(1u<<21u))!=0u?-1.:1.)*.7071067812;
    if(abs(dot(receiverSheet(s.packet.rg),normal))<.999)return false;
    vec4 v=ViewFromClip*vec4(s.rest,1.);
    if(!finite4(v)||!(v.w>0.))return false;
    float plane=dot(mat3(ViewRotation)*normal,v.xyz/v.w);
    // G is the half-float rest-plane offset, not a coarse depth tolerance.
    float halfUlp=exp2(floor(log2(max(abs(packet.g),exp2(-14.))))-11.);
    if(abs(plane-packet.g)>halfUlp+2.e-5)return false;
    gain=vec3(uvec3(word,word>>7u,word>>14u)&127u)*(2./127.);
    return true;
}
// Native packed display records are a fixed 3x3 wire format, not a scale
// selection in the resolver. A different layout cannot be decoded as this ABI.
vec3 packedDisplayGain(SurfaceDescriptor s,DirectFootprint f,vec3 factor,ivec2 anchor,
                       vec4 evidence,ivec2 size,ivec2 nativeSize){
    if(any(notEqual((nativeSize+2)/3,size)))return factor;
    ivec2 dst=staticReceiver(s.packet.rg)?ivec2(int(gl_FragCoord.x),nativeSize.y-1-int(gl_FragCoord.y))
            :ivec2(floor((s.rest.xy*vec2(.5,-.5)+.5)*vec2(nativeSize)));
    if(!inside(dst,nativeSize)||any(notEqual(((2*dst+1)*size)/(2*nativeSize),anchor)))return factor;
    float anchorWeight=memberWeight(f,anchor);
    if(evidence.r< -2.){
        vec3 secondary;
        if(!secondaryReceiverGain(s,anchor,evidence,dst,size,nativeSize,secondary))return factor;
        PATH(13)
        return mix(factor,secondary,evidence.r<=-2048.?anchorWeight:s.coverage);
    }
    if(evidence.r>=2. && (anchorWeight>0. || (evidence.r>=32768. && evidence.g>0.))){
        // A footprint belongs to its own raster pixels, never to a neighboring
        // receiver. Decode finite normal half floats without a packing extension.
        PATH(1)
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
                return mix(factor,gain,anchorWeight);
            }
            // Neighbor-cell gains still require a receiver-depth match.
            int i=footprintIndex(f,anchor+ivec2(index%3u,index/3u)-1);
            if(i<0)return factor;
            float match=min(anchorWeight,f.support[i]);
            gain=f.gain[i];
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
                return mix(factor,vec3(float(v)/14.),memberWeight(f,plane));
            }
            ivec2 plane=anchor;
            if(((code.y>>1u)&bit)!=0u)plane+=ivec2(secondary%3u,secondary/3u)-1;
            float match=memberWeight(f,plane);if(match<=0.)return factor;
            uint a=(code.x>>3u)&15u,b=(code.x>>7u)|((code.y&1u)<<3u);
            if(a>8u||b>8u)return factor;
            int i=footprintIndex(f,anchor+ivec2(a%3u,a/3u)-1);
            int j=footprintIndex(f,anchor+ivec2(b%3u,b/3u)-1);
            if(i<0||j<0)return factor;
            match=min(match,min(f.support[i],f.support[j]));
            vec3 lo=f.gain[i],hi=f.gain[j];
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
            vec3 exact=max(vec3(0.),f.gain[footprintIndex(f,anchor)]+axis*weight);
            PATH(8)
            return mix(factor,exact,anchorWeight);
        }
        if(evidence.r>=512.){
            code-=uvec4(0x6000u,0x400u,0x400u,0x400u);
            uvec3 rows=uvec3(code.x|((code.y&63u)<<12u),(code.y>>6u)|((code.z&1023u)<<8u),
                (code.z>>10u)|(code.w<<4u));
            float gain=float((rows[sub.y]>>uint(6*sub.x))&63u)/63.;
            // This compact payload stores one independently traced gain per display pixel.
            PATH(9)
            return mix(factor,vec3(gain),anchorWeight);
        }
        code-=uvec4(0x4000u,0x400u,0x400u,0x400u);
        uint bit=1u<<uint(3*sub.y+sub.x);
        vec3 exact=f.gain[footprintIndex(f,anchor)];
        if(((code.x|code.y)&bit)!=0u){
            uint rgb=(code.x&bit)!=0u?(code.z<<4u)|(code.x>>9u):(code.w<<4u)|(code.y>>9u);
            exact=vec3(uvec3(rgb,rgb>>6u,rgb>>12u)&63u)/63.;
        }
        PATH(10)
        return mix(factor,exact,anchorWeight);
    }
    return factor;
}
#moj_import <mcvulkanrt:surface_contours.glsl>
#endif
vec3 addedRadiance(vec4 material,vec3 specular, vec3 indirect,out float shelter) {
    shelter=0.;
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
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
vec3 lightRasterReceiver(SurfaceDescriptor s,vec3 raster,vec3 gain,vec3 specular,vec3 indirect) {
    float shelter;
    vec3 added = addedRadiance(s.material,specular,indirect,shelter);
    if (FogAirExtinction <= 0.0) {
        vec3 diffuse = raster * gain;
        return any(greaterThan(added, vec3(0))) ? linear_to_srgb(srgb_to_linear(diffuse) + added) : diffuse;
    }
    if (shelter==0. && all(equal(gain, vec3(1))) && all(equal(added, vec3(0)))) return raster;
    vec4 v = ViewFromClip * vec4(s.visible,1.0);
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
    if(ProbePlane==13.)return probeSurface;
    if(ProbePlane==14.)return probeSupport;
    if(ProbePlane==15.)return probeIdentity;
    if(ProbePlane==16.)return probeMapping;
    if(ProbePlane==17.)return probeValidity;
    return traceAnchor;
#endif
}
#endif
#moj_import <mcvulkanrt:surface_resolve.glsl>
#ifdef CUTOUT_LAYERS
void shadeLayer(float z,vec3 raster,vec4 packet,float coverage){
    fragColor=shadeSurface(z,raster,packet,layerMaterial,coverage);
}
#moj_import <mcvulkanrt:cutout_resolve.glsl>
#else
void main(){
    ivec2 p=ivec2(gl_FragCoord.xy);
    float z=texelFetch(DepthSampler,p,0).r;
    if(!(z>0.))discard;
    vec4 packet=vec4(0.),material=vec4(0.);
#if OPTICAL_DIFFUSE
    packet=texelFetch(ReceiverMotionSampler,p,0);
#endif
#if OPTICAL_DIFFUSE || defined(MINERAL_RECEIVER)
    material=texelFetch(ReceiverMaterialSampler,p,0);
#endif
    fragColor=shadeSurface(z,texelFetch(NativeSampler,p,0).rgb,packet,material,1.);
}
#endif
