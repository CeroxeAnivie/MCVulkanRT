#version 330
#moj_import <mcvulkanrt:weather_field.glsl>
#moj_import <mcvulkanrt:bounce_field.glsl>
#moj_import <mcvulkanrt:irradiance_field.glsl>
#moj_import <mcvulkanrt:receiver_irradiance.glsl>
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D ReceiverMaterialSampler;
in vec2 texCoord;
out vec4 fragColor;
void main() {
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    float z=texelFetch(DepthSampler,pixel,0).r;
    vec3 pos=worldRelative(texCoord,max(z,1.e-8));
    vec3 plane=cross(dFdx(pos),dFdy(pos));
    float dist=length(pos);
    if(z<=0. || dist>=92.)discard;
    vec4 local=texture(InSampler,texCoord);
    float weight=1.-smoothstep(.006,.026,abs(local.a-diffuseGuide(dist)));
    // Only illumination is interpolated. A thin cutout keeps its own atlas texel.
    vec3 albedo=texelFetch(ReceiverMaterialSampler,pixel,0).rgb;
    vec3 gain=local.rgb/max(1.-local.rgb,vec3(1./255.));
    // Consume only remaining display headroom. An additive UNORM write flattened
    // both sides of high-contrast texels to 255 before the print could see them.
    vec3 incident=vec3(0.);
    if(ToIrradiance.w!=0. && dot(plane,plane)>1.e-15){
        vec3 normal=normalize(plane); if(dot(normal,pos)>0.)normal=-normal;
        vec3 start=pos+EyeInField.xyz+normal*.035;
        incident=receiverIrradiance(start,normal,voxel(ivec3(floor(start))))*(1.-smoothstep(72.,92.,dist));
    }
    vec3 fill=albedo*(gain*weight+incident);
    fragColor=vec4(fill/(1.+fill),1.);
}
