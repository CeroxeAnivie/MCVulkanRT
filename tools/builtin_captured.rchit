#version 460
#extension GL_EXT_ray_tracing : require
layout(set=0,binding=3,std430) readonly buffer VertexBytes { uint data[]; } vertices;
layout(set=0,binding=4,std430) readonly buffer IndexBytes { uint data[]; } indices;
layout(set=0,binding=5,std430) readonly buffer GeometryMeta { uint data[]; } meta;
layout(location=0) rayPayloadInEXT vec4 payload;
hitAttributeEXT vec2 barycentrics;
uint readWord(uint byteOffset){ return vertices.data[byteOffset>>2u]; }
uint readIndex(uint byteOffset,uint element,uint encoding){
    if(encoding==1u){ uint word=indices.data[(byteOffset>>2u)+(element>>1u)]; return ((element&1u)==0u)?(word&0xffffu):(word>>16u); }
    return indices.data[(byteOffset>>2u)+element];
}
vec3 position(uint index,uint stride,uint offset){
    uint base=offset+index*stride;
    return vec3(uintBitsToFloat(readWord(base)),uintBitsToFloat(readWord(base+4u)),uintBitsToFloat(readWord(base+8u)));
}
void main(){
    uint slot=gl_InstanceCustomIndexEXT;
    uint base=slot*12u;
    uint stride=meta.data[base+0u];
    uint encoding=meta.data[base+3u];
    uint offset=meta.data[base+4u];
    uint indexOffset=meta.data[base+8u];
    uint triangle=gl_PrimitiveID;
    uint a=triangle*3u;
    uint ia=encoding==0u?a:readIndex(indexOffset,a,encoding);
    uint ib=encoding==0u?a+1u:readIndex(indexOffset,a+1u,encoding);
    uint ic=encoding==0u?a+2u:readIndex(indexOffset,a+2u,encoding);
    vec3 p0=position(ia,stride,offset);
    vec3 p1=position(ib,stride,offset);
    vec3 p2=position(ic,stride,offset);
    vec3 n=normalize(cross(p1-p0,p2-p0));
    vec3 color=0.18+0.82*abs(n);
    payload=vec4(color,1.0);
}
