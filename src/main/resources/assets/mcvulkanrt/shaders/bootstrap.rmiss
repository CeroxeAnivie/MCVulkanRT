#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec4 payload;

void main()
{
    payload = vec4(92.0 / 255.0, 148.0 / 255.0, 224.0 / 255.0, 1.0);
}
