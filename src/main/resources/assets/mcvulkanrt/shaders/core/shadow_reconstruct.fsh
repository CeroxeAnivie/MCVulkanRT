#version 330
#ifndef SHADOW_MOTION
#define SHADOW_MOTION 0
#endif
#if SHADOW_MOTION
uniform sampler2D HistorySampler;
layout(std140) uniform ShadowMotion { mat4 PreviousFromCurrent; vec4 MotionControl; };
#endif
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
#if FLOAT_GAIN
    return encoded;
#else
    vec3 code=encoded*255.0;
    if(all(lessThanEqual(code,vec3(128.0)))) return code/128.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
#endif
}
float depthAt(ivec2 p,ivec2 size) {
    vec2 uv=(vec2(clamp(p,ivec2(0),size-1))+.5)/vec2(size);
    return texture(DepthSampler,vec2(uv.x,1.0-uv.y)).r;
}
#if SHADOW_MOTION
vec4 stableLine(ivec2 p,ivec2 size,float depth,vec2 dz,float samples[5]) {
    if(MotionControl.x<.5)return vec4(0.);
    vec2 uv=(vec2(p)+.5)/vec2(size);
    vec4 oldClip=PreviousFromCurrent*vec4(uv.x*2.-1.,1.-uv.y*2.,depth,1.);
    if(oldClip.w<=0.)return vec4(0.);
    vec3 ndc=oldClip.xyz/oldClip.w;
    vec2 pos=vec2(ndc.x*.5+.5,.5-ndc.y*.5)*vec2(size)-.5;
    ivec2 q=ivec2(floor(pos));vec2 fraction=fract(pos);
    if(any(lessThan(q,ivec2(2)))||any(greaterThanEqual(q,size-2))||length(pos-vec2(p))>16.)return vec4(0.);
    vec4 dx=PreviousFromCurrent*vec4(2./float(size.x),0.,dz.x,0.);
    vec4 dy=PreviousFromCurrent*vec4(0.,-2./float(size.y),dz.y,0.);
    vec2 jx=(dx.xy-ndc.xy*dx.w)/oldClip.w*vec2(size)*vec2(.5,-.5);
    vec2 jy=(dy.xy-ndc.xy*dy.w)/oldClip.w*vec2(size)*vec2(.5,-.5);
    vec3 sum=vec3(0.);float weights=0.;
    // Bilinear sampling of LINE EQUATIONS, not native or shadow colors. This
    // removes hard switches between different initial quantized estimates.
    for(int y=0;y<2;y++)for(int x=0;x<2;x++){
        ivec2 k=q+ivec2(x,y);vec4 h=texelFetch(HistorySampler,k,0);
        if(h.a<=0.||h.a>=.99||abs(h.a-ndc.z)>.015*max(ndc.z,1e-8))continue;
        vec2 n=vec2(dot(h.xy,jx),dot(h.xy,jy));float norm=length(n);
        if(norm<.25||norm>4.)continue;
        float d=(dot(h.xy,pos-vec2(k))+h.z)/norm;n/=norm;
        vec2 axis=mix(1.-fraction,fraction,vec2(x,y));float w=axis.x*axis.y;
        if(weights>0. && dot(sum.xy,n)<.95*weights)continue;
        sum+=vec3(n,d)*w;weights+=w;
    }
    if(weights<1e-5)return vec4(0.);
    vec4 best=vec4(sum/length(sum.xy),depth);
    // Read all current ray evidence once, after choosing one old edge.
    vec2 n=best.xy;float d=best.z,lower=-1e10,upper=1e10;
    vec2 lit=vec2(0.),dark=vec2(0.);
    const vec2 offsets[5]=vec2[](vec2(0),vec2(-1,0),vec2(1,0),vec2(0,-1),vec2(0,1));
    for(int i=0;i<5;i++) {
        float v=samples[i];vec2 o=offsets[i];float e=-dot(n,o);
        if(v>.9&&e>lower){lower=e;lit=o;}
        else if(v<.1&&e<upper){upper=e;dark=o;}
    }
    if(lower< -1e9||upper>1e9||lower-upper>.5||d<lower-.8||d>upper+.8)return vec4(0.);
    if(lower>upper) {
        // One separating-plane projection, not 6x25 relaxations for every neighbour.
        vec2 v=lit-dark;float vv=dot(v,v);
        if(vv<.01)return vec4(0.);
        vec2 adjusted=normalize(n+v*max(0.,.001-dot(n,v))/vv);
        n=normalize(mix(n,adjusted,.2));
        lower=-1e10;upper=1e10;
        for(int i=0;i<5;i++){
            float v=samples[i],e=-dot(n,offsets[i]);
            if(v>.9)lower=max(lower,e);else if(v<.1)upper=min(upper,e);
        }
    }
    float target=lower<=upper?clamp(d,lower,upper):.5*(lower+upper);
    float correction=MotionControl.y>0.?MotionControl.y:.025;
    d+=clamp(target-d,-correction,correction);
    return vec4(n,d,depth);
}
#endif

void main() {
    ivec2 size=textureSize(InSampler,0),p=ivec2(gl_FragCoord.xy);
    vec4 center=texelFetch(InSampler,p,0);
    vec3 gain=decodeGain(center.rgb);
    fragColor=vec4(gain,0.0);
    vec3 left=decodeGain(texelFetch(InSampler,clamp(p+ivec2(-1,0),ivec2(0),size-1),0).rgb);
    vec3 right=decodeGain(texelFetch(InSampler,clamp(p+ivec2(1,0),ivec2(0),size-1),0).rgb);
    vec3 down=decodeGain(texelFetch(InSampler,clamp(p+ivec2(0,-1),ivec2(0),size-1),0).rgb);
    vec3 up=decodeGain(texelFetch(InSampler,clamp(p+ivec2(0,1),ivec2(0),size-1),0).rgb);
    vec3 spread=max(max(abs(left-gain),abs(right-gain)),max(abs(down-gain),abs(up-gain)));
    if(max(spread.r,max(spread.g,spread.b))<.025) return;
    float depth=depthAt(p,size);
    if(depth<=0.0) return;
    bool complex=center.a<.5,unresolved=center.a<.125;
    bool historyAllowed=center.a>.75;
    for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++) {
        vec4 source=texelFetch(InSampler,clamp(p+ivec2(x,y),ivec2(0),size-1),0);
        historyAllowed=historyAllowed&&source.a>.75;
        complex=complex || source.a<.5;
        unresolved=unresolved || source.a<.125;
    }
    // A known cutout cannot enter the straight-line fit. Keep its work local.
    if(complex) {
        if(!unresolved) return;
        vec3 sum=vec3(0);float weight=0;
        for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++) {
            ivec2 q=clamp(p+ivec2(x,y),ivec2(0),size-1);
            float z=depthAt(q,size);
            if(z<=0.0) continue;
            float w=float((x==0?2:1)*(y==0?2:1))*exp2(-64.0*abs(z-depth)/max(z,depth));
            sum+=decodeGain(texelFetch(InSampler,q,0).rgb)*w;weight+=w;
        }
        if(weight>0.0) fragColor=vec4(sum/weight,0.0);
        return;
    }
    vec2 dz=vec2(depthAt(p+ivec2(1,0),size)-depth,depthAt(p+ivec2(0,1),size)-depth);
#if SHADOW_MOTION
    if(historyAllowed && MotionControl.x>.5 && all(greaterThanEqual(p,ivec2(2))) && all(lessThan(p,size-2))) {
        vec3 local[5]=vec3[](gain,left,right,down,up);
        vec3 localLow=min(min(gain,left),min(right,min(down,up)));
        vec3 localHigh=max(max(gain,left),max(right,max(down,up)));
        float zx=depthAt(p-ivec2(1,0),size),zy=depthAt(p-ivec2(0,1),size);
        bool localPlanar=zx>0.&&zy>0.&&abs(zx-(depth-dz.x))<.01*depth&&abs(zy-(depth-dz.y))<.01*depth;
        vec3 r=localHigh-localLow;float rr=dot(r,r);
        if(localPlanar&&rr>.0025) {
            float samples[5];bool linear=true;
            for(int i=0;i<5;i++) {
                samples[i]=clamp(dot(local[i]-localLow,r)/rr,0.,1.);
                linear=linear&&length(local[i]-mix(localLow,localHigh,samples[i]))<.025;
            }
            if(linear) {
                vec4 stable=stableLine(p,size,depth,dz,samples);
                if(stable.a>0.){fragColor=stable;return;}
            }
        }
    }
#endif
    vec3 values[25];float depths[25];
    vec3 low=gain,high=gain;
    bool planar=true;
    for(int y=0;y<5;y++) for(int x=0;x<5;x++) {
        ivec2 offset=ivec2(x-2,y-2),q=clamp(p+offset,ivec2(0),size-1);
        vec4 source=texelFetch(InSampler,q,0);
        values[y*5+x]=decodeGain(source.rgb);
        depths[y*5+x]=depthAt(q,size);
        float expected=depth+dot(dz,vec2(q-p));
        planar=planar && depths[y*5+x]>0.0 && abs(depths[y*5+x]-expected)<.015*max(depth,1e-8);
        low=min(low,values[y*5+x]);high=max(high,values[y*5+x]);
    }
    if(!planar || any(lessThan(p,ivec2(2))) || any(greaterThanEqual(p,size-2))) return;
    vec3 range=high-low;float squared=dot(range,range);
    if(squared<.0025) return;
    float samples[25];
    for(int i=0;i<25;i++) {
        samples[i]=clamp(dot(values[i]-low,range)/squared,0.0,1.0);
        if(length(values[i]-mix(low,high,samples[i]))>.025) return;
    }


    float gx=dot(right-left,range),gy=dot(up-down,range);
    bool transpose=abs(gy)>abs(gx);
    float direction=(transpose?gy:gx)>=0.0?1.0:-1.0;
    float positions[5];bool supported[5];
    float count=0,sx=0,sy=0,syy=0,sxy=0;
    for(int row=0;row<5;row++) {
        int crossings=0;float position=0;
        for(int column=0;column<4;column++) {
            int a=transpose?column*5+row:row*5+column;
            int b=transpose?(column+1)*5+row:row*5+column+1;
            float va=samples[a],vb=samples[b];
            if((vb-va)*direction<-.12) return;
            if((va<.5)!=(vb<.5)) { crossings++;position=float(column-2)+(.5-va)/(vb-va); }
        }
        if(crossings>1) return;
        supported[row]=crossings==1;positions[row]=position;
        if(crossings==1) {
            float y=float(row-2);count++;sx+=position;sy+=y;syy+=y*y;sxy+=position*y;
        }
    }
    if(count<3.0) return;
    float denominator=count*syy-sy*sy;
    if(denominator<1e-5) return;
    float slope=(count*sxy-sx*sy)/denominator,intercept=(sx-slope*sy)/count;
    float error=0;
    for(int row=0;row<5;row++) if(supported[row]) {
        float residual=positions[row]-(slope*float(row-2)+intercept);error+=residual*residual;
    }
    if(error/count>.075 || abs(slope)>1.5) return;
    vec2 normal=normalize(vec2(direction,-slope*direction));
    float distance=-intercept*normal.x;
    if(transpose) normal=normal.yx;
    if(abs(distance)>1.25) return;


    // Positive alpha identifies a line: RGB now contains normal.xy and signed offset.
    #if SHADOW_MOTION
    fragColor=vec4(normal,distance,historyAllowed?depth:1.);
#else
    fragColor=vec4(normal,distance,1.0);
#endif
}
