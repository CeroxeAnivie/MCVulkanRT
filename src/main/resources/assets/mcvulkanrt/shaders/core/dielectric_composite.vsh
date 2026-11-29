#version 330
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:projection.glsl>
in vec3 Position;
out vec3 viewPosition;

layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
layout(std140) uniform DielectricSection { vec4 Offset; ivec4 TerrainOrigin; };

void main() {
    viewPosition = mat3(ViewRotation) * (Position + Offset.xyz);
    vec3 terrainPosition = Position + (TerrainOrigin.xyz - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * TerrainView * vec4(terrainPosition, 1.0);
}
