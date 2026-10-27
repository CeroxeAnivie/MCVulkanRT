// The host owns Minecraft radiometry/material mapping; API 5.2 owns boundary layout and path semantics.
vec3 cameraMediumSource=vec3(0),cameraMediumTransmittance=vec3(1);
GpuScenePayload terrainMediumHit() {
    GpuScenePayload hit;
    uint instance=payload.instance;
    hit.state=uvec4(1u,payload.backFace!=0u?GS_PAYLOAD_BACK_FACE:GS_PAYLOAD_RADIANCE_QUERY,0u,0u);
    hit.mediumBoundary=uvec4(instance,
        gsInstanceWord(instance,GPU_SCENE_INSTANCE_MEDIUM_BOUNDARY_PRIORITY_WORD),
        gsInstanceWord(instance,GPU_SCENE_INSTANCE_MEDIUM_BOUNDARY_ORIENTATION_WORD),
        gsInstanceWord(instance,GPU_SCENE_INSTANCE_MEDIUM_BOUNDARY_FLAGS_WORD));
    return hit;
}
float terrainRandom(uvec2 pixel,uint sampleIndex,uint event) {
    uint seed=pixel.x*1973u+pixel.y*9277u+sampleIndex*26699u+event*31847u+89173u;
    seed^=seed>>16u;seed*=2246822519u;seed^=seed>>13u;seed*=3266489917u;seed^=seed>>16u;
    return float(seed>>8u)/16777216.0;
}
float terrainPhase(float cosine,float anisotropy) {
    float denominator=max(1.0+anisotropy*anisotropy-2.0*anisotropy*cosine,.0001);
    return (1.0-anisotropy*anisotropy)/(4.0*GS_PI*denominator*sqrt(denominator));
}
vec3 terrainRoughNormal(vec3 geometric,float roughness,uvec2 pixel,uint sampleIndex,uint event) {
    float alpha=max(roughness*roughness,.0001);
    float u=terrainRandom(pixel,sampleIndex*2u+37u,event),v=terrainRandom(pixel,sampleIndex*2u+71u,event);
    float cosine=sqrt((1.0-v)/max(1.0+(alpha*alpha-1.0)*v,1e-6));
    float sine=sqrt(max(0.0,1.0-cosine*cosine)),phi=2.0*GS_PI*u;
    vec3 axis=abs(geometric.y)<.999?vec3(0,1,0):vec3(1,0,0);
    vec3 tangent=normalize(cross(axis,geometric));
    return normalize(tangent*(sine*cos(phi))+cross(geometric,tangent)*(sine*sin(phi))+geometric*cosine);
}
GsMediumPath terrainPathTo(vec3 position) {
    GsMediumPath path=gsCameraMediumPath();
    vec3 origin=gsFrameCameraPosition(),delta=position-origin;
    float remaining=length(delta);if(remaining<=.003) return path;
    vec3 direction=delta/remaining;
    [[dont_unroll]] for(uint event=0u;event<32u&&remaining>.003;event++) {
        payload.kind=6u;payload.instance=GS_INVALID_SLOT;
        // Closed medium volumes have active, double-sided, untextured boundaries.
        traceRayEXT(sceneTlas,gl_RayFlagsOpaqueEXT,8,0,0,0,origin,.001,direction,remaining-.002,0);
        if(payload.instance==GS_INVALID_SLOT) break;
        path=gsCrossMediumBoundary(path,terrainMediumHit());
        if(path.depth>GS_MEDIUM_PATH_CAPACITY) break;
        float advance=payload.distance+.0015;origin+=direction*advance;remaining-=advance;
    }
    return path;
}
vec3 terrainMediumVisibility(vec3 origin,vec3 direction,float maximumDistance) {
    uint queryMask=0xeu;
    if(!referenceTraversal()) {
        // Mask 4 contains only surfaces proven opaque over every animation frame.
        // Such a blocker makes the complete medium/translucency product zero,
        // regardless of intersection order; reject it before building a path.
        payload.instance=0u;payload.kind=5u;
        traceRayEXT(sceneTlas,gl_RayFlagsOpaqueEXT|gl_RayFlagsTerminateOnFirstHitEXT|gl_RayFlagsSkipClosestHitShaderEXT,
                4,0,0,0,origin,.001,direction,max(maximumDistance,.0011),0);
        if(payload.instance!=GS_INVALID_SLOT) return vec3(0);
        queryMask=0xau;
    }
    GsMediumPath path=lightingMediumPath;
    vec3 transmission=vec3(1);
    float remaining=maximumDistance;
    // The quality bound limits bulk integration, never the caller's real occlusion ray.
    float integrationRemaining=uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_MAX_DISTANCE_WORD]);
    uint events=clamp(gsFrame.words[GPU_SCENE_FRAME_OPTICAL_MAX_EVENTS_WORD],1u,32u);
    [[dont_unroll]] for(uint event=0u;event<events;event++) {
        payload.kind=5u;payload.instance=GS_INVALID_SLOT;
        traceRayEXT(sceneTlas,gl_RayFlagsNoOpaqueEXT,queryMask,0,0,0,origin,.001,direction,max(remaining,.0011),0);
        TerrainPayload hit=payload;
        float distance=hit.instance==GS_INVALID_SLOT?remaining:hit.distance;
        GsMediumCoefficients medium=gsCurrentMedium(path);
        transmission*=exp(-max(medium.extinction*medium.density,vec3(0))*min(distance,integrationRemaining));
        if(hit.instance==GS_INVALID_SLOT) return transmission;
        GpuScenePayload boundary=terrainMediumHit();Surface surface=hitSurface(origin,direction);
        uint material=gsTriangleMaterialSlot(gsMeshBase(gsInstanceMeshSlot(hit.instance)),hit.primitive)*GPU_SCENE_MATERIAL_RECORD_WORDS;
        if(boundary.mediumBoundary.w==0u) {
            uint blend=(gsMaterials.words[material+GPU_SCENE_MATERIAL_FLAGS_WORD]>>1u)&7u;
            if(blend!=GPU_SCENE_BLEND_TRANSLUCENT) return vec3(0);
            float pass=uintBitsToFloat(gsMaterials.words[material+GPU_SCENE_MATERIAL_TRANSMISSION_WORD]);
            transmission*=mix(vec3(1),surface.albedo*pass,surface.opacity);
        } else {
            GsMediumPath next=gsCrossMediumBoundary(path,boundary);
            if(next.depth>GS_MEDIUM_PATH_CAPACITY) return vec3(0);
            float nextIor=gsCurrentMedium(next).ior;
            if(abs(medium.ior-nextIor)>1e-5) transmission*=1.0-gsDielectricFresnel(medium.ior,nextIor,clamp(dot(-direction,surface.geometricNormal),0.0,1.0));
            path=next;
        }
        if(max(transmission.r,max(transmission.g,transmission.b))<.0001) return vec3(0);
        float advance=distance+.0015;origin+=direction*advance;remaining-=advance;
        integrationRemaining=max(0.0,integrationRemaining-advance);
        if(remaining<=.001) return transmission;
    }
    return vec3(0);
}
vec3 terrainMediumSource(GsMediumPath path,vec3 origin,vec3 direction,float distance) {
    lightingMediumPath=path;lightingMediumValid=true;
    GsMediumCoefficients medium=gsCurrentMedium(path);
    vec3 extinction=max(medium.extinction*medium.density,vec3(0));
    vec3 scattering=max(medium.scattering*medium.density,vec3(0));
    vec3 emission=max(medium.emission*medium.density,vec3(0));
    if(max(scattering.r,max(scattering.g,scattering.b))==0.0 && max(emission.r,max(emission.g,emission.b))==0.0) return vec3(0);
    vec3 source=emission;
    if(any(greaterThan(scattering,vec3(0)))) {
        uint steps=clamp(gsFrame.words[GPU_SCENE_FRAME_SCATTERING_STEPS_WORD],1u,64u);
        vec3 integrated=vec3(0);
        float interval=distance/float(steps);
        vec3 sun=-normalize(gsFrameVec3(GPU_SCENE_FRAME_SUN_DIRECTION_WORD));
        [[dont_unroll]] for(uint i=0u;i<steps;i++) {
            float t=(float(i)+.5)*interval;vec3 position=origin+direction*t;
            vec3 incident=gsFrameVec3(GPU_SCENE_FRAME_SKY_COLOR_WORD)*uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_AMBIENT_INTENSITY_WORD]);
            float daylight=uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_SUN_INTENSITY_WORD]);
            if(daylight>.001) incident+=gsFrameVec3(GPU_SCENE_FRAME_SUN_COLOR_WORD)*daylight*terrainPhase(dot(sun,-direction),medium.g)
                    *lightVisibility(position,sun,uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_MAX_DISTANCE_WORD]));
            incident+=localLighting(position,direction,0.0,true)/(4.0*GS_PI);
            incident+=dynamicLighting(position,direction,true)/(4.0*GS_PI);
            integrated+=exp(-extinction*t)*scattering*incident*interval;
        }
        vec3 emissionIntegral=mix(vec3(distance),(vec3(1)-exp(-extinction*distance))/max(extinction,vec3(1e-8)),greaterThan(extinction,vec3(1e-8)));
        return integrated+emission*emissionIntegral;
    }
    vec3 integral=mix(vec3(distance),(vec3(1)-exp(-extinction*distance))/max(extinction,vec3(1e-8)),greaterThan(extinction,vec3(1e-8)));
    return source*integral;
}
vec3 terrainLinearToSrgb(vec3 color);
vec3 terrainOpticalSurface(Surface surface,uint instance,uint primitive,vec2 attributes) {
    uint mesh=gsMeshBase(gsInstanceMeshSlot(instance));uvec3 indices=gsTriangleIndices(mesh,primitive);vec3 b=gsBarycentrics(attributes);
    vec2 light=gsOptionalOffsetPresent(mesh,GPU_SCENE_MESH_LIGHTMAP_COORDINATE_OFFSET_WORD)
        ?gsLightmapCoordinate(mesh,indices.x)*b.x+gsLightmapCoordinate(mesh,indices.y)*b.y+gsLightmapCoordinate(mesh,indices.z)*b.z
        :gsInstanceLightmapCoordinate(instance);
    uint material=gsTriangleMaterialSlot(mesh,primitive)*GPU_SCENE_MATERIAL_RECORD_WORDS;
    vec3 nativeColor=gsUnpackRgba8(gsMaterials.words[material+GPU_SCENE_MATERIAL_BASE_COLOR_WORD]).rgb
        *gsTriangleLightmapModulatedColor(mesh,indices,b,instance).rgb;
    uint textureSlot=gsMaterials.words[material+GPU_SCENE_MATERIAL_BASE_COLOR_TEXTURE_WORD];
    if(textureSlot!=GS_INVALID_SLOT) nativeColor*=terrainLinearToSrgb(gsSampleTexture(textureSlot,gsTriangleTexcoord(mesh,indices,b)).rgb);
    // Match native texture * interpolated(vertex color * lightmap), then apply the
    // same RT correction used by the unchanged raster receiver. No replacement exposure.
    vec3 local=localLighting(surface.position,surface.normal,light.x),dynamic=dynamicLighting(surface.position,surface.normal);
    vec3 gain=vec3(1)-.75*(vec3(light.x)-min(max(local,dynamic),vec3(light.x)));
    gain+=12.0*max(dynamic-vec3(light.x),vec3(0))*(1.0-light.x);
    float sky=.55*light.y*(1.0-light.x)*clamp(uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_SUN_INTENSITY_WORD]),0.0,1.0);
    vec3 toSun=-normalize(gsFrameVec3(GPU_SCENE_FRAME_SUN_DIRECTION_WORD));
    if(sky>.001&&dot(surface.normal,toSun)>.001) gain-=sky*(vec3(1)-lightVisibility(surface.position+surface.geometricNormal*.003,toSun,1.0e20));
    return gsSrgbToLinear(clamp(nativeColor*gain,vec3(0),vec3(1)))+indirectDiffuse(surface);
}
struct TerrainOpticalBranch {vec3 origin;vec3 direction;vec3 throughput;GsMediumPath path;uint event;float integrationRemaining;};
vec3 terrainOpticalPath(vec3 origin,vec3 direction,GsMediumPath path,uvec2 pixel,uint sampleIndex,uint branch,out bool participated) {
    vec3 radiance=vec3(0),throughput=vec3(1);
    participated=path.depth!=0u;bool split=false;
    uint events=clamp(gsFrame.words[GPU_SCENE_FRAME_OPTICAL_MAX_EVENTS_WORD],1u,32u);
    float maximumDistance=uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_MAX_DISTANCE_WORD]);
    float integrationRemaining=maximumDistance;
    TerrainOpticalBranch pending[8];uint pendingCount=0u,startEvent=0u;
    [[dont_unroll]] for(uint work=0u;work<64u;work++) {
      [[dont_unroll]] for(uint event=startEvent;event<events;event++) {
        payload.instance=GS_INVALID_SLOT;payload.kind=3u;
        // Medium quality bounds the integrated segment, never the actual scene query.
        // A farther receiver must remain a receiver instead of being replaced with sky.
        traceRayEXT(sceneTlas,gl_RayFlagsNoOpaqueEXT,0x9,0,0,0,origin,.001,direction,1.0e20,0);
        TerrainPayload hit=payload;
        float distance=hit.instance==GS_INVALID_SLOT?maximumDistance:hit.distance;
        float integrationDistance=min(distance,integrationRemaining);
        // Both lanes share the pre-interface segment; count its emission/scattering once.
        vec3 segmentSource=terrainMediumSource(path,origin,direction,integrationDistance);
        radiance+=throughput*segmentSource*(split?1.0:.5);
        GsMediumCoefficients medium=gsCurrentMedium(path);
        vec3 segmentTransmittance=exp(-max(medium.extinction*medium.density,vec3(0))*integrationDistance);
        integrationRemaining=max(0.0,integrationRemaining-distance);
        if(event==0u&&sampleIndex==0u&&branch==0u) {
            cameraMediumSource=segmentSource;cameraMediumTransmittance=segmentTransmittance;
        }
        throughput*=segmentTransmittance;
        if(!participated&&gsFrame.words[GPU_SCENE_FRAME_MEDIUM_BOUNDARY_COUNT_WORD]==0u) break;
        if(hit.instance==GS_INVALID_SLOT) {
            radiance+=throughput*gsFrameVec3(GPU_SCENE_FRAME_SKY_COLOR_WORD)*(split?1.0:.5);break;
        }
        payload=hit;GpuScenePayload boundary=terrainMediumHit();
        // This contribution is discarded unless an actual interface participated.
        // Keep the camera-medium integral above, avoid unused surface/GI work.
        if(!participated && boundary.mediumBoundary.w==0u) break;
        Surface surface=hitSurface(origin,direction);
        if(boundary.mediumBoundary.w==0u) {
            lightingMediumPath=path;lightingMediumValid=true;
            radiance+=throughput*terrainOpticalSurface(surface,hit.instance,hit.primitive,hit.attributes)*(split?1.0:.5);break;
        }
        participated=true;
        GsMediumPath next=gsCrossMediumBoundary(path,boundary);
        if(next.depth>GS_MEDIUM_PATH_CAPACITY) break;
        vec2 iors=vec2(medium.ior,gsCurrentMedium(next).ior);
        if(abs(iors.x-iors.y)<1e-5) {
            // Shared cell closures update membership, but are not optical interfaces.
            path=next;origin=surface.position+direction*.0015;continue;
        }
        uint material=gsTriangleMaterialSlot(gsMeshBase(gsInstanceMeshSlot(hit.instance)),hit.primitive)*GPU_SCENE_MATERIAL_RECORD_WORDS;
        float roughness=uintBitsToFloat(gsMaterials.words[material+GPU_SCENE_MATERIAL_ROUGHNESS_WORD]);
        vec3 normal=terrainRoughNormal(surface.geometricNormal,roughness,pixel,sampleIndex,event);
        if(dot(direction,normal)>-.001) normal=surface.geometricNormal;
        float fresnel=gsDielectricFresnel(iors.x,iors.y,clamp(dot(-direction,normal),0.0,1.0));
        vec3 refracted=refract(direction,normal,iors.x/iors.y);
        bool reflection;
        if(!split) {
            reflection=branch==0u;
            throughput*=reflection?fresnel:1.0-fresnel;split=true;
        } else if(fresnel>.0001&&fresnel<.9999&&pendingCount<8u
                &&max(throughput.r,max(throughput.g,throughput.b))*min(fresnel,1.0-fresnel)>.0001) {
            // Deterministically retain both visible Fresnel contributions. The old
            // one-bit choice produced black speckles with a single sample and no history.
            vec3 reflected=normalize(reflect(direction,normal));
            pending[pendingCount++]=TerrainOpticalBranch(surface.position+reflected*.0015,reflected,throughput*fresnel,path,event+1u,integrationRemaining);
            throughput*=1.0-fresnel;reflection=false;
        } else {
            reflection=fresnel>=.5;
            throughput*=reflection?fresnel:1.0-fresnel;
        }
        if(!reflection && dot(refracted,refracted)<1e-8) break;
        if(max(throughput.r,max(throughput.g,throughput.b))<.0001) break;
        if(reflection) direction=normalize(reflect(direction,normal));
        else {
            direction=normalize(refracted);path=next;
            if(abs(iors.x-iors.y)>1e-5) throughput*=uintBitsToFloat(gsMaterials.words[material+GPU_SCENE_MATERIAL_TRANSMISSION_WORD]);
        }
        origin=surface.position+direction*.0015;
      }
      if(pendingCount==0u) break;
      TerrainOpticalBranch nextBranch=pending[--pendingCount];
      origin=nextBranch.origin;direction=nextBranch.direction;throughput=nextBranch.throughput;path=nextBranch.path;
      startEvent=nextBranch.event;split=true;
      integrationRemaining=nextBranch.integrationRemaining;
    }
    return radiance;
}
vec3 terrainLinearToSrgb(vec3 color) {
    return mix(color*12.92,1.055*pow(max(color,vec3(0)),vec3(1.0/2.4))-.055,greaterThan(color,vec3(.0031308)));
}
vec4 terrainOptics(vec3 origin,vec3 direction,uvec2 pixel) {
    if(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_BOUNDARY_COUNT_WORD]==0u&&uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_DENSITY_WORD])==0.0) return vec4(0);
    uint samples=clamp(gsFrame.words[GPU_SCENE_FRAME_OPTICAL_SAMPLES_WORD],1u,8u);
    vec3 sum=vec3(0);bool anyMedium=false;
    [[dont_unroll]] for(uint sampleIndex=0u;sampleIndex<samples;sampleIndex++) {
        [[dont_unroll]] for(uint branch=0u;branch<2u;branch++) {
            if(branch!=0u&&gsFrame.words[GPU_SCENE_FRAME_MEDIUM_BOUNDARY_COUNT_WORD]==0u) continue;
            bool participated;
            vec3 contribution=terrainOpticalPath(origin,direction,gsCameraMediumPath(),pixel,sampleIndex,branch,participated);
            if(participated) {sum+=contribution;anyMedium=true;}
            else if(sampleIndex==0u && branch==0u) return vec4(0);
        }
    }
    return anyMedium?vec4(terrainLinearToSrgb(clamp(sum/float(samples),vec3(0),vec3(1))),1):vec4(0);
}
