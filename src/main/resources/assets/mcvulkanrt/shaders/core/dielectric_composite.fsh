#version 330
#moj_import <minecraft:fog.glsl>
uniform sampler2D DielectricSampler;
uniform sampler2D DielectricRefinementSampler;
#ifdef LOCAL_FILTER
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
layout(std140) uniform FilterMaterial { vec4 UnitTransmission; };
uniform sampler2D ReceiverMaterialSampler;
#endif
layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
in vec3 viewPosition;
flat in int waterSurface;
layout(location=0) out vec4 fragColor;
layout(location=1) out float resolved;

#ifdef PLANAR_WINDOW
#moj_import <minecraft:projection.glsl>
#moj_import <mcvulkanrt:window_transmission.glsl>
#endif

#ifdef TRANSMITTED_FILL
#moj_import <minecraft:projection.glsl>
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
layout(std140) uniform FilterMaterial { vec4 UnitTransmission; };
uniform sampler2D InSampler;
uniform sampler2D ReceiverMaterialSampler;
// Transport only the host's additional diffuse term. Reflections, direct lighting,
// distant/off-screen terminations and absorption of the traced path stay with RT.
vec3 transmittedFill(vec3 normal){
    vec3 incident=normalize(viewPosition);
    vec3 n=faceforward(normal,incident,normal);
    vec3 ray=refract(incident,n,1./UnitTransmission.w);
    float range=length(viewPosition);
    vec2 uv=gl_FragCoord.xy/Viewport.xy;
    float guide=texture(InSampler,uv).a;
    float receiverRange=exp2(8.*(1.-guide))-1.;
    float path=(receiverRange-range)/max(.25,dot(incident,ray));
    if(guide<=0. || path<=0. || path>=12.)return vec3(0);
    vec3 terminal=viewPosition+ray*path;
    vec4 clip=ProjMat*vec4(terminal,1.);
    vec2 hit=.5+.5*clip.xy/clip.w;
    if(any(lessThanEqual(hit,vec2(0))) || any(greaterThanEqual(hit,vec2(1))))return vec3(0);
    vec4 field=texture(InSampler,hit);
    float error=abs(length(terminal)-(exp2(8.*(1.-field.a))-1.));
    float support=(1.-smoothstep(.35,1.05,error))*(1.-smoothstep(8.,12.,path));
    vec3 gain=field.rgb/max(1.-field.rgb,vec3(1./255.));
    vec3 bed=transpose(mat3(ViewRotation))*terminal+EyeInField.xyz;
    vec3 ambient=incidentField(bed,vec3(0)).rgb;
    vec3 fill=texture(ReceiverMaterialSampler,hit).rgb*(gain+ambient);
    float cosine=clamp(-dot(incident,n),0.,1.);
    float r0=(1.-UnitTransmission.w)/(1.+UnitTransmission.w);
    float transmission=(1.-r0*r0)*(1.-pow(1.-cosine,5.));
    vec3 through=pow(UnitTransmission.rgb,vec3(path));
    vec3 scatter=ambient*vec3(.015,.09,.14)*(1.-exp(-.22*path));
    return (srgb_to_linear(fill/(1.+fill))*through+scatter)*transmission*support;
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
    if (!(abs(projected - plane) <= max(0.002, sampleValue.a * 0.00004))) return false;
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

bool resolveRadiance(vec2 pixelCenter, ivec2 size, vec3 normal, float plane, out vec3 radiance) {
    ivec2 viewport = ivec2(Viewport.xy);
    if (all(equal(size, viewport)))
        return resolveRay(ivec2(pixelCenter), size, normal, plane, radiance);
    // An admitted ray was traced at this fragment's own pixel center. Its
    // terminal surface can differ from a neighbor even on the same entry plane.
    vec4 exactSample;bool compact;
    if (Viewport.z > 0.0 && refinementSample(uvec2(pixelCenter), uvec2(size), uvec2(viewport), exactSample,compact)) {
        ivec2 centerCell=ivec2(pixelCenter*vec2(size)/vec2(viewport));
        if (matchRay(exactSample, compact?centerCell:ivec2(pixelCenter),compact?size:viewport, normal, plane, radiance)) return true;
        if (waterSurface != 0 && exactSample.a < 0.0) return false;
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
        if (waterSurface != 0 && coarseSample.a < 0.0) return false;
        centerValid = matchRay(coarseSample, corner, size, normal, plane, center);
    }
    bool horizontalValid = weights.y > 0.0 && resolveRay(corner + ivec2(span.x, 0), size, normal, plane, horizontal);
    bool verticalValid = weights.z > 0.0 && resolveRay(corner + ivec2(0, span.y), size, normal, plane, vertical);
    bool diagonalValid = weights.w > 0.0 && resolveRay(corner + span, size, normal, plane, diagonal);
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

#ifdef LOCAL_FILTER
vec3 illuminatedGlass(vec3 pos,vec3 incoming,vec3 face){
    ivec3 cell=ivec3(floor(pos));
    vec4 medium=voxel(cell);
    int tag=int(round(medium.a*255.));
    if(tag<32 || tag>=64 || max(medium.r,max(medium.g,medium.b))-min(medium.r,min(medium.g,medium.b))<.035)return vec3(0.);
    // The native ray owns refraction and reflections. Local diffuse light uses the
    // raster line of sight so its albedo and the verified backing refer to the same pixel.
    vec3 dir=incoming;
    vec3 stride=1./max(abs(dir),vec3(.00001));
    vec3 crossing=mix(fract(pos),1.-fract(pos),greaterThanEqual(dir,vec3(0)))*stride;
    vec3 through=vec3(1.),sum=vec3(0.);
    float travelled=0.;
    for(int i=0;i<4;i++){
        float next=min(4.,min(crossing.x,min(crossing.y,crossing.z)));
        bool pane=tag>=48;
        float path=next-travelled;
        vec3 pigment=medium.rgb;
        if(pane){path=min(path,.125/max(.125,abs(dot(dir,face))));pigment=pow(pigment,vec3(8.));}
        float lamp=float(tag&15)/15.;
        // Integrate an illuminated column, not the colour of its entry face. The high
        // exponent preserves dark facets; the lit interior can shine through them.
        vec3 attenuation=exp2(-path*(vec3(1.45)-pigment));
        vec3 scatter=mix(pigment,pigment*pigment*vec3(1.,.94,1.16),.44);
        // A violet filter has two passbands. Keep the weaker short-wave one in
        // the scattered component instead of clipping the dense core to pink.
        float violet=smoothstep(.06,.28,min(pigment.r,pigment.b)-pigment.g);
        scatter*=mix(vec3(1.),vec3(.89,.96,1.06),violet);
        sum+=through*(1.-attenuation)*scatter*(4.8*lamp*lamp*lamp);
        through*=attenuation;
        if(next>=4.)break;
        vec3 axes=vec3(lessThanEqual(crossing,vec3(next)));
        cell+=ivec3(axes*sign(dir));crossing+=axes*stride;travelled=next;
        medium=voxel(cell);tag=int(round(medium.a*255.));
        if(tag<32 || tag>=64 || all(equal(medium.rgb,vec3(0)))){
            // Only a full opaque surface directly behind this unbroken filter column.
            // Air (zero RGB), unknown cells (RGB=0,0,1/255), cutouts and partial
            // shapes must never borrow an unrelated screen-space receiver.
            if(Viewport.w>1.5 && tag<16 && any(greaterThan(medium.rgb,vec3(1.5/255.)))){
                vec3 albedo=texelFetch(ReceiverMaterialSampler,ivec2(gl_FragCoord.xy),0).rgb;
                // The opaque MRT stores sqrt(linear albedo). Only the diffuse return is
                // modulated; leave the actual traced specular highlights untouched.
                return sum*(.055+3.8*albedo*albedo);
            }
            break;
        }
    }
    return sum*.16;
}
#endif

void main() {
    vec3 normal = normalize(cross(dFdx(viewPosition), dFdy(viewPosition)));
    float plane = dot(normal, viewPosition);
    ivec2 size = textureSize(DielectricSampler, 0);
    vec2 pixelCenter = vec2(gl_FragCoord.x, Viewport.y - gl_FragCoord.y);
    vec3 radiance;
    if (!resolveRadiance(pixelCenter, size, normal, plane, radiance)) discard;
#ifdef PLANAR_WINDOW
    vec3 tracedWindow=radiance;
#endif
#ifdef TRANSMITTED_FILL
    radiance+=transmittedFill(normal);
#endif
    // Native RGB already includes the air and dielectric segments. Only the raster edge or
    // a vanilla visibility effect belongs on the resolved interface, in display space.
    vec3 relative = transpose(mat3(ViewRotation)) * viewPosition;
    float fade = linear_fog_value(fog_cylindrical_distance(relative), FogRenderDistanceStart, FogRenderDistanceEnd);
    if (FogAirExtinction == 0.0) {
        fade = max(fade, linear_fog_value(length(relative), FogEnvironmentalStart, FogEnvironmentalEnd));
    }
    // Filtered transmitted light gets a chromatic shoulder, not a light source painted
    // on the pane. Zero radiance, neutral glass and all water keep the original response.
    if(waterSurface==0 && Viewport.w>0.) {
#ifdef LOCAL_FILTER
        // Terminal radiance already contains ballistic transmission. Model only the
        // coloured diffuse component of a locally illuminated filter, not another lamp.
        vec3 face=transpose(mat3(ViewRotation))*normal;
        vec3 pos=relative+EyeInField.xyz+.002*face*sign(dot(face,relative));
        // A 5x3x5 section cache moves 16 blocks at once. Its intersection over
        // all eye offsets always covers +/-32 horizontally and +/-16 vertically.
        // Blend in eye space, never against the moving allocation boundary.
        vec3 margin=vec3(32.,16.,32.)-abs(relative);
        float range=smoothstep(1.,8.,min(margin.x,min(margin.y,margin.z)));
        if(range<1.){
            // Outside the fine voxel cache the mesh still knows its own absorption. Only
            // scattered incident energy is added; ballistic RT, clear glass and water are unchanged.
            vec3 pigment=UnitTransmission.rgb;
            float chroma=max(pigment.r,max(pigment.g,pigment.b))-min(pigment.r,min(pigment.g,pigment.b));
            if(chroma>.035){
                vec3 incident=incidentField(pos,vec3(0)).rgb;
                float facet=.42+.58*abs(dot(normalize(face),normalize(relative)));
                radiance+=(1.-range)*facet*incident*pigment*pigment*.94;
            }
        }
        if(range>0.){
            float terminal=max(radiance.r,max(radiance.g,radiance.b));
            // Keep the shape of the actual traced highlights. A constant additive
            // exposure makes a dark facet and an illuminated core read as one slab.
            float scatterGain=mix(.62,1.16,smoothstep(.0004,.045,terminal));
            radiance+=range*scatterGain*illuminatedGlass(pos,normalize(relative),normalize(face));
        }
#endif
        float peak=max(radiance.r,max(radiance.g,radiance.b));
        float colour=(peak-min(radiance.r,min(radiance.g,radiance.b)))/max(.015,peak);
#ifdef LOCAL_FILTER
        // A decreasing gain on the middle of the old curve reversed the order of
        // some neighbouring bright texels. Keep a positive slope into highlights.
        const float knee=.08, lift=2.65, room=1.-lift*knee;
        float distanceAbove=lift*max(peak-knee,0.);
        float mapped=lift*min(peak,knee)+room*distanceAbove/(room+distanceAbove);
        radiance*=mix(1.,mapped/max(peak,.000001),smoothstep(.25,.82,colour));
#else
        radiance*=1.+1.65*smoothstep(.25,.82,colour)*(1.-smoothstep(.18,.92,peak));
#endif
    }
#ifdef PLANAR_WINDOW
    if(waterSurface==0 && Viewport.w>0.)radiance=windowTransmission(tracedWindow,radiance,relative,normalize(transpose(mat3(ViewRotation))*normal));
#endif
    fragColor = vec4(mix(linear_to_srgb(clamp(radiance, 0.0, 1.0)), FogColor.rgb, fade * FogColor.a), 1.0);
    resolved = 1.0;
}
