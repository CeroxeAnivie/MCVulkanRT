// RG16F from the winning raster fragment. The wind field is rank one, so a
// single half carries its amplitude. The second half is a signed exact integer:
// negative for cutouts, 3 bits of rest-plane identity + 8 bits of incident support.
// Zero is reserved for clear pixels and passes without an authored receiver.
const vec2 WIND_AXIS=vec2(.024,.011);
// Static crossed sheets can report a filtered gap at their horizontal quad
// partner. Wind amplitude is at most 1.32; the marker is exact in RG16F.
const float POINT_MASK_GAP=2.;
bool staticReceiver(vec2 packet){return packet.x==0. || packet.x==POINT_MASK_GAP;}
vec2 receiverOffset(vec2 packet){return packet.x==POINT_MASK_GAP?vec2(0.):packet.x*WIND_AXIS;}
int receiverAxis(vec2 packet){return int(abs(packet.y))>>8;}
// Ordinary support starts at .09 (code 23). Code 1 retains full support
// and certifies a sky-15 cutout without another attachment.
const int OPEN_SKY_CUTOUT=1;
bool openSkyCutout(vec2 packet){return packet.y<0. && (int(-packet.y)&255)==OPEN_SKY_CUTOUT;}
float receiverSupport(vec2 packet){return openSkyCutout(packet)?1.:float(int(abs(packet.y))&255)/255.;}
vec3 receiverNormal(int axis){
    if(axis==1)return vec3(1,0,0);
    if(axis==2)return vec3(0,1,0);
    if(axis==3)return vec3(0,0,1);
    if(axis==4 || axis==5)return vec3(1,0,axis==4?1.:-1.)*.7071067812;
    return vec3(0);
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
