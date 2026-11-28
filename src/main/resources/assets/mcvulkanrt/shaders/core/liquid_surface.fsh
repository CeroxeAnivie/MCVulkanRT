#version 330
uniform sampler2D DepthSampler;
uniform sampler2D LiquidVisibilitySampler;
uniform sampler2D ParticleDepthSampler;
#ifdef DIELECTRIC_COVERAGE
uniform sampler2D DielectricCoverageSampler;
#endif
uniform sampler2D SceneSampler;
uniform sampler2D NativeSampler;
uniform sampler2D OpticalDepthSampler;
uniform sampler2D LightSampler;
layout(std140) uniform LiquidFrame {
    mat4 WorldFromClip; mat4 ClipFromWorld; vec4 EyeOffset; vec4 Interior; vec4 SourceColor;
    vec4 Control; vec4 SkyColor; vec4 SunDirection; vec4 SunColor; vec4 WorldOrigin;
};
in vec3 extinction;
in vec2 surfaceSlope;
in vec3 relativePosition;
in vec4 fluidColor;
flat in uint fluidLight;
in vec4 fluidOptics;
out vec4 fragColor;
vec3 linearColor(vec3 c){return pow(max(c,vec3(0.0)),vec3(2.2));}
vec3 pointAt(vec2 uv,float depth){vec4 p=WorldFromClip*vec4(uv*2.0-1.0,depth,1.0);return p.xyz/p.w;}

// Integer lattice modes close at the wrapped world origin and animation clock.
// Fade each mode at its own pixel footprint to keep distant emissive liquids stable.
const float TURN=6.28318530718;
vec2 wave(vec2 world,vec2 lattice,float drift,float phase){
    vec2 frequency=lattice*(TURN/16.0);
    float angle=dot(world,frequency)+drift*(Control.z*(TURN/64.0))+phase;
    float resolvable=1.0-smoothstep(.45,1.7,fwidth(angle));
    return vec2(sin(angle),cos(angle))*resolvable;
}

// Walk in projected space with perspective-correct positions. An exponential
// world-space march skipped entire depth crossings and painted a stripe per step.
bool reflection(vec3 p,vec3 direction,bool lava,out vec2 hitUv,out float hitTravel,out float hitConfidence){
    hitUv=vec2(0.0);hitTravel=Control.x;hitConfidence=0.0;
    float reach=48.0;
    vec4 a=ClipFromWorld*vec4(p,1.0),b=ClipFromWorld*vec4(p+direction*reach,1.0);
    if(a.w<=0.0)return false;
    if(b.w<=.05){reach*=clamp((a.w-.05)/(a.w-b.w),0.0,1.0);b=ClipFromWorld*vec4(p+direction*reach,1.0);}
    if(b.w<=0.0||reach<.1)return false;
    vec2 start=a.xy/a.w*.5+.5,finish=b.xy/b.w*.5+.5,delta=finish-start;
    float extent=1.0;
    for(int axis=0;axis<2;axis++){
        if(delta[axis]>0.0)extent=min(extent,(.997-start[axis])/delta[axis]);
        if(delta[axis]<0.0)extent=min(extent,(.003-start[axis])/delta[axis]);
    }
    extent=clamp(extent,0.0,1.0);
    // Include the interval touching the interface. Starting at step one skipped
    // nearby walls entirely and left a dark fallback band along the waterline.
    float initialDepth=textureLod(DepthSampler,start,0.0).r;
    // Window depth interpolates linearly along the projected line. With reversed Z,
    // a positive scene-minus-ray depth is a crossing behind the opaque surface.
    float startZ=a.z/a.w,endZ=b.z/b.w;
    float previous=initialDepth-startZ;
    bool hadPrevious=initialDepth>0.0&&previous<0.0;float previousS=0.0;
    int steps=lava?24:12;
    for(int i=1;i<=steps;i++){
        float s=extent*float(i)/float(steps);vec2 uv=start+delta*s;
        if(any(lessThan(uv,vec2(.002)))||any(greaterThan(uv,vec2(.998))))break;
        float z=textureLod(DepthSampler,uv,0.0).r;
        if(z<=0.0){hadPrevious=false;previousS=s;continue;}
        float separation=z-mix(startZ,endZ,s);
        if(hadPrevious&&previous<0.0&&separation>=0.0){
            float lo=previousS,hi=s,hitDepth=z;
            for(int j=0;j<(lava?10:6);j++){
                float mid=(lo+hi)*.5;vec2 midUv=start+delta*mid;
                float d=textureLod(DepthSampler,midUv,0.0).r;
                float difference=d>0.0?d-mix(startZ,endZ,mid):-1.0;
                if(difference>=0.0){hi=mid;hitDepth=d;}else lo=mid;
            }
            uv=start+delta*hi;
            float t=(hi*reach/b.w)/mix(1.0/a.w,1.0/b.w,hi);
            vec3 hit=pointAt(uv,hitDepth),rayHit=p+direction*t;
            float thickness=.08+t*.004;
            float miss=length(rayHit-hit);
            float confidence=1.0-smoothstep(thickness*.25,thickness,miss);
            confidence*=smoothstep(0.0,.04,min(min(uv.x,uv.y),min(1.0-uv.x,1.0-uv.y)));
            confidence*=1.0-smoothstep(36.0,48.0,t);
            // A depth discontinuity is not a ray hit. Never stretch its edge texel.
            if(hitDepth>0.0&&confidence>0.0){
                hitTravel=t;
                hitUv=uv;hitConfidence=confidence;return true;
            }
        }
        previous=separation;hadPrevious=true;previousS=s;
    }
    return false;
}

// The outward winding identifies the exit face, including sloped and falling water.
void main(){
    ivec2 pixel=ivec2(gl_FragCoord.xy);
#ifdef DIELECTRIC_COVERAGE
    if(texelFetch(DielectricCoverageSampler,pixel,0).r>0.0)discard;
#endif
    // Opaque lava (and water viewed from inside) can already own this pixel in
    // native depth. A separately rasterized sloped face is not bit-exact there.
    // Permit only D32 roundoff against native depth, not against other liquids.
    uint nativeDepthBits=floatBitsToUint(texelFetch(LiquidVisibilitySampler,ivec2(gl_FragCoord.xy),0).r);
    const uint nativeDepthTolerance=8u;
    if(gl_FragCoord.z<uintBitsToFloat(nativeDepthBits-min(nativeDepthBits,nativeDepthTolerance)))discard;

    // Keep translucent particles rendered before terrain when they are in front
    // of this surface; the saved pre-translucent color does not contain them.
    uint particleDepthBits=floatBitsToUint(texelFetch(ParticleDepthSampler,pixel,0).r);
    uint solidDepthBits=floatBitsToUint(texelFetch(DepthSampler,pixel,0).r);
    uint surfaceDepthBits=floatBitsToUint(gl_FragCoord.z);
    if(particleDepthBits>max(surfaceDepthBits,solidDepthBits)+nativeDepthTolerance)discard;

    vec3 p=relativePosition,ray=p-EyeOffset.xyz;
    float eyeLength=length(ray);
    vec3 incident=ray/max(eyeLength,1e-4);
    vec2 size=vec2(textureSize(SceneSampler,0));
    vec2 uv=gl_FragCoord.xy/size;
    vec3 geometric=normalize(cross(dFdx(p),dFdy(p)));
    if(Control.w==2.0){fragColor=vec4(abs(geometric),1.0);return;}
    if(abs(geometric.y)>.001)geometric=normalize(vec3(-surfaceSlope.x,1.0,-surfaceSlope.y));
    vec3 interfaceNormal=faceforward(geometric,incident,geometric);
    bool lava=fluidOptics.y>.5;
    bool insideCamera=Interior.w>0.0;
    bool leaving=lava?insideCamera:!gl_FrontFacing;
    bool side=!lava && abs(geometric.y)<.001;
    bool xWall=abs(geometric.x)>abs(geometric.z);
    float swellShape=0.0,crest=0.0;
    if(lava){
        vec3 anchored=p+WorldOrigin.xyz;
        vec2 world=side?(xWall?anchored.zy:anchored.xy):anchored.xz;
        vec2 flow=fluidOptics.zw;
        vec2 swell=wave(world,vec2(2,1),3.0,dot(flow,vec2(1.1,.9)));
        vec2 crossSwell=wave(world,vec2(-1,3),-2.0,dot(flow,vec2(-.6,1.2)));
        vec2 lace=wave(world,vec2(5,-2),4.0,.7);
        vec2 gradient=vec2(2,1)*swell.y+vec2(-1,3)*crossSwell.y*.44+vec2(5,-2)*lace.y*.15;
        swellShape=.54*swell.x+.31*crossSwell.x+.15*lace.x;
        crest=smoothstep(.39,.81,swellShape);
        float amplitude=.009*(1.0-smoothstep(18.0,68.0,eyeLength));
        vec3 perturb=vec3(gradient.x,0,gradient.y)*amplitude*abs(geometric.y);
        if(side)perturb=(xWall?vec3(0,gradient.y,gradient.x):vec3(gradient.x,gradient.y,0))*amplitude;
        geometric=normalize(interfaceNormal+perturb);
        interfaceNormal=faceforward(geometric,incident,geometric);
    }
    float roughness=clamp(fluidOptics.z+.10*fluidOptics.w,.035,.38);
    vec3 n=interfaceNormal;
    n=faceforward(n,incident,n);
    if(lava && insideCamera && Interior.r<1.0){fragColor=textureLod(NativeSampler,uv,0.0);return;}
    float c=clamp(-dot(incident,n),0.0,1.0);
    float eta=leaving?fluidOptics.x:1.0/fluidOptics.x;
    float F;
    if(lava){
        float k=1.0-eta*eta*(1.0-c*c),ct=sqrt(max(k,0.0));
        vec2 f=(vec2(eta*c,c)-vec2(ct,eta*ct))/max(vec2(eta*c,c)+vec2(ct,eta*ct),vec2(1e-6));
        F=k<=0.0?1.0:clamp(.5*dot(f,f),0.0,1.0);
    }else{
        // The lightweight grazing-angle blend has no hard critical-angle cut.
        float base=(fluidOptics.x-1.0)/(fluidOptics.x+1.0);
        float grazing=1.0-c;
        F=mix(base*base,leaving?.72:1.0,grazing*grazing);
    }
    vec3 reflected=reflect(incident,n);
    ivec2 lightLevels=ivec2(int((fluidLight>>4u)&15u),int((fluidLight>>20u)&15u));
    float skyExposure=float(lightLevels.y)/15.0;
    vec3 scatter;
    if(insideCamera){
        vec3 haze=SourceColor.rgb;
        if(SourceColor.w>=0.0){
            int index=int(SourceColor.w);
            haze*=texelFetch(LightSampler,ivec2(index%16,index/16),0).rgb;
        }
        scatter=linearColor(haze);
    }else if(lava){
        float light=max(skyExposure,float(lightLevels.x)/15.0);
        scatter=linearColor(fluidColor.rgb)*mix(.13,.90,light);
    }else{
        // The packed levels describe exposure and nearby lamps. MC resolves their
        // actual brightness and color each frame, including nighttime and weather.
        vec3 illumination=texelFetch(LightSampler,lightLevels,0).rgb;
        scatter=linearColor(fluidColor.rgb*illumination)*.90;
    }
    float elevation=smoothstep(-.12,.72,reflected.y);
    vec3 sky=SkyColor.rgb*mix(vec3(.51,.65,.76),vec3(.93,.97,1.0),elevation);
    if(!lava)sky*=SkyColor.w;
    float sunAngle=max(dot(reflected,normalize(SunDirection.xyz)),0.0);
    sky+=SunColor.rgb*SunDirection.w*pow(sunAngle,lava?72.0:mix(240.0,52.0,roughness/.38))*(lava?1.6:.95);
    vec3 fallback=leaving?scatter:sky*skyExposure;
    vec2 hitUv=uv;float travel=0.0,confidence=0.0;
    float traceStart=leaving?.20:.045;
    if(lava || F>traceStart){
        if(!reflection(p+n*.012,reflected,lava,hitUv,travel,confidence))confidence=0.0;
        if(!lava && confidence>0.0){
            // Fade hits in at the tracing threshold without increasing the ray budget.
            confidence*=smoothstep(traceStart,traceStart*1.5,F);
            vec3 hit=pointAt(hitUv,textureLod(DepthSampler,hitUv,0.0).r);
            confidence*=smoothstep(.025,.14,dot(hit-p,interfaceNormal));
            // The screen image can only reflect a surface on this side of the liquid.
            if(leaving && insideCamera && abs(interfaceNormal.y)>.2)
                confidence*=smoothstep(.025,.14,p.y-hit.y);
        }
    }
    float lod=clamp(log2(max(1.0,max(length(dFdx(hitUv)*size),length(dFdy(hitUv)*size)))),0.0,6.0);
    vec3 reflectionColor=fallback;
    if(confidence>0.0){
        vec3 hit=linearColor(textureLod(SceneSampler,hitUv,lava?lod:max(lod,min(3.5,roughness*10.0))).rgb);
        if(leaving)hit=mix(scatter,hit,exp(-extinction*travel*Control.y));
        reflectionColor=mix(fallback,hit,confidence);
    }
    if(lava){
        vec3 native=textureLod(NativeSampler,uv,0.0).rgb;
        float heat=dot(native,vec3(.25,.64,.11));
        float seams=smoothstep(.27,.69,heat+.25*swellShape);
        vec3 crust=mix(vec3(.24,.050,.025),vec3(.76,.16,.049),smoothstep(.16,.60,heat));
        vec3 glow=mix(vec3(.95,.30,.055),vec3(1.0,.83,.38),smoothstep(.35,.86,heat+.24*crest));
        vec3 enamel=linearColor(mix(mix(crust,glow,seams),native,.20));
        if(insideCamera)reflectionColor=mix(scatter,reflectionColor,exp(-Interior.rgb*eyeLength*Control.y));
        fragColor=vec4(pow(mix(enamel,reflectionColor,.14*F),vec3(1.0/2.2)),1);return;
    }
    // One bounded distortion tap. The existing optical target provides the
    // water mask, so the offset cannot jump across the shoreline to dry pixels.
    float upward=insideCamera && leaving?smoothstep(.0,.65,incident.y):0.0;
    float distortion=mix(1.0,1.35,upward);
    vec2 candidate=uv;
    float depthAlongRay=textureLod(DepthSampler,uv,0.0).r;
    vec3 transmitted=refract(incident,n,eta);
    float alignment=dot(transmitted,incident);
    if(depthAlongRay>0.0&&alignment>.05){
        vec3 scenePoint=pointAt(uv,depthAlongRay);
        float axialDistance=dot(scenePoint-p,incident);
        if(axialDistance>0.0){
            vec3 refractedPoint=p+transmitted*(axialDistance/alignment);
            vec4 refractedClip=ClipFromWorld*vec4(refractedPoint,1.0);
            if(refractedClip.w>0.0){
                vec2 refractedUv=refractedClip.xy/refractedClip.w*.5+.5;
                vec2 offset=clamp(refractedUv-uv,vec2(-.016),vec2(.016));
                candidate=clamp(uv+distortion*offset,vec2(.001),vec2(.999));
            }
        }
    }
    vec4 optical=textureLod(OpticalDepthSampler,candidate,0.0);
    float depth=textureLod(DepthSampler,candidate,0.0).r;
    bool valid=optical.a>.5&&(depth==0.0||dot(pointAt(candidate,depth)-p,interfaceNormal)<-.018);
    vec2 sampleUv=valid?candidate:uv;
    float refractionFootprint=max(length(dFdx(candidate)*size),length(dFdy(candidate)*size));
    float refractionLod=clamp(log2(max(1.0,refractionFootprint)),0.0,6.0);
    vec3 through=linearColor(textureLod(SceneSampler,sampleUv,refractionLod).rgb);
    if(!leaving){
        vec3 thickness=valid?optical.rgb:textureLod(OpticalDepthSampler,uv,0.0).rgb;
        through=mix(scatter,through,exp(-max(thickness,vec3(0))*Control.y));
    }
    vec3 result=mix(through,reflectionColor,F);
    if(insideCamera && leaving)result=mix(scatter,result,exp(-Interior.rgb*eyeLength*Control.y));
    fragColor=vec4(pow(max(result,vec3(0)),vec3(1.0/2.2)),1);
}
