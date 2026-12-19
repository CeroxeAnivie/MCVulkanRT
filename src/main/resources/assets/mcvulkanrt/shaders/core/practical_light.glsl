// Visibility to a local emitter through the current voxel field. Partial blocks keep their apertures.
vec3 lightVisibility(vec3 start,vec3 ray,float distance,ivec3 emitter){
    ivec3 cell=ivec3(floor(start));
    vec3 stepDir=sign(ray),stride=1./max(abs(ray),vec3(.00001));
    vec3 crossing=mix(fract(start),1.-fract(start),greaterThanEqual(ray,vec3(0)))*stride;
    vec3 transmission=vec3(1.);
    for(int i=0;i<76;i++){
        float t=min(crossing.x,min(crossing.y,crossing.z));
        if(t>=distance)return transmission;
        vec3 axes=vec3(lessThanEqual(crossing,vec3(t)));
        cell+=ivec3(axes*stepDir);crossing+=axes*stride;
        if(all(equal(cell,emitter)))return transmission;
        vec4 v=voxel(cell);
        if(any(greaterThan(v.rgb,vec3(0)))){
            int tag=int(round(v.a*255.));
            if(tag==64){
                ivec3 bytes=ivec3(round(255.*v.rgb));
                int bits=(bytes.r<<16)|(bytes.g<<8)|bytes.b;
                vec3 lo=vec3(bits&15,(bits>>4)&15,(bits>>8)&15)/15.+vec3(cell);
                vec3 hi=vec3((bits>>12)&15,(bits>>16)&15,(bits>>20)&15)/15.+vec3(cell);
                vec3 inv=mix(-stride,stride,greaterThanEqual(ray,vec3(0.)));
                vec3 a=(lo-start)*inv,b=(hi-start)*inv;
                vec3 enter=min(a,b),leave=max(a,b);
                if(max(t,max(enter.x,max(enter.y,enter.z)))<=min(distance,min(leave.x,min(leave.y,leave.z))))return vec3(0.);
                continue;
            }
            if(tag<32 || tag>=64)return vec3(0.);
            transmission*=v.rgb;
        }
    }
    return vec3(0.);
}

vec3 emitterTap(vec3 start,vec3 delta,ivec3 emitter,vec3 offset){
    vec3 path=delta+offset;float distance=length(path);
    return lightVisibility(start,path/distance,distance,emitter);
}
bool binaryLight(vec3 v){return all(equal(v,vec3(0)))||all(equal(v,vec3(1)));}
float emitterCrossing(vec3 start,vec3 delta,ivec3 emitter,vec3 a,vec3 b,float side){
    float lo=0.,hi=1.;
    for(int i=0;i<4;i++){
        float t=(lo+hi)*.5;
        if((dot(emitterTap(start,delta,emitter,mix(a,b,t)),vec3(1./3.))>=.5)==(side>.5))lo=t;else hi=t;
    }
    return (lo+hi)*.5;
}
// Integrate the silhouette on the light, not a blur kernel on the receiver.
// Opposite sides of a narrow caster can both cut the same emitter footprint.
vec3 practicalVisibility(vec3 start,vec3 delta,float distance,ivec3 emitter,bool torch){
    vec3 ray=delta/distance,center=lightVisibility(start,ray,distance,emitter);
    const vec3 corners[6]=vec3[6](vec3(1,-1,-1),vec3(1,1,-1),vec3(-1,1,-1),vec3(-1,1,1),vec3(-1,-1,1),vec3(1,-1,1));
    vec3 u=normalize(cross(abs(ray.y)<.9?vec3(0,1,0):vec3(1,0,0),ray)),v=cross(ray,u);
    vec3 pos[6],vis[6];float spoke[6];bool mixed=false;
    for(int i=0;i<6;i++){
        float angle=float(i)*1.04719755;
        pos[i]=torch?(cos(angle)*u+sin(angle)*v)*(.999/16.):corners[i]*mix(vec3(-.4995),vec3(.4995),greaterThanEqual(ray,vec3(0)));
        vis[i]=emitterTap(start,delta,emitter,pos[i]);mixed=mixed||any(notEqual(vis[i],center));
    }
    if(!mixed)return center;
    for(int i=0;i<6;i++){
        spoke[i]=.5;if(binaryLight(center)&&binaryLight(vis[i])&&center.x!=vis[i].x)
            spoke[i]=emitterCrossing(start,delta,emitter,vec3(0),pos[i],center.x);
    }
    vec3 sum=vec3(0);float total=0.;
    for(int i=0;i<6;i++){
        int j=(i+1)%6;float area=abs(dot(ray,cross(pos[i],pos[j])));if(area<=1e-12)continue;
        vec3 a=vis[i],b=vis[j],coverage=(center+a+b)/3.;
        if(binaryLight(center)&&binaryLight(a)&&binaryLight(b)){
            if(a.x==b.x)coverage=mix(a,center,spoke[i]*spoke[j]);
            else{float across=emitterCrossing(start,delta,emitter,pos[i],pos[j],a.x);
                coverage=a.x!=center.x?mix(center,a,(1.-spoke[i])*across):mix(center,b,(1.-spoke[j])*(1.-across));}
        }
        total+=area;sum+=area*coverage;
    }
    return total>0.?sum/total:center;
}

// A section boundary is not a light boundary. Select using actual source positions,
// then spend visibility rays on the strongest four candidates at this receiver.
vec3 practicalLight(vec3 start,vec3 normal,int samples){
    vec4 weights=vec4(0.);ivec4 ids=ivec4(0);
    for(int i=0;i<SectionRing.w;i++){
        vec4 source=Luminaires[i];
        vec3 delta=source.xyz-start;float d2=dot(delta,delta);
        if(d2>576. || d2<.01)continue;
        float inv=inversesqrt(d2);vec3 ray=delta*inv;
        float facing=max(0.,dot(normal,ray));
        float weight=facing*(1.-smoothstep(256.,576.,d2))/(d2+3.);
        if(source.w>0.){
            float level=float((floatBitsToUint(source.w)>>24u)&15u);
            // Match the primary emitter's energy and taxicab reach. The
            // independent filter exit is scattered light, not another lamp.
            float travel=dot(max(abs(delta)-.5,vec3(0)),vec3(1));
            weight*=max(level-travel,0.)/15.;
        }
        // Only the current fourth-place weight is a safe insertion cutoff.
        // Tracking the strongest rejected candidate can skip a later light that
        // belongs between that rejected value and the selected fourth candidate.
        if(weight<=weights.w)continue;
        int id=i;
        for(int j=0;j<4;j++)if(weight>weights[j]){float w=weights[j];weights[j]=weight;weight=w;int k=ids[j];ids[j]=id;id=k;}
    }
    vec3 sum=vec3(0.);
    float expected=0.;
    for(int j=0;j<4;j++){
        vec4 source=Luminaires[ids[j]];uint sourceBits=floatBitsToUint(source.w);int rgb=int(sourceBits&0xffffffu);
        vec3 colour=vec3(rgb>>16,(rgb>>8)&255,rgb&255)/255.;
        expected+=dot(colour*colour,vec3(.2126,.7152,.0722))*weights[j]*(source.w<0.?2.4:1.);
    }
    int primary=min(samples,2);
    for(int j=0;j<primary;j++){
        float weight=weights[j];if(weight<.00015)continue;
        vec4 source=Luminaires[ids[j]];vec3 delta=source.xyz-start;float d=length(delta);
        uint sourceBits=floatBitsToUint(source.w);bool torch=(sourceBits&(1u<<28u))!=0u;int rgb=int(sourceBits&0xffffffu);
        vec3 colour=vec3(rgb>>16,(rgb>>8)&255,rgb&255)/255.;
        sum+=colour*colour*practicalVisibility(start,delta,d,ivec3(floor(source.xyz)),torch)*weight*(source.w<0.?2.4:1.);
    }
    // Most vertices resolve from two rays. Spend the remaining budget only when
    // occlusion removed most of the selected energy, which prevents dark gaps on
    // entities surrounded by overlapping emitters without doubling common-case cost.
    if(dot(sum,vec3(.2126,.7152,.0722))<expected*.5){
        for(int j=primary;j<4;j++){
            float weight=weights[j];if(weight<.00015)continue;
            vec4 source=Luminaires[ids[j]];vec3 delta=source.xyz-start;float d=length(delta);
            uint sourceBits=floatBitsToUint(source.w);bool torch=(sourceBits&(1u<<28u))!=0u;int rgb=int(sourceBits&0xffffffu);
            vec3 colour=vec3(rgb>>16,(rgb>>8)&255,rgb&255)/255.;
            sum+=colour*colour*practicalVisibility(start,delta,d,ivec3(floor(source.xyz)),torch)*weight*(source.w<0.?2.4:1.);
        }
    }
    return sum;
}
