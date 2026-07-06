#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;
hitAttributeEXT vec2 hitAttributes;

void main()
{
    payload = vec4(32.0 / 255.0, 128.0 / 255.0, 1.0, 1.0);
}
