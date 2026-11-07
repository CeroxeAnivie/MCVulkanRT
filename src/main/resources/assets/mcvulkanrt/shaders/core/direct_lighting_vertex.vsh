#version 450
layout(location=0) out vec2 texCoord;

// Same full-screen triangle and UV convention as MC's screenquad vertex shader.
void main() {
    vec2 uv=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
    gl_Position=vec4(uv*vec2(2,2)+vec2(-1,-1),0,1);
    texCoord=uv;
}
