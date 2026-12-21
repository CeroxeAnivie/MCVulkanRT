#version 330
uniform sampler2D ReceiverDistanceSampler;
uniform sampler2D ReceiverMotionSampler;
uniform sampler2D DepthSampler;
#moj_import <mcvulkanrt:receiver_geometry.glsl>
#define RASTER_PLANE_GUIDE
layout(std140) uniform OpticalFrame { mat4 ViewFromClip; mat4 ViewRotation; };
#moj_import <mcvulkanrt:receiver_plane.glsl>
out vec4 fragColor;

void main() {
    fragColor = opticalReceiverPlane(ReceiverDistanceSampler, ivec2(gl_FragCoord.xy));
}
