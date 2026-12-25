#version 330
#moj_import <minecraft:fog.glsl>
uniform sampler2D DielectricSampler;
uniform sampler2D DielectricRefinementSampler;
#ifdef GLASS_AIR
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
#endif
layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
in vec3 viewPosition;
flat in int waterSurface;
layout(location=0) out vec4 fragColor;
layout(location=1) out float resolved;
#ifdef WATER_PATH_TRACE
layout(location=2) out vec4 traceNative;
layout(location=3) out vec4 traceAdd;
layout(location=4) out vec4 traceHit;
layout(location=5) out vec4 traceMaterial;
layout(location=6) out vec4 traceFill;
layout(location=7) out vec4 traceAmbient;
float traceMethod=0.;
#endif

#ifdef TRANSMITTED_FILL
#moj_import <minecraft:projection.glsl>
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
layout(std140) uniform FilterMaterial { vec4 UnitTransmission; };
uniform sampler2D InSampler;
uniform sampler2D ReceiverMaterialSampler;
uniform sampler2D DepthSampler;
uniform sampler2D BedFaceSampler;
uniform sampler2D BedAtlasSampler;
uniform sampler2D ReceiverMotionSampler;
#moj_import <mcvulkanrt:receiver_geometry.glsl>
#moj_import <mcvulkanrt:receiver_fill.glsl>
in vec3 surfaceNormal;
float receiverGap(vec3 point, out vec2 uv) {
    // CameraFrame already moved the eye by the projection's view-bob offset.
    // Only clip.xy/w is needed: project the eye-relative vector without adding
    // that translation again. ViewFromClip uses the same centred projection.
    vec4 clip=ProjMat*vec4(point,0.);
    uv=.5+.5*clip.xy/clip.w;
    if(clip.w<=0.)return 1.e6;
    // Approach the unrefracted receiver as the available screen footprint runs out.
    vec2 origin=gl_FragCoord.xy/Viewport.xy;
    vec2 offset=uv-origin;
    vec2 margin=mix(origin,1.-origin,greaterThan(offset,vec2(0)));
    vec2 fraction=abs(offset)/margin;
    uv=origin+offset*(1.-smoothstep(.5,1.,max(fraction.x,fraction.y)));
    float z=textureLod(DepthSampler,uv,0.).r;
    vec4 receiver=ViewFromClip*vec4(uv*2.-1.,z,1.);
    float zView=receiver.z/receiver.w;
    // The entry test still sees foreground occlusion. Only subsequent probes
    // can cross an unrelated silhouette projected in front of the entry.
    if(point.z<viewPosition.z && zView>=viewPosition.z)return 1.e6;
    return point.z-zView;
}
vec2 bedUv(ivec2 address){
    vec4 bytes=round(texelFetch(BedFaceSampler,address,0)*255.);
    return (bytes.xz+256.*bytes.yw)/65535.;
}
// The same baked face and UV transform apply on both sides of a projected bank.
vec3 bedMaterial(ivec3 cell,vec3 point,vec3 face,vec3 mean){
    int slot=fieldSlot(cell/16);
    ivec2 base=ivec2(slot%25*64,slot/25*160);
    ivec3 b=cell%16;
    int index=b.x+16*b.z+256*b.y;
    vec4 model=texelFetch(BedFaceSampler,base+ivec2(index%64,index/64),0);
    int id=int(round(model.r*255.));
    vec3 fallback=sqrt(srgb_to_linear(mean));
    if(id==0)return fallback;
    int axis=face.x!=0.?0:face.y!=0.?1:2;
    int offset=4*(id*6+axis*2+int(face[axis]>0.));
    ivec2 addr=base+ivec2(offset%64,64+offset/64);
    int flags=int(round(texelFetch(BedFaceSampler,addr+ivec2(3,0),0).r*255.));
    if(flags==0)return fallback;
    vec3 local=point-vec3(cell);
    vec2 st=clamp(vec2(local[(axis+1)%3],local[(axis+2)%3]),.0005,.9995);
    vec2 uv=bedUv(addr);
    uv+=st.x*(bedUv(addr+ivec2(1,0))-uv)+st.y*(bedUv(addr+ivec2(2,0))-uv);
    vec3 color=srgb_to_linear(textureLod(BedAtlasSampler,uv,0.).rgb);
    return sqrt(color*(flags==2?model.abg:vec3(1.)));
}
// Prefer the physical water path even when the same bed is visible in screen
// depth. Otherwise the foreground silhouette switches the lighting equation.
bool submergedReceiver(vec3 ray,out float distance,out vec3 face,out vec3 albedo){
    mat3 toWorld=transpose(mat3(ViewRotation));
    vec3 dir=toWorld*ray,origin=EyeInField.xyz+toWorld*viewPosition;
    ivec3 cell=ivec3(floor(origin+dir*.001));
    vec3 stepDir=sign(dir),stride=1./max(abs(dir),vec3(1.e-6));
    vec3 crossing=(vec3(cell)+max(stepDir,vec3(0))-origin)*stepDir*stride;
    crossing=mix(crossing,vec3(1.e6),equal(stepDir,vec3(0)));
    vec4 entry=voxel(cell);
    if(int(round(entry.a*255.))!=65 || entry.b==0.)return false;
    for(int i=0;i<24;i++){
        distance=min(crossing.x,min(crossing.y,crossing.z));
        if(distance>=12.)return false;
        vec3 axes=vec3(lessThanEqual(crossing,vec3(distance)));
        cell+=ivec3(axes*stepDir);crossing+=axes*stride;
        vec4 v=voxel(cell);
        if(all(equal(v.rgb,vec3(0))))return false;
        int tag=int(round(v.a*255.));
        if(tag==65)continue;
        if(tag>=32 || all(equal(v.rgb,vec3(0,0,1./255.))))return false;
        face=-axes*stepDir;
        albedo=bedMaterial(cell,origin+dir*distance,face,v.rgb);
        return true;
    }
    return false;
}
// Transport only the host's additional diffuse term. Reflections, direct lighting,
// distant/off-screen terminations and absorption of the traced path stay with RT.
vec3 transmittedFill(vec3 normal,vec3 geometric){
    vec3 incident=normalize(viewPosition);
    // Choose the medium with the face normal. An interpolated slope can point
    // past the horizon at grazing angles, but must never reverse refraction.
    vec3 n=dot(normal,geometric)<0.?-normal:normal;
    n=normalize(n-incident*max(0.,dot(n,incident)));
    vec3 ray=refract(incident,n,1./UnitTransmission.w);
    if(dot(ray,geometric)>=0.){
        n=geometric;
        ray=refract(incident,n,1./UnitTransmission.w);
    }
    vec2 hit,probe;
    float gap=receiverGap(viewPosition,probe);
    if(gap<=0.)discard;
    if(gap>1.e5)return vec3(0.);
    float path,back=0.;vec3 face,material;
    bool submerged=submergedReceiver(ray,path,face,material);
    bool receiver=false;
    hit=probe;
    if(!submerged){
    material=vec3(0.);
    float lo=0.,hi=min(12.,gap/max(-ray.z,.001));
    back=receiverGap(viewPosition+ray*hi,hit);
    for(int i=0;i<8 && back>0. && hi<12.;i++) {
        lo=hi;
        hi=min(12.,hi*2.);
        back=receiverGap(viewPosition+ray*hi,hit);
    }
    for(int i=0;i<10 && back<=0.;i++) {
        float mid=.5*(lo+hi);
        float separation=receiverGap(viewPosition+ray*mid,probe);
        if(separation>0.)lo=mid;
        else {hi=mid;hit=probe;back=separation;}
    }
    if(back>0.)return vec3(0.);
    path=hi;
    vec3 terminal=viewPosition+ray*path;
    // Bisection also converges on depth discontinuities. Neither side of a
    // silhouette is a receiver: reusing the last clear texel extrudes its
    // albedo along the whole refracted ray. Allow for the final search interval
    // and a few projected texels on sloping beds, capped at one block texel.
    float pixelWidth=2.*abs(terminal.z*ViewFromClip[1][1])/Viewport.y;
    float tolerance=(hi-lo)+min(4.*pixelWidth,1./16.);
    receiver=terminal.z-back<viewPosition.z && -back<=tolerance;
    }
    vec3 field=vec3(0.),diffuse=vec3(0.);
    vec3 terminal=viewPosition+ray*path;
    vec3 bed=transpose(mat3(ViewRotation))*terminal+EyeInField.xyz;
    vec3 ambient=incidentField(bed,vec3(0)).rgb;
    // Off-screen terminals get their direct light in the native dielectric
    // query. Only add secondary illumination here, never another lamp pass.
    if(receiver){
        ivec2 size=textureSize(DepthSampler,0),pixel=ivec2(floor(hit*vec2(size)));
        if(inside(pixel,size) && all(equal(textureSize(ReceiverMotionSampler,0),size))){
            mat4 worldFromClip=mat4(transpose(mat3(ViewRotation)))*ViewFromClip;
            field=receiverFill(pixel,texelFetch(ReceiverMotionSampler,pixel,0),worldFromClip);
        }
        material=textureLod(ReceiverMaterialSampler,hit,0.).rgb;
    }
    if(receiver||submerged){
        vec3 fill=material*(field+ambient);
        diffuse=srgb_to_linear(fill/(1.+fill))*pow(UnitTransmission.rgb,vec3(path));
    }
#ifdef WATER_PATH_TRACE
    traceHit=vec4(hit,path,back);
    traceMaterial=vec4(material,textureLod(DepthSampler,hit,0.).r);
    traceFill=vec4(field/(1.+field),gap);
    traceAmbient=vec4(ambient,receiver?0.:submerged?2.:1.);
#endif
    float cosine=clamp(-dot(incident,geometric),0.,1.);
    float r0=(1.-UnitTransmission.w)/(1.+UnitTransmission.w);
    float transmission=(1.-r0*r0)*(1.-pow(1.-cosine,5.));
    vec3 scatter=ambient*vec3(.015,.09,.14)*(1.-exp(-.22*path));
    return (diffuse+scatter)*transmission*(1.-smoothstep(8.,12.,path));
}
#endif

bool matchRay(vec4 sampleValue, ivec2 samplePixel, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    radiance = vec3(0.0);
    if (!(sampleValue.a > 0.0)) return false;
    vec2 ndc = (vec2(samplePixel) + 0.5) / vec2(size) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 ray = normalize(nearPoint.xyz / nearPoint.w);
    float projected = dot(normal, ray) * sampleValue.a;
    // Check the raster plane along the ray that produced this value.
    // The small world-space tolerance covers ray/triangle arithmetic, not a screen-space dilation.
    float tolerance=max(0.002,sampleValue.a*0.00004);
    if (!(abs(projected - plane) <= tolerance)) return false;
    if (any(isnan(sampleValue)) || any(isinf(sampleValue))) return false;
    radiance = sampleValue.rgb;
    return true;
}

bool resolveRay(ivec2 samplePixel, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    if (any(lessThan(samplePixel, ivec2(0))) || any(greaterThanEqual(samplePixel, size))) {
        radiance = vec3(0.0);
        return false;
    }
    return matchRay(texelFetch(DielectricSampler, samplePixel, 0), samplePixel, size, normal, plane, radiance);
}

vec4 refinementTexel(uint index, uint width) {
    return texelFetch(DielectricRefinementSampler, ivec2(index % width, index / width), 0);
}

vec3 detailEndpoint(uint word){return vec3(uvec3(word,word>>8u,word>>16u)&255u)/255.;}
bool refinementSample(uvec2 pixel, uvec2 size, uvec2 viewport, out vec4 exactSample,out bool compact) {
    // The coarse grid and packed atlas have the same extent and top-left row order.
    uvec2 cell = (2u * pixel + 1u) * size / (2u * viewport);
    uint flatCell = cell.y * size.x + cell.x;
    float pointer = refinementTexel(flatCell / 4u, size.x)[flatCell % 4u];
    uint texelCount = size.x * size.y;
    compact=pointer<0.;
    if (!(abs(pointer) >= 1.0 && abs(pointer) <= float(texelCount))) return false;

    uvec2 stride = (viewport + size - 1u) / size;
    if (any(greaterThan(stride, uvec2(4u)))) return false;
    uint metadataTexels = (texelCount + 3u) / 4u;
    uint jobStride = stride.x * stride.y;
    uint job = uint(abs(pointer)) - 1u;
    if (float(job + 1u) != abs(pointer)) return false;

    // Invert the pixel-center mapping exactly, including non-integer scale ratios.
    uvec2 base = (2u * cell * viewport + size - 1u) / (2u * size);
    if (any(lessThan(pixel, base))) return false;
    uvec2 offset = pixel - base;
    if (any(greaterThanEqual(offset, stride))) return false;
    if(compact){
        uint address=texelCount-1u-job;if(address<metadataTexels)return false;
        uvec4 block=uvec4(refinementTexel(address,size.x));if(block.x==0u)return false;
        uint lane=offset.y*stride.x+offset.x;
        float t=float((block[2u+lane/8u]>>(3u*(lane%8u)))&7u)/7.;
        vec3 v=mix(detailEndpoint(block.x-1u),detailEndpoint(block.y),t);v*=v;
        exactSample=vec4(v/max(vec3(.00001),1.-v),texelFetch(DielectricSampler,ivec2(cell),0).a);
        return true;
    }
    if(job >= (texelCount - metadataTexels) / jobStride)return false;
    uint payload = metadataTexels + job * jobStride + offset.y * stride.x + offset.x;
    if (payload >= texelCount) return false;
    exactSample = refinementTexel(payload, size.x);
    return true;
}

bool sameRadianceRegion(vec3 reference, vec3 tap) {
    // The transport signal carries first-interface depth but no terminal-surface ID.
    // A strong discontinuity on that plane should stay an edge, even when both rays
    // agree on the interface. Test RGB separately so a dyed edge cannot hide in luma.
    const float maxContrast = 2.5;
    const float darkTolerance = 0.001;
    return all(lessThanEqual(max(reference, tap), maxContrast * min(reference, tap) + darkTolerance));
}

#ifdef GLASS_AIR
// Fit dark traced returns into the display's shadow range before RGBA8
// quantization. A shared RGB gain preserves the dye and a zero return stays
// black. The peak response is monotone (2 * .03 < .08) and joins identity
// with unit slope. Apply once after reconstruction, never to individual rays.
vec3 glassDisplayResponse(vec3 light) {
    float peak = max(light.r, max(light.g, light.b));
    float toe = max(0., 1. - peak / .08);
    return light * (1. + .03 * toe * toe / (.001 + peak));
}

// Continuous edge confidence in linear radiance. Do not let a low, noisy
// channel turn a nearly black footprint into a nearest-neighbour sample.
float glassEdge(vec3 a, vec3 b) {
    vec3 d = abs(a-b);
    vec3 ratio = d / max(vec3(.001), max(a,b));
    vec3 confidence = smoothstep(vec3(.003),vec3(.015),d) * smoothstep(vec3(.4),vec3(.8),ratio);
    return max(confidence.x,max(confidence.y,confidence.z));
}
#endif

bool resolveRadiance(vec2 pixelCenter, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    ivec2 viewport = ivec2(Viewport.xy);
    if (all(equal(size, viewport)))
        return resolveRay(ivec2(pixelCenter), size, normal, plane, radiance);
    // An admitted ray was traced at this fragment's own pixel center. Its
    // terminal surface can differ from a neighbor even on the same entry plane.
    vec4 exactSample;bool compact;
    if (Viewport.z > 0.0 && refinementSample(uvec2(pixelCenter), uvec2(size), uvec2(viewport), exactSample,compact)) {
        ivec2 centerCell=ivec2(pixelCenter*vec2(size)/vec2(viewport));
        if (matchRay(exactSample, compact?centerCell:ivec2(pixelCenter),compact?size:viewport, normal, plane, radiance)) {
#ifdef WATER_PATH_TRACE
            traceMethod=compact?3.:2.;
#endif
            return true;
        }
        if (waterSurface != 0 && exactSample.a < 0.0) discard;
    }
    // Use the same four samples as bilinear filtering.
    // Match the raster plane first, then use the closest surviving ray to select
    // which side of a radiance discontinuity this fragment reconstructs.
    vec2 signalPosition = pixelCenter * vec2(size) / Viewport.xy - 0.5;
    ivec2 base = ivec2(floor(signalPosition));
    vec2 fraction = fract(signalPosition);
    ivec2 nearCorner = ivec2(step(vec2(0.5), fraction));
    ivec2 span = ivec2(1) - 2 * nearCorner;
    vec2 delta = abs(fraction - vec2(nearCorner));
    vec2 nearWeight = 1.0 - delta;
    vec4 weights = vec4(nearWeight.x * nearWeight.y, delta.x * nearWeight.y,
                       nearWeight.x * delta.y, delta.x * delta.y);
    ivec2 corner = base + nearCorner;
    vec3 center = vec3(0.0), horizontal = vec3(0.0), vertical = vec3(0.0), diagonal = vec3(0.0);
    bool centerValid = false;
    if (all(greaterThanEqual(corner, ivec2(0))) && all(lessThan(corner, size))) {
        vec4 coarseSample = texelFetch(DielectricSampler, corner, 0);
        // A negative distance describes a straight receiver. A neighboring ray's
        // interface depth can match this plane even across the receiver silhouette.
        if (waterSurface != 0 && coarseSample.a < 0.0) discard;
        centerValid = matchRay(coarseSample, corner, size, normal, plane, center);
    }
    bool horizontalValid = weights.y > 0.0 && resolveRay(corner + ivec2(span.x, 0), size, normal, plane, horizontal);
    bool verticalValid = weights.z > 0.0 && resolveRay(corner + ivec2(0, span.y), size, normal, plane, vertical);
    bool diagonalValid = weights.w > 0.0 && resolveRay(corner + span, size, normal, plane, diagonal);
#ifdef GLASS_AIR
    // At 1494/498 every third display row is exactly on a coarse centre:
    // zero-weight taps were skipped above. Replicate that row/column so it
    // gets the same continuous rule as a footprint infinitesimally off it.
    if (waterSurface==0 && centerValid && (horizontalValid || delta.x==0.) &&
        (verticalValid || delta.y==0.) && (diagonalValid || weights.w==0.)) {
        if (delta.x==0.) { horizontal=center; diagonal=vertical; }
        if (delta.y==0.) { vertical=center; diagonal=horizontal; }
        vec2 edgeWeight = max(vec2(0.),vec2(.5) - (vec2(.5)-delta)*Viewport.xy/vec2(size));
        // Interpolate each row first, then the pair. Both weights approach
        // 1/2 at the midpoint irrespective of contrast or which side is nearer.
        vec3 row = mix(center,horizontal,mix(delta.x,edgeWeight.x,glassEdge(center,horizontal)));
        vec3 other = mix(vertical,diagonal,mix(delta.x,edgeWeight.x,glassEdge(vertical,diagonal)));
        radiance = mix(row,other,mix(delta.y,edgeWeight.y,glassEdge(row,other)));
        return true;
    }
#endif
    bool horizontalFirst = horizontalValid && (!verticalValid || weights.y >= weights.z);
    vec3 reference;
    if (centerValid) reference = center;
    else if (horizontalFirst) reference = horizontal;
    else if (verticalValid) reference = vertical;
    else if (diagonalValid) reference = diagonal;
    else return false;

    horizontalValid = horizontalValid && sameRadianceRegion(reference, horizontal);
    verticalValid = verticalValid && sameRadianceRegion(reference, vertical);
    diagonalValid = diagonalValid && sameRadianceRegion(reference, diagonal);
    // A diagonal can join only through an accepted edge neighbor. This rule also
    // keeps a missing coarse center from blending two disconnected silhouettes.
    if (centerValid) {
        diagonalValid = diagonalValid && (horizontalValid || verticalValid);
    } else if (!diagonalValid) {
        horizontalValid = horizontalValid && horizontalFirst;
        verticalValid = verticalValid && !horizontalFirst;
    }
    weights *= vec4(bvec4(centerValid, horizontalValid, verticalValid, diagonalValid));
    radiance = (center * weights.x + horizontal * weights.y + vertical * weights.z + diagonal * weights.w)
            / dot(weights, vec4(1.0));
    return true;
}

// Preserve the color of bright submerged emitters while compressing their HDR peak.
// A shared RGB scale retains hue and all channel ratios; dim returns remain unchanged.
vec3 waterHighlightShoulder(vec3 light) {
    float peak=max(light.r,max(light.g,light.b));
    float excess=max(peak-.72,0.);
    float mapped=.72+.15*(1.-exp(-excess/.70));
    return light*(peak>.72?mapped/peak:1.);
}

void main() {
    vec3 normal = normalize(cross(dFdx(viewPosition), dFdy(viewPosition)));
    float plane = dot(normal, viewPosition);
    ivec2 size = textureSize(DielectricSampler, 0);
    vec2 pixelCenter = vec2(gl_FragCoord.x, Viewport.y - gl_FragCoord.y);
    vec3 radiance;
    bool matched=resolveRadiance(pixelCenter, size, normal, plane, radiance);
    if(!matched && waterSurface==0)discard;
    if(!matched)radiance=vec3(0.);
#ifdef WATER_PATH_TRACE
    traceNative=vec4(radiance,matched?max(1.,traceMethod):0.);
    traceAdd=vec4(0.);traceHit=traceMaterial=traceFill=traceAmbient=vec4(-1.);
#endif
#ifdef TRANSMITTED_FILL
    vec3 opticalNormal=dot(surfaceNormal,surfaceNormal)>0.?normalize(surfaceNormal):normal;
    vec3 additional=transmittedFill(opticalNormal,normal);
    if(!matched && !any(greaterThan(additional,vec3(0.))))discard;
    radiance+=additional;
#ifdef WATER_PATH_TRACE
    traceAdd=vec4(additional,1.);
#endif
#endif
    // Native RGB already includes the air and dielectric segments. Only the raster edge or
    // a vanilla visibility effect belongs on the resolved interface, in display space.
    vec3 relative = transpose(mat3(ViewRotation)) * viewPosition;
    float fade = linear_fog_value(fog_cylindrical_distance(relative), FogRenderDistanceStart, FogRenderDistanceEnd);
    if (FogAirExtinction == 0.0) {
        fade = max(fade, linear_fog_value(length(relative), FogEnvironmentalStart, FogEnvironmentalEnd));
    }
#ifdef GLASS_AIR
    // No additive glass term: only correct air already integrated along the eye ray.
    float distance=length(relative);
    if(waterSurface==0 && Viewport.w>0. && FogAirExtinction>0. && ToIrradiance.w>0. && distance>8. && distance<96.){
        const float SHELTER_SOURCE=.035;
        float eyeSky=incidentField(EyeInField.xyz,vec3(0)).a;
        float midSky=incidentField(EyeInField.xyz+relative*.5,vec3(0)).a;
        float entrySky=incidentField(EyeInField.xyz+relative*.875,vec3(0)).a;
        float skyMean=dot(vec3(eyeSky,midSky,entrySky),vec3(.25,.5,.25));
        float eyeSource=mix(SHELTER_SOURCE,1.,eyeSky*eyeSky);
        float segmentSource=mix(SHELTER_SOURCE,1.,skyMean*skyMean);
        float support=smoothstep(8.,24.,distance)*(1.-smoothstep(80.,96.,distance));
        vec3 eyeAir=(1.-exp(-FogAirExtinction*distance))*FogAirMedium.rgb;
        radiance-=min(radiance,eyeAir)*support*(1.-min(1.,segmentSource/eyeSource));
    }
    if(waterSurface==0)radiance=glassDisplayResponse(radiance);
#else
    if(waterSurface!=0)radiance=waterHighlightShoulder(radiance);
#endif
    fragColor = vec4(mix(linear_to_srgb(clamp(radiance, 0.0, 1.0)), FogColor.rgb, fade * FogColor.a), 1.0);
    resolved = 1.0;
}
