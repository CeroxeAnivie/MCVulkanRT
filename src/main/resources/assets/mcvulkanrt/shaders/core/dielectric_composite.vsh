#version 330
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:projection.glsl>
in vec3 Position;
out vec3 viewPosition;
flat out int waterSurface;

layout(std140) uniform DielectricFrame {
    mat4 TerrainView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
layout(std140) uniform DielectricSection { vec4 Offset; ivec4 TerrainOrigin; };

void main() {
    viewPosition = mat3(ViewRotation) * (Position + Offset.xyz);
    vec3 rasterPosition = Position;
    waterSurface = int(Offset.w != 0.0);
    if (gl_VertexID < TerrainOrigin.w) {
        // Match vanilla's lowered top. Allow half a 1/4096 height bin toward the camera
        // so the quantized optical mesh reaches the vanilla depth from either side.
        const float waterWeldTolerance = 0.000125;
        float worldSide = -sign(Position.y + Offset.y + Offset.w);
        rasterPosition.y += Offset.w + worldSide * waterWeldTolerance;
    }
    vec3 terrainPosition = rasterPosition + (TerrainOrigin.xyz - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * TerrainView * vec4(terrainPosition, 1.0);
}
