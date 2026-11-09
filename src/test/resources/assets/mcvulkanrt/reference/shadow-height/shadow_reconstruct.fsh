#version 330
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
in vec2 texCoord;
out vec4 fragColor;
vec3 decodeGain(vec3 encoded) {
    vec3 code=encoded*255.0;
    if(all(lessThanEqual(code,vec3(128.0)))) return code/128.0;
    return mix(code/128.0,exp2((code-128.0)*(log2(255.0)/127.0)),greaterThan(code,vec3(128.0)));
}
float depthAt(ivec2 p,ivec2 size) {
    vec2 uv=(vec2(clamp(p,ivec2(0),size-1))+.5)/vec2(size);
    return texture(DepthSampler,vec2(uv.x,1.0-uv.y)).r;
}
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
    for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++) {
        vec4 source=texelFetch(InSampler,clamp(p+ivec2(x,y),ivec2(0),size-1),0);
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
    fragColor=vec4(normal,distance,1.0);
}
