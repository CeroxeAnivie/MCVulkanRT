// A segment may have two lit endpoints but a measured shadow between them.
// Evaluate the host response at the receiving pixel's own light levels. The
// profile is visibility, not a licence to copy a neighbour's material gain.
vec3 hostTexel(ivec2 p){
    uint word=HostLightmap[p.y*4+(p.x>>2)][p.x&3];
    return vec3(uvec3(word,word>>8u,word>>16u)&255u);
}
vec3 hostRow(float block,int sky){
    int x=int(block);
    return mix(hostTexel(ivec2(x,sky)),hostTexel(ivec2(min(x+1,15),sky)),fract(block));
}
vec3 hostAt(vec2 levels){
    int y=int(levels.y);
    return mix(hostRow(levels.x,y),hostRow(levels.x,min(y+1,15)),fract(levels.y));
}
vec3 blockedResponse(vec2 levels){
    vec3 before=hostAt(levels);
    vec3 sky=levels.y*(1.-clamp((1.-levels.x/15.)*PrimaryDimming.rgb,0.,1.));
    vec3 after=hostAt(vec2(levels.x,sky.x));
    if(sky.y!=sky.x)after.y=hostAt(vec2(levels.x,sky.y)).y;
    if(sky.z!=sky.x)after.z=hostAt(vec2(levels.x,sky.z)).z;
    return mix(vec3(1.),after/max(before,vec3(1.e-6)),greaterThan(before,vec3(0.)));
}
// Require two parallel measured profiles on the same continuous opaque
// sheet. Saddle points, broken edges and partial layers retain normal resolve.
float segmentShadow(vec4 a,vec4 b,int axis,vec2 uv,vec2 pixel){
    float bits=a[2+axis];
    if(abs(a.r)!=1.5 || !(abs(b.r)==1. || abs(b.r)==1.5) || a.g<0. ||
       bits==0. || bits< -128. || bits>=511. || floor(bits)!=bits)return -1.;
    if(bits<0.){
        if(a.r*b.r>=0.)return -1.;
        float d=sign(b.r)*(uv[axis]-(-bits-.5)/128.);
        float halfPixel=.5*pixel[axis];
        float light=clamp(.5+d/pixel[axis],0.,1.);
        if(a.g>halfPixel)light=mix(light,sunDiskCoverage(d,a.g),smoothstep(halfPixel,2.*halfPixel,a.g));
        return 1.-light;
    }
    int mask=int(bits);
    if(((mask&1)!=0)!=(a.r>0.) || ((mask&256)!=0)!=(b.r>0.))return -1.;
    return 1.-segmentLight(mask,uv[axis],clamp(.7*a.g,.5*pixel[axis],pixel[axis]));
}
vec3 resolveSegmentShadow(SurfaceDescriptor s,DirectFootprint f,vec3 coarse,ivec2 grid,ivec2 screen,vec2 uv){
    if(EvidenceFlags.z!=0 || !(PrimaryDimming.z>0.) || s.coverage!=1. || s.packet.y<=0. ||
       s.packet.a<0. || !staticReceiver(s.packet.rg) || s.packet.r==POINT_MASK_GAP ||
       s.packet.b<=0. || receiverTag(s.packet)==0u)return coarse;
    vec2 pixel=vec2(grid)/vec2(screen);
    float shadow=-1.;
    for(int axis=0;axis<2;axis++){
        int along=1<<axis,across=1<<(1-axis);
        float a=segmentShadow(f.contour[0],f.contour[along],axis,uv,pixel);
        float b=segmentShadow(f.contour[across],f.contour[3],axis,uv,pixel);
        if(min(a,b)<0.)continue;
        if(shadow>=0.)return coarse;
        shadow=mix(a,b,uv[1-axis]);
    }
    if(shadow<0.)return coarse;
    vec2 levels=receiverLight(s.packet);
    if(levels.y<=0. || levels.x>=15.)return coarse;
    float support=1.;
    vec3 low=vec3(0.),high=vec3(0.);
    float darkMass=0.,litMass=0.;
    for(int i=0;i<4;i++){
        vec2 w=mix(1.-uv,uv,vec2(i&1,i>>1));
        float weight=w.x*w.y*f.support[i];
        if(f.contour[i].r<0.){low+=weight*f.gain[i];darkMass+=weight;}
        else{high+=weight*f.gain[i];litMass+=weight;}
        if(f.support[i]==1.)continue;
        ivec2 tap=f.base+ivec2(i&1,i>>1);
        vec4 plane=loadReceiverPlane(tap);
        if(!finite4(plane)||!(plane.w>0.&&plane.w<=1.))return coarse;
        vec3 n=(vec4(plane.xy,-1.,plane.z)*ClipFromWorldVector).xyz;
        if(!(abs(dot(n,receiverSheet(s.packet.rg)))>.99975*length(n)))return coarse;
        support=min(support,planeSupport(plane,s.rest,2./vec2(screen)));
        vec2 tapNdc=(vec2(tap)+.5)/vec2(grid)*vec2(2.,-2.)+vec2(-1.,1.);
        support=continuousSupport(s,plane,tapNdc,screen,gl_FragCoord.xy,support,true);
        if(!(support>0.))return coarse;
    }
    // Prefer the native endpoint when present. A missing dark endpoint
    // contributes only the primary correction, not a neighbouring colour.
    vec3 lit=supportedGain(high,litMass);
    vec3 dark=mix(lit*blockedResponse(levels),low/max(darkMass,1.e-6),evidenceSupport(darkMass));
    PATH(28)
    return mix(coarse,mix(lit,dark,shadow),support);
}

// Edges use only endpoints already admitted by the current receiver. The
// footprint is in native cells per display pixel, independently on each axis.
vec3 contourGain(DirectFootprint f,vec3 baseGain,ivec2 anchor,vec2 position,vec2 pixel,float mass){
    int k=footprintIndex(f,anchor);
    if(k<0||!(mass>0.))return baseGain;
    vec4 e=f.contour[k];
    // A pair of measured crossings, not an intensity gradient, defines a
    // line through this cell. Either crossing may be owned by a non-anchor.
    // Do not fit a line to a saddle, a broken link or a multi-run profile.
    if(abs(e.r)==1.5||abs(e.r)==1.){
        vec3 sum=vec3(0.);float total=0.;
        vec2 uv=position-vec2(f.base);
        vec2 first=vec2(0.),last=vec2(0.),toward=vec2(0.);
        vec3 low=vec3(0.),high=vec3(0.);
        int crosses=0;float radius=0.;bool simple=true;
        for(int axis=0;axis<2;axis++)for(int lane=0;lane<2;lane++){
            int i=lane<<(1-axis),j=i+(1<<axis);
            vec4 link=f.contour[i];float peer=f.contour[j].r;
            bool endpoints=(abs(link.r)==1.||abs(link.r)==1.5)&&(abs(peer)==1.||abs(peer)==1.5);
            float pattern=abs(link.r)==1.5?link[2+axis]:0.;
            bool crossing=link.r*peer<0.;
            // Check all four sides, including missing links. Two remaining
            // brackets of a saddle do not identify a unique lit half-plane.
            if(!endpoints||pattern>0.||floor(pattern)!=pattern||crossing!=(pattern<0.))simple=false;
            if(!endpoints||pattern==0.||!crossing||floor(pattern)!=pattern)continue;
            if(pattern<0.){
                if(pattern< -128.||link.g<0.)return baseGain;
                vec2 hit=vec2(i&1,i>>1);
                hit[axis]=(-pattern-.5)/128.;
                if(crosses==0)first=hit;else last=hit;
                crosses++;toward[axis]+=sign(peer);
                low+=f.gain[link.r<0.?i:j];high+=f.gain[link.r<0.?j:i];
                radius=max(radius,link.g);
                continue;
            }
            if(pattern>511.)continue;
            int bits=int(pattern);
            if(((bits&1)!=0)!=(link.r>0.)||((bits&256)!=0)!=(peer>0.))continue;
            float crossWeight=lane==0?1.-uv[1-axis]:uv[1-axis];
            float w=crossWeight*min(f.support[i],f.support[j]);
            float halfWidth=clamp(.7*link.g,.5*pixel[axis],pixel[axis]);
            float lit=segmentLight(bits,uv[axis],halfWidth);
            sum+=w*mix(f.gain[i],f.gain[j],link.r>0.?1.-lit:lit);
            total+=w;
        }
        if(simple&&crosses==2){
            float support=min(min(f.support.x,f.support.y),min(f.support.z,f.support.w));
            if(!(support>0.)||any(lessThan(high-low,vec3(-.03))))return baseGain;
            vec2 tangent=last-first;
            vec2 normal=normalize(vec2(-tangent.y,tangent.x));
            normal*=sign(dot(normal,toward));
            if(dot(normal,normal)<.5)return baseGain;
            float d=dot(uv-first,normal);
            vec2 width=abs(normal)*pixel;
            float halfPixel=.5*(width.x+width.y);
            float fraction=lineCoverage(d,width);
            if(radius>halfPixel)fraction=mix(fraction,sunDiskCoverage(d,radius),smoothstep(halfPixel,2.*halfPixel,radius));
            PATH(27)
            return mix(baseGain,.5*mix(low,high,fraction),support*evidenceSupport(mass));
        }
        // A multi-run profile needs a linked anchor. Only the two-crossing
        // fit above can establish a boundary from non-anchor links alone.
        if(abs(e.r)==1.5&&total>0.){
            PATH(26)
            return mix(baseGain,sum/max(total,1.e-6),evidenceSupport(min(mass,total)));
        }
        if(abs(e.r)==1.5)return baseGain;
    }
    if(!(f.support[k]>0.)||e.r< -2.||e.r>=2.||e.g==0.)return baseGain;
    float magnitude=length(e.ba);
    if(!(magnitude>0.))return baseGain;
    ivec2 dark,lit;
    float coverage,confidence=1.;
    if(e.g<=-8.){
        int pair=int(-e.g)-8,dir=pair/9;
        if(dir>3)return baseGain;
        dark=anchor+ivec2(pair%3,(pair/3)%3)-1;
        lit=dark+(dir==0?ivec2(1,0):dir==1?ivec2(-1,0):dir==2?ivec2(0,1):ivec2(0,-1));
        vec2 axis=e.ba/magnitude;
        float distance=magnitude-3.+dot(position-vec2(anchor),axis);
        vec2 width=abs(axis)*pixel;
        coverage=lineCoverage(distance,width);
        float radius=2.*fract(-e.g),halfPixel=.5*(width.x+width.y);
        if(radius>halfPixel)coverage=mix(coverage,sunDiskCoverage(distance,radius),smoothstep(halfPixel,2.*halfPixel,radius));
    }else{
        if(abs(e.r)!=1.||magnitude<3.985)return baseGain;
        vec2 axis=e.ba*(e.r/magnitude);
        float distance=e.r*(magnitude-4.)+dot(position-vec2(anchor),axis);
        bool geometric=e.g<0.;
        float radius=geometric?max(0.,-e.g-1.):e.g;
        vec2 width=abs(axis)*pixel;
        float halfPixel=.5*(width.x+width.y);
        if(abs(distance)>radius+halfPixel)return baseGain;
        vec2 boundary=position-axis*distance;
        ivec2 stepCell=abs(axis.x)>=abs(axis.y)?ivec2(int(sign(axis.x)),0):ivec2(0,int(sign(axis.y)));
        dark=ivec2(floor(boundary+.5));
        if(dot(vec2(dark)-boundary,axis)>=0.)dark-=stepCell;
        lit=dark+stepCell;
        coverage=lineCoverage(distance,width);
        if(radius>halfPixel)coverage=mix(coverage,sunDiskCoverage(distance,radius),smoothstep(halfPixel,2.*halfPixel,radius));
        if(!geometric)confidence=smoothstep(halfPixel,halfPixel+.25,radius);
    }
    int a=footprintIndex(f,dark),b=footprintIndex(f,lit);
    if(a<0||b<0)return baseGain;
    float w=min(f.support[k],min(f.support[a],f.support[b]));
    if(!(w>0.))return baseGain;
    if(e.g> -8. && (f.contour[a].r>=0.||f.contour[b].r<=0.||
            any(lessThan(f.gain[b]-f.gain[a],vec3(-.015)))))return baseGain;
    PATH(11)
#if RECEIVER_TRACE == 5
    probeEdge=vec4(coverage,w,confidence,mass);
#endif
    return mix(baseGain,mix(f.gain[a],f.gain[b],coverage),confidence*w*evidenceSupport(mass));
}
