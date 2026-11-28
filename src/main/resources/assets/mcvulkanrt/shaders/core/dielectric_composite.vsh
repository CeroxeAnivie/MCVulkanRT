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
    // Match the depth of the existing host terrain surface bit for bit. The
    // ray-space transform is for hit matching, not for the hardware depth test.
    vec3 terrainPosition = Position + (TerrainOrigin.xyz - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * TerrainView * vec4(terrainPosition, 1.0);
}
