// Spatially labelled interfaces. Only scalar medium IDs survive a crossing.
#include "terrain_medium_coefficients.glsl"
struct MediumInterface {float distance;vec3 normal;uint incident;uint transmitted;bool found;};
uint lightingMedium=0u;
MediumInterface mediumInterface(vec3 origin,vec3 direction,float end) {
    MediumInterface result=MediumInterface(1e20,vec3(0,1,0),0u,0u,false);
    if(lightingOptions.words[10]==0u) return result;
    payload.instance=0xffffffffu;payload.kind=3u;
    traceRayEXT(sceneTlas,gl_RayFlagsOpaqueEXT,0x20,0,0,0,origin,.001,direction,end,0);
    if(payload.instance==0xffffffffu) return result;
    uint mesh=gsMeshBase(gsInstanceMeshSlot(payload.instance));
    uvec3 indices=gsTriangleIndices(mesh,payload.primitive);
    vec3 a=gsPosition(mesh,indices.x),b=gsPosition(mesh,indices.y),c=gsPosition(mesh,indices.z);
    vec3 normal=normalize(cross(b-a,c-a));
    uvec2 labels=uvec2(round(gsTexcoord(mesh,indices.x)));
    bool entering=dot(normal,direction)<0.0;
    return MediumInterface(payload.distance,entering?normal:-normal,entering?labels.y:labels.x,entering?labels.x:labels.y,true);
}
MediumInterface mediumInterface(vec3 origin,vec3 direction) {return mediumInterface(origin,direction,1e20);}
vec3 mediumSegment(vec3 origin,vec3 direction,float distance,inout uint currentMedium) {
    if(!mediumOutput()) return vec3(1);
    TerrainPayload saved=payload;
    vec3 transmittance=vec3(1);float remaining=min(distance,uintBitsToFloat(lightingOptions.words[8]));
    uint limit=lightingOptions.words[6];
    [[dont_unroll]] for(uint event=0u;event<=limit;event++) {
        MediumInterface hit=mediumInterface(origin,direction,remaining);
        MediumCoefficients incident=mediumCoefficients(currentMedium);
        transmittance*=mediumBeer(incident,min(remaining,hit.distance));
        if(!hit.found||hit.distance>=remaining) {payload=saved;return transmittance;}
        if(event==limit) break;
        float fresnel=mediumFresnel(incident.ior,mediumCoefficients(hit.transmitted).ior,max(0.0,-dot(direction,hit.normal)));
        transmittance*=1.0-fresnel;
        if(max(transmittance.r,max(transmittance.g,transmittance.b))<1e-5) {payload=saved;return vec3(0);}
        remaining-=hit.distance;
        currentMedium=hit.transmitted;
        origin+=direction*(hit.distance+.0015);
    }
    // Bounded query exhaustion must not turn an unvisited interface into a light leak.
    payload=saved;return vec3(0);
}
vec3 mediumVisibility(vec3 origin,vec3 direction,float distance) {
    uint currentMedium=lightingMedium;
    return mediumSegment(origin,direction,distance,currentMedium);
}
float mediumPhase(float cosine,float g) {
    float d=max(1e-4,1.0+g*g-2.0*g*cosine);
    return (1.0-g*g)/(4.0*GS_PI*d*sqrt(d));
}
