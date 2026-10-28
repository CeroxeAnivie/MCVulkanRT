// Included after ordinary surface lighting. No recursive calls or per-path medium arrays.
vec3 mediumIntegral(MediumCoefficients medium,float distance) {
    vec3 t=mediumBeer(medium,distance);
    return vec3(medium.extinction.x>1e-7?(1.0-t.x)/medium.extinction.x:distance,
        medium.extinction.y>1e-7?(1.0-t.y)/medium.extinction.y:distance,
        medium.extinction.z>1e-7?(1.0-t.z)/medium.extinction.z:distance);
}
vec3 mediumSource(MediumCoefficients medium,uint mediumId,vec3 origin,vec3 direction,float distance) {
    // An inside-medium camera has no exterior primary segment. Its integral is exactly zero;
    // do not issue eight light/medium queries at the camera only to multiply every result by ds=0.
    if(distance<=0.0&&(lightingOptions.words[0]&1024u)==0u) return vec3(0);
    vec3 source=medium.emission;
    if(max(medium.scattering.r,max(medium.scattering.g,medium.scattering.b))<=0.0) return source*mediumIntegral(medium,distance);
    vec3 sky=gsFrameVec3(GPU_SCENE_FRAME_SKY_COLOR_WORD);
    vec3 sun=-normalize(gsFrameVec3(GPU_SCENE_FRAME_SUN_DIRECTION_WORD));
    vec3 sunlight=gsFrameVec3(GPU_SCENE_FRAME_SUN_COLOR_WORD)*uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_SUN_INTENSITY_WORD]);
    uint previousMedium=lightingMedium;lightingMedium=mediumId;
    // Constant emission and isotropic sky integrate analytically; occluded lights keep every configured sample.
    uint steps=lightingOptions.words[7];vec3 result=(source+medium.scattering*sky)*mediumIntegral(medium,distance);float ds=distance/float(steps);
    vec3 phaseSun=sunlight*mediumPhase(dot(direction,sun),medium.g);
    [[dont_unroll]] for(uint step=0u;step<steps;step++) {
        float t=(float(step)+.5)*ds;vec3 point=origin+direction*t;
        vec3 local=max(localLighting(point,vec3(0),0.0),dynamicLighting(point,vec3(0)))/(4.0*GS_PI);
        vec3 incident=local;
        if(max(sunlight.r,max(sunlight.g,sunlight.b))>.001) incident+=phaseSun*lightVisibility(point,sun,1e20);
        result+=mediumBeer(medium,t)*medium.scattering*incident*ds;
    }
    lightingMedium=previousMedium;
    return result;
}
vec3 opticalSurface(vec3 origin,vec3 direction) {
    Surface surface=hitSurface(origin,direction);
    uint mesh=gsMeshBase(gsInstanceMeshSlot(payload.instance));
    uvec3 indices=gsTriangleIndices(mesh,payload.primitive);vec3 b=gsBarycentrics(payload.attributes);
    vec2 uv=gsLightmapCoordinate(mesh,indices.x)*b.x+gsLightmapCoordinate(mesh,indices.y)*b.y+gsLightmapCoordinate(mesh,indices.z)*b.z;
    vec3 nativeLight=pow(max(gsSampleLightmap(uv).rgb,vec3(0)),vec3(2.2));
    uint material=gsTriangleMaterialSlot(mesh,payload.primitive)*GPU_SCENE_MATERIAL_RECORD_WORDS;
    vec3 emission=gsUnpackRgba8(gsMaterials.words[material+GPU_SCENE_MATERIAL_EMISSIVE_COLOR_WORD]).rgb
        *uintBitsToFloat(gsMaterials.words[material+GPU_SCENE_MATERIAL_EMISSIVE_STRENGTH_WORD]);
    return surface.albedo*max(nativeLight,incidentDiffuse(surface))+indirectDiffuse(surface)+emission;
}
float opticalRandom(uvec2 pixel,uint sampleIndex,uint event,uint branch) {
    uint value=pixel.x*1973u+pixel.y*9277u+sampleIndex*26699u+event*31847u+branch*1013u+911u;
    value=(value^(value>>16u))*0x7feb352du;value=(value^(value>>15u))*0x846ca68bu;
    return float((value^(value>>16u))>>8u)*(1.0/16777216.0);
}
// Heitz visible GGX normals; a fixed pixel/sample sequence avoids temporal ghost history.
vec3 opticalNormal(vec3 normal,vec3 direction,float roughness,uvec2 pixel,uint sampleIndex,uint event,uint branch) {
    if(roughness<=0.0) return normal;
    vec3 tangent=normalize(cross(abs(normal.y)<.999?vec3(0,1,0):vec3(1,0,0),normal)),bitangent=cross(normal,tangent);
    vec3 view=vec3(dot(-direction,tangent),dot(-direction,bitangent),dot(-direction,normal));
    float alpha=max(.001,roughness*roughness);
    vec3 vh=normalize(vec3(alpha*view.xy,max(1e-5,view.z)));
    vec3 t1=vh.z<.99999?normalize(cross(vec3(0,0,1),vh)):vec3(1,0,0),t2=cross(vh,t1);
    float radius=sqrt(opticalRandom(pixel,sampleIndex,event,branch+17u));
    float angle=2.0*GS_PI*opticalRandom(pixel,sampleIndex,event,branch+37u);
    float a=radius*cos(angle),b=radius*sin(angle),s=.5*(1.0+vh.z);
    b=(1.0-s)*sqrt(max(0.0,1.0-a*a))+s*b;
    vec3 nh=a*t1+b*t2+sqrt(max(0.0,1.0-a*a-b*b))*vh;
    vec3 micro=normalize(vec3(alpha*nh.xy,max(0.0,nh.z)));
    vec3 result=normalize(tangent*micro.x+bitangent*micro.y+normal*micro.z);
    return dot(result,-direction)>0.0?result:normal;
}
vec3 opticalBranch(vec3 origin,vec3 direction,vec3 weight,uint currentMedium,uvec2 pixel,uint sampleIndex,uint branch,uint eventStart) {
    vec3 radiance=vec3(0);float remaining=uintBitsToFloat(lightingOptions.words[8]);uint limit=lightingOptions.words[6];
    [[dont_unroll]] for(uint event=eventStart;event<=limit;event++) {
        MediumInterface boundary=mediumInterface(origin,direction,remaining);
        payload.instance=0xffffffffu;payload.kind=4u;
        // Include world features and the third-person player; hand-only geometry has a separate projection.
        // A surface beyond this interface belongs to a different reflection/refraction segment.
        // Keep the original .002 receiver/interface tie range, including a surface just behind it.
        float surfaceEnd=(lightingOptions.words[0]&256u)!=0u?remaining:min(remaining,boundary.distance+.002);
        // Only certified, active, double-sided opaque native terrain has FORCE_OPAQUE.
        // NoOpaque would undo that proof for every optical segment; all other geometry
        // retains its ordinary any-hit path, including cutouts, features and the player.
        uint surfaceFlags=referenceTraversal()||(lightingOptions.words[0]&512u)!=0u?gl_RayFlagsNoOpaqueEXT:0u;
        traceRayEXT(sceneTlas,surfaceFlags,0x7,0,0,0,origin,.001,direction,surfaceEnd,0);
        TerrainPayload surfaceHit=payload;
        float surfaceDistance=payload.instance==0xffffffffu?remaining:payload.distance;
        float distance=min(remaining,min(surfaceDistance,boundary.distance));
        MediumCoefficients medium=mediumCoefficients(currentMedium);
        radiance+=weight*mediumSource(medium,currentMedium,origin,direction,distance);
        weight*=mediumBeer(medium,distance);
        if(surfaceDistance<=boundary.distance+.002 || !boundary.found || boundary.distance>=remaining) {
            payload=surfaceHit;
            lightingMedium=currentMedium;
            radiance+=weight*(payload.instance==0xffffffffu?gsSkyRadiance(direction):opticalSurface(origin,direction));
            break;
        }
        if(event==limit) break;
        MediumCoefficients next=mediumCoefficients(boundary.transmitted);
        vec3 normal=opticalNormal(boundary.normal,direction,max(medium.roughness,next.roughness),pixel,sampleIndex,event,branch);
        float fresnel=mediumFresnel(medium.ior,next.ior,max(0.0,-dot(direction,normal)));
        vec3 crossing=origin+direction*distance;
        vec3 transmitted=refract(direction,normal,medium.ior/next.ior);
        if(fresnel>=1.0 || opticalRandom(pixel,sampleIndex,event,branch)<fresnel) direction=reflect(direction,normal);
        else {direction=normalize(transmitted);weight*=pow(medium.ior/next.ior,2.0);currentMedium=boundary.transmitted;}
        remaining-=distance;origin=crossing+direction*.0015;
        if(max(weight.r,max(weight.g,weight.b))<1e-6) break;
    }
    return radiance;
}
bool opticalReceiver(MediumInterface first,float receiverDistance) {
    return first.found&&(first.incident!=0u||first.distance<receiverDistance-.002);
}
vec4 opticalRadiance(vec3 origin,vec3 direction,float receiverDistance,MediumInterface first,uvec2 pixel) {
    if(!mediumOutput()||(lightingOptions.words[0]&64u)!=0u) return vec4(0);
    bool inside=first.found&&first.incident!=0u;
    bool opticalActive=opticalReceiver(first,receiverDistance);
    MediumCoefficients a=mediumCoefficients(first.incident),b=mediumCoefficients(first.transmitted);
    float primaryDistance=inside?0.0:min(opticalActive?first.distance:receiverDistance,uintBitsToFloat(lightingOptions.words[8]));
    vec3 primarySource=mediumSource(a,first.incident,origin,direction,primaryDistance);
    if(!opticalActive) return vec4(sqrt(clamp(primarySource/16.0,0.0,1.0)),0.0);
    // Serial Fresnel branches at the first interface; later branches use an unbiased fixed pixel sequence.
    // Default one sample still evaluates both primary reflection and primary transmission.
    uint samples=lightingOptions.words[9];vec3 result=primarySource*float(samples);
    [[dont_unroll]] for(uint sampleIndex=0u;sampleIndex<samples;sampleIndex++) {
        vec3 normal=opticalNormal(first.normal,direction,max(a.roughness,b.roughness),pixel,sampleIndex,0u,0u);
        float fresnel=mediumFresnel(a.ior,b.ior,max(0.0,-dot(direction,normal)));
        vec3 attenuation=mediumBeer(a,first.distance),crossing=origin+direction*first.distance;
        uint branches=inside?1u:2u;
        [[dont_unroll]] for(uint branch=0u;branch<branches;branch++) {
            vec3 pathOrigin=origin,pathDirection=direction,pathWeight=vec3(1);
            uint pathMedium=first.incident;
            if(!inside) {
                if((branch==0u&&fresnel<=0.0)||(branch==1u&&fresnel>=1.0)) continue;
                pathDirection=branch==0u?reflect(direction,normal):normalize(refract(direction,normal,a.ior/b.ior));
                pathWeight=attenuation*(branch==0u?fresnel:(1.0-fresnel)*pow(a.ior/b.ior,2.0));
                pathOrigin=crossing+pathDirection*.0015;
                if(branch==1u) pathMedium=first.transmitted;
            }
            result+=opticalBranch(pathOrigin,pathDirection,pathWeight,pathMedium,pixel,sampleIndex,branch,inside?0u:1u);
        }
    }
    return vec4(sqrt(clamp(result/(16.0*float(samples)),0.0,1.0)),1.0);
}
