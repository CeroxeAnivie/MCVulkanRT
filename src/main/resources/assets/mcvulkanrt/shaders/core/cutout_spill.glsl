// An overflow always switches the pixel to the original alpha test. A single
// qualifying winner suffices; compare it with the retained list during resolve.
layout(std430,binding=7) coherent buffer SpillRecords { uint spillWords[]; };
const uint SPILL_WORDS=6u;
const uint SPILL_INDEX=INDEX_MASK;
uint spillTile(uvec2 pixel){
    return layerWidth*layerHeight+(pixel.y>>4)*((layerWidth+15u)>>4)+(pixel.x>>4);
}
bool precedesCutout(CutoutNode a,CutoutNode b,bool fallback){
    if(a.depth!=b.depth)return a.depth>b.depth;
    if(!fallback && a.colour!=b.colour)return a.colour>b.colour;
    if(a.material!=b.material)return a.material>b.material;
    if(a.geometry!=b.geometry)return a.geometry>b.geometry;
    if(a.light!=b.light)return a.light>b.light;
    return a.colour>b.colour;
}
// Depth zero cannot be enqueued: all partial fragments are strictly in front
// of a nonnegative reverse-Z solid. Word 5 is independent of the packet.
CutoutNode readSpillFallback(uint pixel){
    uint base=pixel*SPILL_WORDS;
    return CutoutNode(ALPHA_ELIGIBLE,spillWords[base],spillWords[base+1u],
            spillWords[base+2u],spillWords[base+3u],spillWords[base+4u]);
}
#ifdef ALPHA_CUTOUT
void offerSpill(uint pixel,CutoutNode node,bool eligible){
    if(!eligible)return;
    uint base=pixel*SPILL_WORDS;
    if(spillWords[base]!=0u && !precedesCutout(node,readSpillFallback(pixel),true))return;
    spillWords[base+1u]=node.colour;
    spillWords[base+2u]=node.material;
    spillWords[base+3u]=node.geometry;
    spillWords[base+4u]=node.light;
    spillWords[base]=node.depth;
}
#else
bool hasSpillFallback(uint pixel){
    return (firstNode[pixel]&~INDEX_MASK)==SATURATED_CHAIN && spillWords[pixel*SPILL_WORDS]!=0u;
}
uint spillOwner(){return spillWords[cutoutPixel()*SPILL_WORDS+5u];}
void setSpillOwner(uint owner){spillWords[cutoutPixel()*SPILL_WORDS+5u]=owner;}
void clearSpill(uint pixel){
    uint base=pixel*SPILL_WORDS;
    spillWords[base+5u]=0u;
    if((firstNode[pixel]&~INDEX_MASK)==SATURATED_CHAIN){
        for(uint i=0u;i<5u;i++)spillWords[base+i]=0u;
    }
}
#endif
