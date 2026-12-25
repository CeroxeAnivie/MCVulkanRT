#version 450
#moj_import <mcvulkanrt:cutout_layers.glsl>
layout(location=0) out vec4 visibleMaterial;
layout(location=1) out vec4 visibleReceiver;
void main(){
    uint p=cutoutPixel(),key=spillOwner();
    uint index=key&INDEX_MASK;
    CutoutNode node;
    bool fromSpill=index==SPILL_INDEX && (key&RASTER_OWNER)!=0u && hasSpillFallback(p);
    if(fromSpill)node=readSpillFallback(p);
    clearSpill(p);
    if((key&RESOLVED_OWNER)==0u || index==0u)discard;
    if(index==SPILL_INDEX){
        if(!fromSpill)discard;
    }else{
        if(index>uint(fragments.length()))discard;
        node=fragments[index-1u];
    }
    if(node.depth==0u || node.depth>floatBitsToUint(1.))discard;
    visibleMaterial=unpackUnorm4x8(node.material);
    visibleReceiver=vec4(unpackHalf2x16(node.geometry),unpackHalf2x16(node.light));
    if((key&RASTER_OWNER)!=0u)visibleReceiver.a=rasterSky(visibleReceiver.a);
    gl_FragDepth=uintBitsToFloat(node.depth);
}
