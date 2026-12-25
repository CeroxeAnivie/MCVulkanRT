// Edges use only endpoints already admitted by the current receiver. The
// footprint is in native cells per display pixel, independently on each axis.
vec3 contourGain(DirectFootprint f,vec3 baseGain,ivec2 anchor,vec2 position,vec2 pixel,float mass){
    int k=footprintIndex(f,anchor);
    if(k<0||!(mass>0.))return baseGain;
    vec4 e=f.contour[k];
    if(abs(e.r)==1.5){
        vec3 sum=vec3(0.);float total=0.;
        vec2 uv=position-vec2(f.base);
        for(int axis=0;axis<2;axis++)for(int lane=0;lane<2;lane++){
            int i=lane<<(1-axis),j=i+(1<<axis);
            vec4 link=f.contour[i];float peer=f.contour[j].r;
            if(abs(link.r)!=1.5||abs(peer)<1.||abs(peer)>1.5||link.r*peer>=0.)continue;
            float pattern=link[2+axis];
            if(pattern<1.||pattern>511.||floor(pattern)!=pattern)continue;
            int bits=int(pattern);
            if(((bits&1)!=0)!=(link.r>0.)||((bits&256)!=0)!=(peer>0.))continue;
            float crossWeight=lane==0?1.-uv[1-axis]:uv[1-axis];
            float w=crossWeight*min(f.support[i],f.support[j]);
            float halfWidth=clamp(.7*link.g,.5*pixel[axis],pixel[axis]);
            float lit=segmentLight(bits,uv[axis],halfWidth);
            sum+=w*mix(f.gain[i],f.gain[j],link.r>0.?1.-lit:lit);
            total+=w;
        }
        if(total<=0.)return baseGain;
        PATH(26)
        return mix(baseGain,sum/max(total,1.e-6),evidenceSupport(min(mass,total)));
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
