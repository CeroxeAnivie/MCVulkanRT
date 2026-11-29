#version 330
#ifdef BATCH_SECTIONS
#extension GL_ARB_shader_draw_parameters : require
#endif
in vec3 Position;
in vec2 SurfaceSlope;
out vec2 surfaceSlope;
in vec3 VolumePosition;
in vec3 Extinction;
in vec2 UV0;
in vec4 Color;
in uint Light;
in vec4 Optics;
#ifdef SURFACE_PASS
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:projection.glsl>
#endif
#ifdef BATCH_SECTIONS
struct SectionRecord { mat4 clipFromSection; vec4 origin; mat4 terrainView; ivec4 terrainOrigin; };
layout(std140) uniform LiquidSection { SectionRecord sections[BATCH_SECTIONS]; };
#define ClipFromSection sections[gl_DrawIDARB].clipFromSection
#define SectionOrigin sections[gl_DrawIDARB].origin
#define TerrainView sections[gl_DrawIDARB].terrainView
#define TerrainOrigin sections[gl_DrawIDARB].terrainOrigin
#else
layout(std140) uniform LiquidSection { mat4 ClipFromSection; vec4 SectionOrigin; mat4 TerrainView; ivec4 TerrainOrigin; };
#endif
out vec3 extinction;
out vec3 relativePosition;
out vec3 rasterPosition;
out vec3 physicalPosition;
out vec2 fluidUv;
out vec4 fluidColor;
flat out uint fluidLight;
out vec4 fluidOptics;
void main(){
#ifdef SURFACE_PASS
    vec3 position=Position;
    // Match terrain.vsh, including its order of float additions at grazing angles.
    vec3 pos=Position+(TerrainOrigin.xyz-CameraBlockPos)+CameraOffset;
    gl_Position=ProjMat*TerrainView*vec4(pos,1.0);
#else
    vec3 position=VolumePosition;
    gl_Position=ClipFromSection*vec4(position,1.0);
#endif
    relativePosition=position+SectionOrigin.xyz;
    rasterPosition=Position+SectionOrigin.xyz;
    physicalPosition=VolumePosition+SectionOrigin.xyz;
    extinction=Extinction;
    surfaceSlope=SurfaceSlope;fluidUv=UV0;fluidColor=Color;fluidLight=Light;fluidOptics=Optics;
}
