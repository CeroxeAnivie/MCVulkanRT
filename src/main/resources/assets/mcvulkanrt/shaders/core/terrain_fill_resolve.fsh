#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
#moj_import <mcvulkanrt:receiver_irradiance.glsl>
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
#moj_import <mcvulkanrt:receiver_geometry.glsl>
uniform sampler2D ReceiverMotionSampler;
uniform sampler2D ReceiverMaterialSampler;
uniform sampler2D NativeSampler;
#moj_import <mcvulkanrt:receiver_fill.glsl>
in vec2 texCoord;
out vec4 fragColor;
const float LOCAL_DIFFUSE_FILL_STRENGTH = 0.5;
// Reverse depth varies linearly across a projected face. Pick the side whose
// two depths extrapolate back to this pixel rather than crossing a silhouette.
vec3 receiverTangent(ivec2 pixel, ivec2 axis, ivec2 size, float z, vec3 pos) {
    ivec2 a=clamp(pixel-axis,ivec2(0),size-1), b=clamp(pixel+axis,ivec2(0),size-1);
    float za=texelFetch(DepthSampler,a,0).r, zb=texelFetch(DepthSampler,b,0).r;
    float aa=texelFetch(DepthSampler,clamp(a-axis,ivec2(0),size-1),0).r;
    float bb=texelFetch(DepthSampler,clamp(b+axis,ivec2(0),size-1),0).r;
    bool left=za>0. && a!=pixel, right=zb>0. && b!=pixel;
    if(!left && !right)return vec3(0.);
    float ea=aa>0. ? abs(2.*za-aa-z) : abs(za-z);
    float eb=bb>0. ? abs(2.*zb-bb-z) : abs(zb-z);
    bool back=left && (!right || ea<eb || (ea==eb && abs(za-z)<abs(zb-z)));
    ivec2 q=back ? a : b;
    vec3 delta=worldRelative((vec2(q)+.5)/vec2(size),back ? za : zb)-pos;
    return back ? -delta : delta;
}
vec3 fallbackPlane(ivec2 pixel,float z,vec3 pos) {
    ivec2 size=textureSize(DepthSampler,0);
    vec3 tx=receiverTangent(pixel,ivec2(1,0),size,z,pos);
    vec3 ty=receiverTangent(pixel,ivec2(0,1),size,z,pos);
    vec3 plane=cross(tx,ty);
    // At a one-pixel cutout tip both horizontal (or vertical) neighbours
    // can be background. A diagonal plus the short tangent still spans the face.
    float lx=dot(tx,tx),ly=dot(ty,ty);
    if(max(lx,ly)>16.*min(lx,ly)){
        float best=max(lx,ly)/4.;
        for(int dy=-1;dy<=1;dy+=2) for(int dx=-1;dx<=1;dx+=2){
            ivec2 q=pixel+ivec2(dx,dy);
            if(any(lessThan(q,ivec2(0)))||any(greaterThanEqual(q,size)))continue;
            float qz=texelFetch(DepthSampler,q,0).r;
            if(qz<=0.)continue;
            vec3 diag=worldRelative((vec2(q)+.5)/vec2(size),qz)-pos;
            vec3 candidate=lx>ly?cross(float(dx)*diag,ty):cross(tx,float(dy)*diag);
            float l=dot(diag,diag);
            if(l<best && dot(candidate,candidate)>1.e-15){plane=candidate;best=l;}
        }
    }
    return plane;
}
void main() {
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    float z=texelFetch(DepthSampler,pixel,0).r;
    vec3 pos=worldRelative(texCoord,max(z,1.e-8));
    float dist=length(pos);
    if(z<=0. || dist>=92.)discard;
    vec4 packet=texelFetch(ReceiverMotionSampler,pixel,0);
    vec3 gain=dist<16.&&EyeInField.w==0.?receiverFill(pixel,packet,WorldFromClip):vec3(0.);
    // Only illumination is interpolated. A thin cutout keeps its own atlas texel.
    vec3 albedo=texelFetch(ReceiverMaterialSampler,pixel,0).rgb;
    vec4 direct=texelFetch(NativeSampler,pixel,0);
    // Consume only remaining display headroom. An additive UNORM write flattened
    // both sides of high-contrast texels to 255 before the print could see them.
    vec3 incident=vec3(0.);
    vec2 geometry=packet.rg;
    vec3 plane=receiverSheet(geometry);
    if(plane==vec3(0.))plane=fallbackPlane(pixel,z,pos);
    if(ToIrradiance.w!=0. && dot(plane,plane)>1.e-15){
        vec3 normal=normalize(plane); if(dot(normal,pos)>0.)normal=-normal;
        vec3 start=pos+EyeInField.xyz+normal*.035;
        // Block levels are relative to the material. Use the strongest resolved
        // response as the scalar support, without applying its colour a second time.
        vec3 response=direct.rgb/max(albedo,vec3(1./255.));
        float local=15.*max(response.r,max(response.g,response.b));
        float support=mix(receiverSupport(geometry),1.,smoothstep(1.,9.,local));
        incident=receiverIrradiance(start,normal,support)*(1.-smoothstep(72.,92.,dist));
    }
    vec3 fill=albedo*(gain+incident);
    vec3 fraction=LOCAL_DIFFUSE_FILL_STRENGTH*fill/(1.+fill);
    fragColor=vec4(mix(direct.rgb,vec3(1.),fraction),direct.a);
}
