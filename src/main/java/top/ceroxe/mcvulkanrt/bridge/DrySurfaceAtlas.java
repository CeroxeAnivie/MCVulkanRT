package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;

/** A bounded, independently packed relief field aligned to the installed block atlas. No per-chunk material lookup. */
final class DrySurfaceAtlas {
    private static final int MAX_EDGE=2048;
    private record Tile(Identifier id,int x,int y,int w,int h,int padding,boolean animated) {}
    private record Pixels(int w,int h,byte[] rgba) {}
    private static CompletableFuture<Pixels> pending;
    private static TextureAtlas source;
    private static boolean requested;
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static volatile long generation;
    private DrySurfaceAtlas() {}

    static void prepare(TextureAtlas atlas) {
        close(); source=atlas;
    }
    private static void request(TextureAtlas atlas) {
        requested=true; long id=generation;
        int w=atlas.getTexture().getWidth(0), h=atlas.getTexture().getHeight(0);
        var tiles=new ArrayList<Tile>();
        for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()) {
            var s=sprite.contents(); String path=s.name().getPath();
            // Transparent ice shares its optical path with glass; solid ice is an opaque receiver.
            if(!path.startsWith("block/") || path.contains("water") || path.contains("glass") || path.endsWith("/ice") || path.contains("/frosted_ice_") || path.contains("lava")) continue;
            // getX/Y is the allocation origin; the sprite sampled by terrain begins after its mip border.
            int x=Math.round(sprite.getU0()*w),y=Math.round(sprite.getV0()*h);
            tiles.add(new Tile(s.name(),x,y,s.width(),s.height(),x-sprite.getX(),s.isAnimated()));
        }
        var resources=Minecraft.getInstance().getResourceManager();
        pending=CompletableFuture.supplyAsync(()->build(resources,tiles,w,h,id));
    }
    private static Pixels build(ResourceManager resources,List<Tile> tiles,int w,int h,long generationId) {
        int scale=1; while(Math.ceilDiv(Math.max(w,h),scale)>MAX_EDGE) scale*=2;
        int aw=Math.ceilDiv(w,scale),ah=Math.ceilDiv(h,scale); byte[] out=null;
        for(var tile:tiles) {
            if(generationId!=generation) return null;
            int tw=tile.w/scale,th=tile.h/scale;
            if(tw<4 || th<4 || (tile.x|tile.y|tile.w|tile.h)%scale!=0) continue;
            var base=SurfaceRoughness.spriteTexture(tile.id); String path=tile.id.getPath();
            var ore=OreVeins.forSprite(tile.id);
            var authored=resources.getResource(base.withPath(p->p.substring(0,p.length()-4)+"_n.png"));
            var frozen=tile.id.getNamespace().equals("minecraft")?FrozenSurface.forName(path.substring("block/".length())):FrozenSurface.NONE;
            var family=SurfaceFamily.sprite(tile.id);
            // Unknown/modded sprites keep the authored/flat route. Do not apply an inferred lobe
            // to a normal-mapped relief surface, leaf animation, or a luminous silhouette.
            int finish=tile.id.getNamespace().equals("minecraft") && SurfaceFamily.classified(path.substring(6))?family.rasterLayer():0;
            // A pack with an authored reflectance map owns the material response, including a matte override.
            if((frozen!=FrozenSurface.NONE || finish!=0) && resources.getResource(SurfaceRoughness.specularTexture(base)).isPresent()){
                frozen=FrozenSurface.NONE;finish=0;
            }
            boolean top=path.endsWith("/tall_grass_top") || path.endsWith("/large_fern_top");
            boolean bottom=path.endsWith("/tall_grass_bottom") || path.endsWith("/large_fern_bottom");
            boolean stalk=path.endsWith("/fern") || path.endsWith("/short_grass") || top || bottom;
            boolean leaf=family==SurfaceFamily.LEAF || path.endsWith("_leaves") || stalk;
            if(stalk || ore==OreVeins.LUMINOUS_SPRITE || (authored.isPresent() && finish<247))finish=0;
            if(tile.animated){
                // A flipbook shares its macro finish across frames, but not its texel normals.
                // Do not freeze the first frame's relief or interfere with animated media/emitters.
                if(finish==0 || ore!=OreVeins.NONE || authored.isPresent())continue;
                if(out==null)out=new byte[Math.multiplyExact(Math.multiplyExact(aw,ah),4)];
                for(int y=0;y<th;y++)for(int x=0;x<tw;x++){
                    int off=((tile.y/scale+y)*aw+tile.x/scale+x)*4;
                    out[off]=out[off+1]=(byte)128;out[off+2]=(byte)finish;
                    out[off+3]=(byte)surfaceDetail(finish,0,128);
                }
                continue;
            }
            boolean natural=leaf || family.relief>0;
            if(authored.isEmpty() && !natural && ore==OreVeins.NONE && frozen==FrozenSurface.NONE && finish==0) continue;
            var resource=authored.isPresent()?authored:resources.getResource(base);
            if(resource.isEmpty()) continue;
            var colourResource=ore!=OreVeins.NONE && authored.isPresent()?resources.getResource(base):java.util.Optional.<net.minecraft.server.packs.resources.Resource>empty();
            try(var input=resource.get().open();var image=NativeImage.read(input);
                var colourStream=colourResource.isPresent()?colourResource.get().open():null;
                var colour=colourStream!=null?NativeImage.read(colourStream):null) {
                if(image.getWidth()!=tile.w || image.getHeight()!=tile.h) continue;
                var oreImage=authored.isEmpty()?image:colour;
                boolean classify=ore!=OreVeins.NONE && oreImage!=null && oreImage.getWidth()==tile.w && oreImage.getHeight()==tile.h;
                if(out==null) out=new byte[Math.multiplyExact(Math.multiplyExact(aw,ah),4)];
                int pad=stalk && tile.padding>=scale ? 1:0;
                for(int y=-pad;y<th+pad;y++)for(int x=-pad;x<tw+pad;x++) {
                    int ix=Math.clamp(x,0,tw-1)*scale+scale/2,iy=Math.clamp(y,0,th-1)*scale+scale/2;
                    int off=((tile.y/scale+y)*aw+tile.x/scale+x)*4;
                    int c=image.getPixel(ix,iy), height;
                    if(authored.isPresent()) {out[off]=(byte)(c>>16);out[off+1]=(byte)(c>>8);height=c>>>24;}
                    else {
                        float slope=family.relief>0?family.relief:.36f;
                        float dx=(luma(image,ix+scale,iy)-luma(image,ix-scale,iy))*slope,dy=(luma(image,ix,iy+scale)-luma(image,ix,iy-scale))*slope;
                        out[off]=(byte)Math.round(128-dx);out[off+1]=(byte)Math.round(128+dy);
                        // Only stone, mineral matrices and carved wood warrant a parallax march. Other
                        // substrates use the baked normal without extra texture reads at close range.
                        height=family==SurfaceFamily.ROCK || family==SurfaceFamily.MINERAL_MATRIX || family==SurfaceFamily.WOOD
                                ?Math.round(184+luma(image,ix,iy)*.26f):255;
                    }
                    // B=0 is the absence of a surface. The remaining bits bound ray travel before another sprite.
                    int edge=Math.max(0,Math.min(Math.min(x,tw-1-x),Math.min(y,th-1-y)));
                    if(frozen!=FrozenSurface.NONE || finish!=0) {
                        int response=finish!=0?finish:frozen.layer;
                        // A vein and its rock share a sprite, not a finish or emissive response.
                        if(classify && ore.mineral(oreImage.getPixel(ix,iy)))response=243;
                        out[off+2]=(byte)response;
                        // Signed local contrast around this texel, not the darkness of its pigment.
                        // Filter it out with the normal when the texture stops resolving on screen.
                        float cavity=authored.isPresent()?0:luma(image,ix,iy)-.25f*(luma(image,ix-scale,iy)+luma(image,ix+scale,iy)+luma(image,ix,iy-scale)+luma(image,ix,iy+scale));
                        out[off+3]=(byte)surfaceDetail(response,edge,Math.clamp(Math.round(128+2*cavity),0,255));
                    } else if(ore==OreVeins.LUMINOUS_SPRITE) {
                        // 64 has zero border distance and is not a relief layer. Let the already
                        // filtered colour/alpha sprite describe its silhouette at every mip level.
                        out[off+2]=64;
                        if(path.equals("block/glow_lichen"))out[off+3]=(byte)255;
                    } else if(stalk && pad>0) {
                        // Only padded sprites have an unambiguous identity at an exact quad corner.
                        float tip=1-Math.clamp(y/(float)(th-1),0,1);
                        if(top)tip=.5f+.5f*tip;else if(bottom)tip*=.5f;
                        out[off+2]=(byte)255;out[off+3]=(byte)Math.round(tip*255);
                    } else {
                        // Bit 6 in solid tiles marks the mineral, not its stone matrix. 63 texels of
                        // border clearance is already far beyond the shader's maximum displacement.
                        int tag=leaf?128:classify && ore.mineral(oreImage.getPixel(ix,iy))?64:0;
                        out[off+2]=(byte)(tag|1+Math.min(leaf?100:62,edge));out[off+3]=(byte)height;
                    }
                }
            } catch(IOException e) { if(generationId==generation) MCVulkanRTClient.LOG.warn("Could not decode dry surface map: sprite={}",tile.id,e); }
        }
        return out==null?null:new Pixels(aw,ah,out);
    }
    // Carved substrates reserve the upper nibble for a safe shift distance in atlas texels.
    static int surfaceDetail(int layer,int edge,int localHeight){
        return layer==231 || layer==235 || layer==243 ? Math.min(edge,15)<<4 | localHeight>>4 : localHeight;
    }
    private static float luma(NativeImage im,int x,int y) {
        int c=im.getPixel(Math.clamp(x,0,im.getWidth()-1),Math.clamp(y,0,im.getHeight()-1));
        return ((c>>16&255)*54+(c>>8&255)*183+(c&255)*19)/256f;
    }
    static GpuTextureView ready() {
        if(source!=null && !requested)request(source);
        if(pending==null || !pending.isDone())return view;
        var job=pending;pending=null;Pixels pixels;
        try {pixels=job.join();}catch(CompletionException e){MCVulkanRTClient.LOG.error("Dry surface field failed to build; using flat materials",e.getCause());return null;}
        if(pixels==null)return null;
        var dev=RenderSystem.getDevice();
        texture=dev.createTexture(()->"MCVulkanRT dry surface field",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM,pixels.w,pixels.h,1,1);
        var staging=MemoryUtil.memAlloc(pixels.rgba.length);
        try {staging.put(pixels.rgba).flip();dev.createCommandEncoder().writeToTexture(texture,staging,0,0,0,0,pixels.w,pixels.h);}
        finally {MemoryUtil.memFree(staging);}
        return view=dev.createTextureView(texture);
    }
    static void suspend() {
        if(!requested)return;
        generation++;requested=false;pending=null;
        if(view!=null){view.close();view=null;}if(texture!=null){texture.close();texture=null;}
    }
    static void close() {suspend();source=null;}
}
