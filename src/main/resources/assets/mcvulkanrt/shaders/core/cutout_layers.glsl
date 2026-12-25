#ifdef CUTOUT_LAYERS
// Heads contain one-based indices. The opaque raster owns full coverage;
// fractional fragments preserve that surface until both are lit.
struct CutoutNode { uint next,depth,colour,material,geometry,light; };
layout(std430,binding=4) coherent buffer CutoutHeads {
    uint layerWidth,layerHeight,usedNodes,overflows;
    uint firstNode[];
};
layout(std430,binding=5) coherent buffer CutoutFragments { CutoutNode fragments[]; };
uint cutoutPixel(){return uint(gl_FragCoord.y)*layerWidth+uint(gl_FragCoord.x);}
const uint INDEX_MASK=0xffffffu;
const uint MAX_LAYERS=96u;
// 97 is a saturated chain, not an owner. Do not change the low 24 bits:
// they still link the layers accepted before saturation.
const uint SATURATED_CHAIN=(MAX_LAYERS+1u)<<24;
// Only node links carry eligibility. Preserve the original alpha test before
// quantization, independently of fractional coverage and the head count.
const uint ALPHA_ELIGIBLE=0x80000000u;
// Owner bits belong to the separate owner word, never to a neighbour's head.
const uint RESOLVED_OWNER=0x80000000u;
const uint RASTER_OWNER=0x40000000u;
// Preserve the nonnegative light packet, including zero, under the sign tag.
float rasterSky(float sky){return uintBitsToFloat(floatBitsToUint(sky)|0x80000000u);}
#moj_import <mcvulkanrt:cutout_spill.glsl>
// The optional tail after the tile bits consists of power-of-two bank
// counters. Each ray belongs to one bank, regardless of submission order.
// A dense patch shares capacity with distant pixels rather than exhausting
// its tile. One exhausted bank cannot switch the whole frame to alpha test.
uint bankBase(){return layerWidth*layerHeight+((layerWidth+15u)>>4)*((layerHeight+15u)>>4);}
uint bankIndex(uint p,uint banks){return (p^(p>>8)^(p>>16))&(banks-1u);}
uint nodeCapacity(){return min(uint(fragments.length()),SPILL_INDEX-1u);}
uint bankCapacity(uint capacity,uint banks,uint bank){return capacity/banks+uint(bank<capacity%banks);}
bool exhaustedBank(uint p){
    uint base=bankBase(),banks=uint(firstNode.length())-base;
    uint capacity=nodeCapacity();
    if(banks==0u)return usedNodes>capacity;
    uint bank=bankIndex(p,banks);
    return firstNode[base+bank]>bankCapacity(capacity,banks,bank);
}
bool cutoutRasterFallback(uint pixel){
    return overflows!=0u && ((firstNode[pixel]&~INDEX_MASK)==SATURATED_CHAIN || exhaustedBank(pixel));
}
#ifdef ALPHA_CUTOUT
uniform sampler2D DepthSampler;
void storeCutout(vec4 colour,vec4 material,vec4 packet){
    uvec2 pixel=uvec2(gl_FragCoord.xy);
    if(pixel.x>=layerWidth || pixel.y>=layerHeight)return;
    uint p=cutoutPixel();
    uint prior=firstNode[p],count=prior>>24;
    bool eligible=colour.a>=ALPHA_CUTOUT;
    CutoutNode node=CutoutNode((prior&INDEX_MASK)|(eligible?ALPHA_ELIGIBLE:0u),
            floatBitsToUint(gl_FragCoord.z),packUnorm4x8(colour),packUnorm4x8(material),
            packHalf2x16(packet.xy),packHalf2x16(packet.zw));
    if(count<MAX_LAYERS){
        uint base=bankBase(),banks=uint(firstNode.length())-base;
        uint capacity=nodeCapacity();
        uint id=capacity;
        if(banks==0u)id=atomicAdd(usedNodes,1u);
        else{
            uint bank=bankIndex(p,banks);
            uint slot=atomicAdd(firstNode[base+bank],1u);
            if(slot<bankCapacity(capacity,banks,bank))id=slot*banks+bank;
        }
        if(id<capacity){
            // Insert once while this pixel is exclusive. Never deduplicate or
            // truncate by depth here: bank demand must be independent of order.
            uint head=prior&INDEX_MASK,cursor=head,previous=0u;
            for(uint i=0u;i<count && cursor!=0u;i++){
                CutoutNode other=fragments[cursor-1u];
                if(precedesCutout(node,other,false))break;
                previous=cursor;
                cursor=other.next&INDEX_MASK;
            }
            node.next=(node.next&ALPHA_ELIGIBLE)|cursor;
            fragments[id]=node;
            if(previous==0u)head=id+1u;
            else fragments[previous-1u].next=(fragments[previous-1u].next&ALPHA_ELIGIBLE)|(id+1u);
            firstNode[p]=((count+1u)<<24)|head;
            if(prior==0u)atomicOr(firstNode[spillTile(pixel)],1u);
            return;
        }
    }
    // One failed allocation at most per pixel. The whole affected bank uses
    // the same alpha rule, irrespective of the order of cross-pixel atomics.
    if(count<=MAX_LAYERS){
        firstNode[p]=SATURATED_CHAIN|(prior&INDEX_MASK);
        atomicOr(firstNode[spillTile(pixel)],2u);
        atomicOr(overflows,1u);
    }
    offerSpill(p,node,eligible);
}
#endif
#endif
