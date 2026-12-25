#version 450
// If a light frame is unavailable, resolve the current native raster.
#moj_import <mcvulkanrt:display_color.glsl>
uniform sampler2D NativeSampler;
uniform sampler2D DepthSampler;
uniform sampler2D ReceiverMaterialSampler;
uniform sampler2D ReceiverMotionSampler;
in vec2 texCoord;
out vec4 fragColor;
layout(location=1) out vec4 visibleMaterial;
layout(location=2) out vec4 visibleReceiver;
vec4 layerMaterial;
#moj_import <mcvulkanrt:cutout_layers.glsl>
void shadeLayer(float z,vec3 rgb,vec4 packet,float coverage){fragColor=vec4(rgb,1.);}
#moj_import <mcvulkanrt:cutout_resolve.glsl>
