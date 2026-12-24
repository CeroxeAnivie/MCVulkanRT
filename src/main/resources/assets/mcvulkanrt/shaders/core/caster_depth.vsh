#version 450
#ifdef LAMP_BATCH
#extension GL_ARB_shader_viewport_layer_array : require
layout(location=4) in vec4 sourceSlot;
layout(location=5) in vec4 sourceSupport;
#endif
// The indirect draw's base instance indexes the matching section origin.
// Position and UV come from the original (not ray-expanded) BLOCK buffer.
layout(location=0) in vec3 position;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 atlasUV;
layout(location=3) in vec4 section;
layout(location=0) out vec2 tile;
layout(location=1) out float opacity;
layout(location=2) flat out float layer;
layout(location=3) out vec3 radial;
layout(location=4) flat out vec4 support;
layout(location=5) out vec3 direction;
layout(location=6) out vec3 vertexTint;
layout(location=7) out vec2 localXZ;
// Locations 0..11 belong to the program-wide packaged sampler table.
layout(location=12) uniform vec4 projectionU;
layout(location=13) uniform vec4 projectionV;
layout(location=14) uniform vec4 projectionDepth;
layout(location=15) uniform vec4 windCamera;
layout(location=16) uniform vec4 originFace;
layout(location=17) uniform vec4 emitterSupport;
layout(location=18) uniform float featureMode;
layout(location=19) uniform vec3 localSection;
#define DRY_RELIEF
#define ALPHA_CUTOUT .5
#moj_import <mcvulkanrt:receiver_geometry.glsl>
#moj_import <mcvulkanrt:plant_wind.glsl>
void main(){
    layer=featureMode==-10.?section.w:featureMode;
    vec3 p=featureMode==-10.?section.xyz+position:featureMode==1.?localSection+position:position;
    if(layer==1. && windCamera.w>0.)p.xz+=stalkOffset(p-windCamera.xyz,atlasUV);
    vec4 q=vec4(p,1.);
    #ifdef LAMP_BATCH
    gl_Layer=int(sourceSlot.w);
    radial=p-sourceSlot.xyz;
    #else
    radial=p-originFace.xyz;
    #endif
    support=vec4(0.);
    direction=originFace.w==0.?projectionDepth.xyz:radial;vertexTint=tint.rgb;
    if(originFace.w==0.)gl_Position=vec4(dot(projectionU,q),dot(projectionV,q),dot(projectionDepth,q),1.);
    else{
        int face=int(originFace.w)-1,k=face%3;
        vec3 v=k==0?radial.yzx:k==1?radial.zxy:radial;
        gl_Position=vec4(v.xy,.125,face<3?v.z:-v.z);
        #ifdef LAMP_BATCH
        support=sourceSupport;
        #else
        support=emitterSupport;
        #endif
    }
    localXZ=position.xz;tile=atlasUV;opacity=tint.a;
}
