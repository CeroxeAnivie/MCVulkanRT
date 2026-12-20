#ifdef DRY_RELIEF
layout(std140) uniform DrySurfaceFrame { vec4 DrySun; vec4 WindEye; vec4 RainEye; vec4 DryMaterial; vec4 NightSky; vec4 LabFrame; };
#endif
#if defined(DRY_RELIEF) && defined(ALPHA_CUTOUT)
uniform sampler2D HistorySampler;
vec2 stalkOffset(vec3 pos,vec2 uv) {
    #ifdef LAB_TRANSLUCENT
    return vec2(0.);
    #endif
    float nearWeight=1.-smoothstep(14.,28.,length(pos));
    if(nearWeight<=0. || DryMaterial.y==0.)return vec2(0.);
    vec4 tile=textureLod(HistorySampler,uv,0.);
    if(tile.b<.999)return vec2(0.);
    vec2 world=WindEye.xy+pos.xz;
    float wave=sin(dot(world,vec2(.19634954,.09817477))+WindEye.z)+.32*sin(dot(world,vec2(-.29452431,.39269908))+WindEye.w);
    return WIND_AXIS*wave*nearWeight*tile.a*tile.a;
}
#endif
