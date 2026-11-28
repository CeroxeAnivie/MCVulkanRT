#version 330
in vec3 Position;
out vec3 viewPosition;

layout(std140) uniform DielectricFrame {
    mat4 ClipFromView; mat4 ViewFromClip; mat4 ViewRotation; vec4 Viewport;
};
layout(std140) uniform DielectricSection { vec4 Offset; };

void main() {
    viewPosition = mat3(ViewRotation) * (Position + Offset.xyz);
    gl_Position = ClipFromView * vec4(viewPosition, 1.0);
}
