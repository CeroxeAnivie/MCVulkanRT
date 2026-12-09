uniform sampler2D HistorySampler;
layout(std140) uniform BounceFrame {
    vec4 EyeInField;
    ivec4 SectionRing;
    ivec4 ReadySections;
    vec4 PoolFaces[75]; // representative exposed face in field coordinates, area in square blocks
    vec4 Luminaires[32]; // w: RGB24, level in bits 24..27, small aperture in bit 28, sign for a filter exit
    vec4 ToIrradiance; // fine-field to irradiance-field offset in blocks; w is publication state
};
int fieldSlot(ivec3 section){
    if(any(lessThan(section,ivec3(0))) || any(greaterThanEqual(section,ivec3(5,3,5))))return -1;
    section=(section+SectionRing.xyz)%ivec3(5,3,5);
    int i=section.x+5*section.z+25*section.y;
    return (ReadySections[i>>5] & (1<<(i&31)))!=0?i:-1;
}
vec4 voxel(ivec3 cell) {
    if(any(lessThan(cell,ivec3(0))))return vec4(0,0,1./255.,0);
    int slot=fieldSlot(cell/16);
    if(slot<0)return vec4(0,0,1./255.,0);
    ivec3 b=cell%16;
    return texelFetch(HistorySampler,ivec2(slot%25*16+b.x,slot/25*256+b.y*16+b.z),0);
}
