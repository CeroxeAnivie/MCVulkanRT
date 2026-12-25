// Capacity fallback compares every qualifying fragment, including those that
// lost the allocation race. Only the final winner is shaded.
uint fallbackOwner(uint p,uint cursor,uint floorDepth,out CutoutNode winner){
    uint owner=0u;
    winner=CutoutNode(0u,0u,0u,0u,0u,0u);
    if(hasSpillFallback(p)){
        winner=readSpillFallback(p);
        if(winner.depth>floorDepth)owner=SPILL_INDEX;
    }
    for(uint visit=0u;visit<MAX_LAYERS && cursor!=0u && cursor<=uint(fragments.length());visit++){
        CutoutNode candidate=fragments[cursor-1u];
        if(candidate.depth<=floorDepth || (owner!=0u && candidate.depth<winner.depth))break;
        if((candidate.next&ALPHA_ELIGIBLE)!=0u && (owner==0u || precedesCutout(candidate,winner,true))){
            winner=candidate;
            owner=cursor;
        }
        cursor=candidate.next&INDEX_MASK;
    }
    return owner;
}
void main(){
    uint p=cutoutPixel();
    uint entry=firstNode[p],cursor=entry&INDEX_MASK;
    if(entry==0u)discard;
    bool rasterFallback=cutoutRasterFallback(p);
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    float solid=texelFetch(DepthSampler,pixel,0).r;
    uint floorDepth=floatBitsToUint(solid),ceiling=0xffffffffu;
    vec3 result=vec3(0.);
    float open=1.,ownerDepth=solid;
    uint owner=0u;
    CutoutNode node;
    if(rasterFallback)cursor=fallbackOwner(p,cursor,floorDepth,node);
#ifndef DEFER_LAYER_OWNER
    clearSpill(p);
#endif
    // Ordered chain: visit each contributing depth once, skipping coplanar
    // losers. The maximum sRGB slope is 12.92: even over black the remaining
    // unit-range light then contributes at most half an encoded output step.
    for(uint visit=0u;visit<MAX_LAYERS && cursor!=0u && open>.5/(255.*12.92);visit++){
        uint index=cursor;
        if(rasterFallback)cursor=0u;
        else{
            if(index>uint(fragments.length()))break;
            node=fragments[index-1u];
            cursor=node.next&INDEX_MASK;
            if(node.depth<=floorDepth)break;
            if(node.depth==ceiling)continue;
            ceiling=node.depth;
        }
        vec4 c=unpackUnorm4x8(node.colour);
        if(rasterFallback)c.a=1.;
        if(c.a==0.)continue;
        vec4 packet=vec4(unpackHalf2x16(node.geometry),unpackHalf2x16(node.light));
        float z=uintBitsToFloat(node.depth);
        layerMaterial=unpackUnorm4x8(node.material);
        shadeLayer(z,c.rgb,packet,c.a);
        result+=open*c.a*srgb_to_linear(clamp(fragColor.rgb,0.,1.));
        open*=1.-c.a;
        if(owner==0u && open<=.5){
            owner=index;
#ifndef DEFER_LAYER_OWNER
            ownerDepth=z;visibleMaterial=layerMaterial;visibleReceiver=packet;
            if(rasterFallback)visibleReceiver.a=rasterSky(visibleReceiver.a);
#endif
        }
    }
    if(open==1.)discard;
#ifdef DEFER_LAYER_OWNER
    if(owner!=0u)setSpillOwner(RESOLVED_OWNER|(rasterFallback?RASTER_OWNER:0u)|owner);
#else
    if(owner==0u){
        visibleMaterial=texelFetch(ReceiverMaterialSampler,pixel,0);
        visibleReceiver=texelFetch(ReceiverMotionSampler,pixel,0);
    }
    gl_FragDepth=ownerDepth;
#endif
    vec3 background=texelFetch(NativeSampler,pixel,0).rgb;
    fragColor=vec4(linear_to_srgb(result+open*srgb_to_linear(background)),1.);
}
