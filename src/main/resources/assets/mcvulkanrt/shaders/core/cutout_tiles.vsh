#version 450
layout(std430,binding=4) readonly buffer TileMap {
    uint w,h,count,overflow;
    uint entries[];
};
out vec2 texCoord;
void main(){
    uint tile=uint(gl_VertexID)/6u;
    if(entries[w*h+tile]==0u){
        gl_Position=vec4(-2.,-2.,0.,1.);
        texCoord=vec2(0.);
        return;
    }
    uint stride=(w+15u)/16u;
    uint i=uint(gl_VertexID)%6u;
    uvec2 corner=uvec2(i==1u || i==2u || i==4u,i==2u || i>=4u);
    uvec2 screen=16u*(uvec2(tile%stride,tile/stride)+corner);
    texCoord=vec2(screen)/vec2(w,h);
    gl_Position=vec4(2.*texCoord-1.,0.,1.);
}
