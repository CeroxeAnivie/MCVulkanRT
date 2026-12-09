uniform sampler2D BackdropColor;
uniform sampler2D BackdropDepth;

// At an opaque depth edge the fixed point can alternate between two unrelated
// surfaces. Try the three box-face planes through a real depth sample. A plane
// is only a hypothesis: its intersection must be visible at that very pixel.
bool windowBoxReceiver(vec2 seed,vec3 exitView,vec3 outgoing,out vec2 hit){
    ivec2 size=textureSize(BackdropDepth,0),pixel=ivec2(floor(seed*vec2(size)));
    if(any(lessThan(pixel,ivec2(0)))||any(greaterThanEqual(pixel,size)))return false;
    float depth=texelFetch(BackdropDepth,pixel,0).r;if(depth<=0.)return false;
    vec4 samplePoint=ViewFromClip*vec4(2.*(vec2(pixel)+.5)/vec2(size)-1.,depth,1.);
    mat3 toWorld=transpose(mat3(ViewRotation));
    vec3 delta=toWorld*(samplePoint.xyz/samplePoint.w-exitView),direction=toWorld*outgoing;
    float nearest=1e20;
    for(int axis=0;axis<3;axis++){
        if(abs(direction[axis])<1e-5)continue;
        float t=delta[axis]/direction[axis];if(t<=0.||t>=nearest)continue;
        vec3 candidate=exitView+t*outgoing;
        vec4 clip=ProjMat*vec4(candidate,1.);vec2 uv=.5+.5*clip.xy/clip.w;
        ivec2 p=ivec2(floor(uv*vec2(size)));
        if(any(lessThan(p,ivec2(0)))||any(greaterThanEqual(p,size)))continue;
        float observed=texelFetch(BackdropDepth,p,0).r;if(observed<=0.)continue;
        // Compare on the proposed world plane, at the raster sample centre,
        // not at the subpixel projection (a sloped plane has a depth gradient).
        vec4 receiver=ViewFromClip*vec4(2.*(vec2(p)+.5)/vec2(size)-1.,observed,1.);
        vec3 error=toWorld*(receiver.xyz/receiver.w-candidate);
        if(abs(error[axis])>max(.0002,abs(candidate.z)*.00002))continue;
        nearest=t;hit=uv;
    }
    return nearest<1e20;
}

// Parallel entry/exit faces change a ray's origin, not its final direction.
// Resolve its ballistic lobe against the lit opaque scene at display resolution.
// Backed crystals, nonparallel exits and off-screen paths stay with RT.
vec3 windowTransmission(vec3 traced,vec3 scattered,vec3 relative,vec3 outward){
    float range=length(relative);if(range>=8.)return scattered;
    vec3 incoming=relative/range,face=faceforward(outward,incoming,outward);
    float cosine=-dot(face,incoming);if(cosine<=.22)return scattered;
    vec3 entry=relative+EyeInField.xyz;
    ivec3 cell=ivec3(floor(entry-face*.002));vec4 glass=voxel(cell);int tag=int(round(255.*glass.a));
    if(tag<32 || tag>=64 || max(glass.r,max(glass.g,glass.b))<=1.5/255.)return scattered;
    vec3 inside=refract(incoming,face,1./UnitTransmission.w);
    float normalSpeed=max(.001,-dot(inside,face));
    float path=0.;vec3 opticalDepth=vec3(0.);bool open=false;
    if(tag>=48){
        path=.125/normalSpeed;vec3 exitPoint=entry+inside*path;
        if(any(notEqual(ivec3(floor(exitPoint+face*.002)),cell)))return scattered;
        open=all(equal(voxel(ivec3(floor(exitPoint-face*.51))).rgb,vec3(0)));
        opticalDepth=-log(max(UnitTransmission.rgb,vec3(.00001)))*path;
    }else{
        // Adjacent dyes share an IOR. A lateral cell crossing changes absorption,
        // not refraction. Integrate each chord up to the actual glass/air boundary.
        ivec3 stepCell=ivec3(sign(inside));
        vec3 stride=1./max(abs(inside),vec3(1e-7));
        vec3 edge=vec3(cell)+vec3(greaterThan(inside,vec3(0)));
        vec3 crossing=max((edge-entry)*vec3(stepCell),vec3(0))*stride;
        crossing=mix(crossing,vec3(1e20),lessThan(abs(inside),vec3(1e-7)));
        for(int segment=0;segment<12;segment++){
            float end=min(crossing.x,min(crossing.y,crossing.z));
            vec3 pigment=segment==0?UnitTransmission.rgb:glass.rgb;
            opticalDepth-=log(max(pigment,vec3(.00001)))*max(0.,end-path);
            path=end;
            vec3 crossed=vec3(lessThanEqual(crossing,vec3(end)));
            cell+=ivec3(crossed)*stepCell;crossing+=crossed*stride;
            glass=voxel(cell);
            if(all(equal(glass.rgb,vec3(0)))){
                open=dot(crossed,abs(face))>.999 && dot(crossed,crossed)==1.;break;
            }
            int nextTag=int(round(255.*glass.a));
            if(nextTag<32 || nextTag>=48 || max(glass.r,max(glass.g,glass.b))<=1.5/255.)break;
        }
    }
    if(!open)return scattered;
    // The back of this window is air, not a lit backing. Losing the screen
    // intersection at a disocclusion does not turn a ballistic path into a
    // luminous solid. Use the actual ray there, without the solid colour lift.
    float blend=(1.-smoothstep(5.,8.,range))*smoothstep(.22,.5,cosine);
    vec3 fallback=mix(scattered,traced,blend);
    vec3 shift=mat3(ViewRotation)*(inside*path-incoming*dot(inside*path,face)/dot(incoming,face));
    vec3 incident=normalize(viewPosition);
    vec2 uv=gl_FragCoord.xy/Viewport.xy;
    for(int i=0;i<5;i++){
        float depth=texture(BackdropDepth,uv).r;
        vec2 next=gl_FragCoord.xy/Viewport.xy;
        if(depth>0.){
            vec4 point=ViewFromClip*vec4(2.*uv-1.,depth,1.);
            float z=point.z/point.w;
            if(z>=viewPosition.z+(mat3(ViewRotation)*inside).z*path)return fallback;
            vec3 terminal=shift+incident*((z-shift.z)/incident.z);
            vec4 clip=ProjMat*vec4(terminal,1.);next=.5+.5*clip.xy/clip.w;
        }
        if(any(lessThanEqual(next,vec2(0)))||any(greaterThanEqual(next,vec2(1))))return fallback;
        if(all(lessThanEqual(abs(next-uv)*Viewport.xy,vec2(.5)))){uv=next;break;}
        if(i==4){
            vec3 exitView=viewPosition+(mat3(ViewRotation)*inside)*path;
            vec4 clip=ProjMat*vec4(exitView,1.);vec2 start=.5+.5*clip.xy/clip.w;
            // Probe from the near end first; a real foreground leaf takes
            // precedence over a distant tree at the same refracted pixel.
            vec2 resolvedUV;
            if(!windowBoxReceiver(start,exitView,incident,resolvedUV)&&
               !windowBoxReceiver(mix(start,gl_FragCoord.xy/Viewport.xy,.5),exitView,incident,resolvedUV)&&
               !windowBoxReceiver(uv,exitView,incident,resolvedUV))return fallback;
            uv=resolvedUV;break;
        }
        uv=next;
    }
    vec3 transmitted=srgb_to_linear(texture(BackdropColor,uv).rgb)*exp(-opticalDepth);
    float r0=(1.-UnitTransmission.w)/(1.+UnitTransmission.w);
    float reflectance=r0*r0+(1.-r0*r0)*pow(1.-cosine,5.);
    float transmission=(1.-reflectance)/(1.+reflectance);
    return mix(fallback,transmitted,transmission*blend);
}
