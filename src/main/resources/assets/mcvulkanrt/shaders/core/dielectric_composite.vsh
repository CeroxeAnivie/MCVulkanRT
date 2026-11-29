#version 330
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:projection.glsl>
in vec3 Position;
#ifndef SOLID_OPTICAL_FILTER
in uint WaterFace;
#endif
out vec3 viewPosition;

layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
layout(std140) uniform DielectricSection { vec4 Offset; ivec4 TerrainOrigin; };

void main() {
    viewPosition = mat3(ViewRotation) * (Position + Offset.xyz);
    vec3 rasterPosition = Position;
#ifndef SOLID_OPTICAL_FILTER
    // FluidRenderer insets each rendered face into the liquid. Rasterize that
    // depth, but keep the actual interface for ray matching and transport.
    const float hostFluidInset = 0.001;
    const vec3 outward[6] = vec3[6](vec3(0,-1,0), vec3(0,1,0), vec3(0,0,-1),
        vec3(0,0,1), vec3(-1,0,0), vec3(1,0,0));
    rasterPosition -= outward[WaterFace] * hostFluidInset;
#endif
    vec3 terrainPosition = rasterPosition + (TerrainOrigin.xyz - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * TerrainView * vec4(terrainPosition, 1.0);
}
