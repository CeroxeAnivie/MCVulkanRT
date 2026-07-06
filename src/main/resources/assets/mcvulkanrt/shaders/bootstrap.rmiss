#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;

void main()
{
    payload = vec4(8.0 / 255.0, 14.0 / 255.0, 28.0 / 255.0, 1.0);
}
