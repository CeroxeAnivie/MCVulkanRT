// Homogeneous coefficients and exact dielectric interface response.
struct MediumCoefficients {vec3 extinction;vec3 scattering;vec3 emission;float ior;float roughness;float g;};
bool mediumOutput() {
#ifdef MCVULKANRT_NO_MEDIA
    return false;
#else
    return (lightingOptions.words[0]&128u)!=0u;
#endif
}
MediumCoefficients mediumCoefficients(uint id) {
    if(id==0u) {
        float density=uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_DENSITY_WORD]);
        return MediumCoefficients(gsFrameVec3(GPU_SCENE_FRAME_MEDIUM_EXTINCTION_WORD)*density,
            gsFrameVec3(GPU_SCENE_FRAME_MEDIUM_SCATTERING_WORD)*density,
            gsFrameVec3(GPU_SCENE_FRAME_MEDIUM_EMISSION_WORD)*density,
            max(1.0,uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_IOR_WORD])),0.0,
            uintBitsToFloat(gsFrame.words[GPU_SCENE_FRAME_MEDIUM_PHASE_ANISOTROPY_WORD]));
    }
    uint p=16u+id*16u;
    return MediumCoefficients(vec3(uintBitsToFloat(lightingOptions.words[p]),uintBitsToFloat(lightingOptions.words[p+1u]),uintBitsToFloat(lightingOptions.words[p+2u])),
        vec3(uintBitsToFloat(lightingOptions.words[p+4u]),uintBitsToFloat(lightingOptions.words[p+5u]),uintBitsToFloat(lightingOptions.words[p+6u])),
        vec3(uintBitsToFloat(lightingOptions.words[p+8u]),uintBitsToFloat(lightingOptions.words[p+9u]),uintBitsToFloat(lightingOptions.words[p+10u])),
        uintBitsToFloat(lightingOptions.words[p+3u]),uintBitsToFloat(lightingOptions.words[p+7u]),uintBitsToFloat(lightingOptions.words[p+11u]));
}
float mediumFresnel(float ni,float nt,float cosine) {
    float sinT2=(ni/nt)*(ni/nt)*max(0.0,1.0-cosine*cosine);
    if(sinT2>=1.0) return 1.0;
    float cosT=sqrt(1.0-sinT2);
    float rs=(ni*cosine-nt*cosT)/max(1e-6,ni*cosine+nt*cosT);
    float rp=(ni*cosT-nt*cosine)/max(1e-6,ni*cosT+nt*cosine);
    return clamp(.5*(rs*rs+rp*rp),0.0,1.0);
}
vec3 mediumBeer(MediumCoefficients medium,float distance) {return exp(-medium.extinction*max(0.0,distance));}
