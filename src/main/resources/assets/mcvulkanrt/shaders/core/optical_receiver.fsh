#version 330
uniform sampler2D ReceiverDistanceSampler;
layout(std140) uniform OpticalFrame { mat4 ViewFromClip; mat4 ViewRotation; };
#moj_import <mcvulkanrt:receiver_plane.glsl>
out vec4 fragColor;

void main() {
    fragColor = opticalReceiverPlane(ReceiverDistanceSampler, ivec2(gl_FragCoord.xy));
}
