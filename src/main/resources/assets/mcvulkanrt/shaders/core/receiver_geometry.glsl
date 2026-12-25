// RG of the winning RGBA16F raster fragment. R carries the encoded current
// sheet or a residual displacement relative to the native surface. G is a
// signed exact integer: cutout sign, 3 plane bits, 8 bits of incident support.
// Zero is reserved for clear pixels and passes without an authored receiver.
const vec2 WIND_AXIS=vec2(.024,.011);
// Static crossed sheets can report a filtered gap at their horizontal quad
// partner. Wind amplitude is at most 1.32; the marker is exact in RG16F.
const float POINT_MASK_GAP=2.;
int receiverAxis(vec2 packet){return int(abs(packet.y))>>8;}
// Static oblique faces reuse the displacement half. Fold the unoriented
// plane into a 7+7 bit hemisphere, outside the wind and gap code ranges.
float encodeSheet(vec3 n){
    if(n.z<0.)n=-n;
    vec2 v=n.xy/max(dot(abs(n),vec3(1.)),1.e-20);
    uvec2 q=uvec2(round(clamp(vec2(v.x+v.y,v.x-v.y)*63.5+63.5,0.,127.)));
    uint code=q.x|(q.y<<7);
    return unpackHalf2x16((0x4400u+(code&8191u))|((code&8192u)<<2)).x;
}
// 6 = fixed oblique plane, 7 = a deformed sheet already present in native
// geometry. The latter is moving, but has no extra displacement to undo.
bool encodedSheet(vec2 packet){return abs(packet.x)>=4. && (receiverAxis(packet)==6||receiverAxis(packet)==7);}
bool staticReceiver(vec2 packet){return packet.x==0. || packet.x==POINT_MASK_GAP || (encodedSheet(packet)&&receiverAxis(packet)==6);}
vec2 receiverOffset(vec2 packet){return staticReceiver(packet)||encodedSheet(packet)?vec2(0.):packet.x*WIND_AXIS;}
// Ordinary support starts at .09 (code 23). Code 1 retains full support
// and certifies a sky-15 cutout without another attachment.
const int OPEN_SKY_CUTOUT=1;
bool openSkyCutout(vec2 packet){return packet.y<0. && (int(-packet.y)&255)==OPEN_SKY_CUTOUT;}
float receiverSupport(vec2 packet){return openSkyCutout(packet)?1.:float(int(abs(packet.y))&255)/255.;}
// B carries an atlas-local sprite tag; sign marks a mapped shading normal.
// A carries two UV2 levels at 1/8 level precision; sign marks alpha fallback.
// Bias integer payloads into finite normal halves, including for packed layers.
float receiverCode(uint value){return unpackHalf2x16(0x400u+value).x;}
uint receiverPayload(float value){
    uint bits=packHalf2x16(vec2(abs(value),0.))&65535u;
    return bits>=0x400u&&bits<0x7c00u?bits-0x400u:0u;
}
uint receiverTag(vec4 packet){return receiverPayload(packet.b);}
float encodeReceiverLight(vec2 levels){
    uvec2 q=uvec2(round(clamp(levels,0.,15.)*8.));
    return receiverCode(q.x|(q.y<<7u));
}
vec2 receiverLight(vec4 packet){
    uint payload=receiverPayload(packet.a);
    if((payload&127u)>120u||(payload>>7u)>120u)return vec2(0.);
    return vec2(payload&127u,payload>>7u)/8.;
}
bool mappedReceiver(vec4 packet){return (floatBitsToUint(packet.b)&0x80000000u)!=0u;}
vec3 receiverNormal(int axis){
    if(axis==1)return vec3(1,0,0);
    if(axis==2)return vec3(0,1,0);
    if(axis==3)return vec3(0,0,1);
    if(axis==4 || axis==5)return vec3(1,0,axis==4?1.:-1.)*.7071067812;
    return vec3(0);
}
vec3 receiverSheet(vec2 packet){
    if(!encodedSheet(packet))return receiverNormal(receiverAxis(packet));
    uint bits=packHalf2x16(vec2(packet.x,0.));
    uint code=((bits&0x7fffu)-0x4400u)|((bits&0x8000u)>>2);
    vec2 v=vec2(code&127u,code>>7)/127.-.5;
    return normalize(vec3(v.x+v.y,v.x-v.y,1.-2.*max(abs(v.x),abs(v.y))));
}
int receiverOrientation(vec3 n){
    vec3 a=abs(n);float largest=max(max(a.x,a.y),a.z);
    if(largest==0.)return 6;
    float eps=.003*largest;
    if(a.y<eps){
        if(a.z<eps)return 1;
        if(a.x<eps)return 3;
        if(abs(a.x-a.z)<eps)return n.x*n.z>0.?4:5;
    }
    if(max(a.x,a.z)<eps)return 2;
    return 6;
}
