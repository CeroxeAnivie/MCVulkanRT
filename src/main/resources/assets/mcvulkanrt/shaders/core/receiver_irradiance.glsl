vec2 airLightLevels(vec4 cell){
    int light=int(round(cell.a*255.));return vec2(light&15,light>>4);
}

// Air light levels live at voxel centres. Interpolate along the receiver face
// only: taps behind a wall or across a sealed diagonal cannot light this side.
vec2 surfaceAirLight(vec3 start,vec3 normal,vec4 entrance){
    ivec3 cell=ivec3(floor(start));vec3 delta=fract(start)-.5,an=abs(normal);
    int major=an.x>an.y && an.x>an.z?0:an.y>an.z?1:2;
    int u=(major+1)%3,v=(major+2)%3;
    ivec3 du=ivec3(0),dv=ivec3(0);du[u]=int(sign(delta[u]));dv[v]=int(sign(delta[v]));
    float x=abs(delta[u]),y=abs(delta[v]);
    vec4 a=voxel(cell+du),b=voxel(cell+dv),c=voxel(cell+du+dv);
    bool openA=all(equal(a.rgb,vec3(0))),openB=all(equal(b.rgb,vec3(0)));
    vec4 w=vec4((1.-x)*(1.-y),x*(1.-y),(1.-x)*y,x*y);
    w.yzw*=vec3(bvec3(openA,openB,(openA||openB)&&all(equal(c.rgb,vec3(0)))));
    return (w.x*airLightLevels(entrance)+w.y*airLightLevels(a)+w.z*airLightLevels(b)+w.w*airLightLevels(c))/dot(w,vec4(1));
}

// Incident light only. The raster draw owns the texture, pattern colour and coverage.
vec3 receiverIrradiance(vec3 start, vec3 normal, float shelter) {
    vec4 field=incidentField(start+normal*1.6,normal);
    vec3 behind=incidentField(start-normal*2.4,-normal).rgb;
    float day=smoothstep(-.04,.22,Sun.y)*Sun.w;
    vec3 groundReturn=vec3(.25,.073,.026)*day*field.a*field.a*(1.-.80*max(normal.y,0.));
    vec3 facing=clamp((field.rgb-behind)/max(field.rgb,vec3(.012))*3.+.38,.10,1.);
    vec3 exterior=vec3(1.22,.74,.57)*sqrt(field.rgb)*(.51+.26*(1.-day));
    return mix(field.rgb*facing*1.6,exterior,field.a*field.a)*shelter+groundReturn;
}

// Posed models without a terrain lightmap use the local air volume.
vec3 receiverIrradiance(vec3 start,vec3 normal,vec4 entrance) {
    float shelter=1.;
    vec3 offset=abs(start-EyeInField.xyz);
    float fineWeight=1.-smoothstep(0.,4.,max(max(offset.x,offset.z)-26.,offset.y-10.));
    if(fineWeight>0. && all(equal(entrance.rgb,vec3(0)))){
        vec2 levels=surfaceAirLight(start,normal,entrance);
        shelter=mix(1.,mix(.09+.91*smoothstep(1.,9.,levels.x),1.,smoothstep(1.,10.,levels.y)),fineWeight);
    }
    return receiverIrradiance(start,normal,shelter);
}
