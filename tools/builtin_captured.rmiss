#version 460
#extension GL_EXT_ray_tracing : require
layout(location=0) rayPayloadInEXT vec4 payload;
void main(){ payload=vec4(0.035,0.045,0.065,1.0); }
