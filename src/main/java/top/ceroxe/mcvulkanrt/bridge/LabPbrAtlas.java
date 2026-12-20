package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlTexture;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL45C.glTextureSubImage2D;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;

/** Packed full-resolution data planes. One page-table entry per aligned block of atlas texels.
 * Only selected sprites upload, and a clock change replaces only its own rectangle. */
final class LabPbrAtlas {
    private LabPbrAtlas() {}
    private record Tile(Object key,int x,int y,int w,int h,int tag) {}
    private record Rect(Tile tile,int x,int y) {}
    private static final Map<GpuTexture,LabPbrAtlas> atlases=new IdentityHashMap<>();
    private static final Map<Object,LabPbrAtlas> owners=new IdentityHashMap<>();
    private static final Set<LabPbrAtlas> pending=new LinkedHashSet<>();
    private static LabPbrAtlas blocks=new LabPbrAtlas();
    private static boolean hasModelMaps;
    private final Map<Object,Rect> rects=new IdentityHashMap<>();
    private final Map<Object,Upload> dirty=new IdentityHashMap<>();
    private record Upload(byte[] normal,byte[] spec,int depth) {}
    // Raster-only fluids never enter the RT triangle selection. Follow the actual
    // model sprites, including a pack's replacements, without creating RT assets.
    private final List<FluidMap> fluidMaps=new ArrayList<>();
    private boolean fluidsResolved;
    private static final class FluidMap {
        final Tile tile;
        final LabPbr.Sheet sheet;
        final byte[] bytes;
        long previous=Long.MIN_VALUE;
        FluidMap(Tile tile,LabPbr.Sheet sheet){
            this.tile=tile;this.sheet=sheet;bytes=new byte[Math.multiplyExact(tile.w*tile.h,4)];
        }
        void update(long tick){
            long state=sheet.state(tick);if(state==previous)return;
            previous=state;
            if(sheet.spec){
                for(int y=0,i=0;y<tile.h;y++)for(int x=0;x<tile.w;x++,i+=4)
                    SurfaceRoughness.put(bytes,i,sheet.sample(x,y,tile.w,tile.h,state));
                queue(tile.key,null,bytes,0);
            }else queue(tile.key,bytes,null,sheet.writeNormal(bytes,tile.w,tile.h,state));
        }
    }
    private void prepareFluids(Minecraft mc){
        var models=mc.getModelManager().getFluidStateModelSet();
        Set<Object> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        for(var fluid:net.minecraft.core.registries.BuiltInRegistries.FLUID){
            var state=fluid.defaultFluidState();if(!state.is(net.minecraft.tags.FluidTags.WATER))continue;
            var model=models.get(state);
            addFluid(model.stillMaterial().sprite(),seen,mc);
            addFluid(model.flowingMaterial().sprite(),seen,mc);
            if(model.overlayMaterial()!=null)addFluid(model.overlayMaterial().sprite(),seen,mc);
        }
        fluidsResolved=true;
    }
    private void addFluid(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite,Set<Object> seen,Minecraft mc){
        var contents=sprite.contents();var rect=rects.get(contents);
        if(rect==null||!seen.add(contents))return;
        var tile=rect.tile;var clock=((SpritePixels)tile.key).mcvulkanrt$animation();
        for(int c=0;c<2;c++){
            var sheet=LabPbr.sidecar(mc.getResourceManager(),SurfaceRoughness.spriteTexture(contents.name()),
                    tile.w,tile.h,clock,c==1,MaterialSource.of(contents));
            if(sheet==null)continue;
            var map=new FluidMap(tile,sheet);
            if(sheet.animated())fluidMaps.add(map);else map.update(0);
        }
    }
    private int width,height,page,packedWidth,packedHeight;
    private Plane lookup,bounds,normals,specular;
    private static final class Plane {
        final GpuTexture texture;
        final GpuTextureView view;
        Plane(int w,int h,GpuFormat format,String name,int levels){
            var dev=RenderSystem.getDevice();
            texture=dev.createTexture(()->name,GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,format,w,h,1,levels);
            view=dev.createTextureView(texture);
        }
        void material(ByteBuffer buf,byte[] data,Rect r,boolean spec){
            var encoder=RenderSystem.getDevice().createCommandEncoder();
            int w=r.tile.w,h=r.tile.h;
            buf.clear().put(data).flip();
            for(int level=0;level<texture.getMipLevels();level++){
                if(level!=0){reduce(buf,w,h,spec);w>>=1;h>>=1;}
                encoder.writeToTexture(texture,buf,level,0,r.x>>level,r.y>>level,w,h);
            }
        }
        void upload(ByteBuffer data,int x,int y,int w,int h){
            // 26.2's GL ByteBuffer upload always uses GL_UNSIGNED_BYTE, even for RGBA16.
            // Keep the offsets, flags and tile ID as four true 16-bit components.
            if(texture instanceof GlTexture gl){
                glPixelStorei(GL_UNPACK_ROW_LENGTH,w);
                glPixelStorei(GL_UNPACK_SKIP_ROWS,0);
                glPixelStorei(GL_UNPACK_SKIP_PIXELS,0);
                glPixelStorei(GL_UNPACK_ALIGNMENT,4);
                glTextureSubImage2D(gl.glId(),0,x,y,w,h,GL_RGBA,GL_UNSIGNED_SHORT,data);
            }else RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture,data,0,0,x,y,w,h);
        }
        void close(){view.close();texture.close();}
    }
    // Reduce each tile independently in the staging buffer. Stop at page alignment so a
    // mip texel never spans two sprites. Majority class wins; ties use the first sample.
    static void reduce(ByteBuffer buf,int w,int h,boolean spec){
        buf.position(0);
        for(int y=0;y<h;y+=2)for(int x=0;x<w;x+=2){
            int top=(y*w+x)*4,bottom=top+w*4;
            for(int c=0;c<4;c++){
                int a=buf.get(top+c)&255,b=buf.get(top+4+c)&255,d=buf.get(bottom+c)&255,e=buf.get(bottom+4+c)&255;
                int value=spec&&c!=0?LabPbr.reduceCode(c,a,b,d,e):(a+b+d+e+2)>>2;
                buf.put((byte)value);
            }
        }
        buf.flip();
    }
    static void prepare(TextureAtlas atlas){
        if(atlases.containsKey(atlas.getTexture()))return;
        var field=new LabPbrAtlas();field.layout(atlas);
        atlases.put(atlas.getTexture(),field);
        for(var key:field.rects.keySet())owners.put(key,field);
        if(BlockAtlas.TEXTURE_LOCATION.equals(atlas.location()))blocks=field;
        else hasModelMaps|=!field.rects.isEmpty();
    }
    static void standalone(GpuTexture texture,int w,int h){
        if(atlases.containsKey(texture))return;
        var field=new LabPbrAtlas();field.width=field.packedWidth=w;field.height=field.packedHeight=h;
        field.page=Integer.lowestOneBit(w|h);
        field.rects.put(texture,new Rect(new Tile(texture,0,0,w,h,1),0,0));
        owners.put(texture,field);atlases.put(texture,field);
        hasModelMaps=true;
    }
    private void layout(TextureAtlas atlas){
        var resources=Minecraft.getInstance().getResourceManager();
        width=atlas.getTexture().getWidth(0);height=atlas.getTexture().getHeight(0);
        var tiles=new ArrayList<Tile>();int alignment=width|height;long area=0;
        for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()){
            var s=sprite.contents();var base=SurfaceRoughness.spriteTexture(s.name());
            if(!MaterialSource.mapped(resources,base,s))continue;
            int x=Math.round(sprite.getU0()*width),y=Math.round(sprite.getV0()*height);
            tiles.add(new Tile((SpritePixels)(Object)s,x,y,s.width(),s.height(),tiles.size()+1));
            alignment|=x|y|s.width()|s.height();area+=(long)s.width()*s.height();
        }
        if(tiles.isEmpty())return;
        page=Math.min(32,Integer.lowestOneBit(alignment));
        // Try columns as well as rows. One tall strip without animation metadata can
        // otherwise leave an entire row of several thousand texels unused on both planes.
        packedWidth=width;packedHeight=height;
        for(var t:tiles)rects.put(t.key,new Rect(t,t.x,t.y));
        pack(tiles,area,false);pack(tiles,area,true);
        MCVulkanRTClient.LOG.info("LabPBR: {} materials on {}, {}x{} data planes, {} px pages",tiles.size(),atlas.location(),packedWidth,packedHeight,page);
    }
    private void pack(List<Tile> tiles,long area,boolean columns){
        long best=(long)packedWidth*packedHeight;
        if(best==area)return;
        var order=columns?Comparator.comparingInt(Tile::w).thenComparingInt(Tile::h)
                :Comparator.comparingInt(Tile::h).thenComparingInt(Tile::w);
        tiles.sort(order.reversed());
        int side=Math.max(height,width),widest=0;
        for(var t:tiles)widest=Math.max(widest,columns?t.h:t.w);
        int quantum=Math.max(page,Math.min(256,Integer.highestOneBit(widest)));
        int root=Math.max(widest,Math.ceilDiv((int)Math.ceil(Math.sqrt(area)),quantum)*quantum);
        int span=0,extent=0;
        for(int candidate=Math.min(root,side);;candidate=Math.min(side,candidate+quantum)){
            int used=0,shelves=0;
            for(var t:tiles){
                int length=columns?t.h:t.w;
                if(used+length>candidate)used=0;
                if(used==0)shelves+=columns?t.w:t.h;
                used+=length;
            }
            long cost=(long)candidate*shelves;
            if(shelves<=side&&cost<best){best=cost;span=candidate;extent=shelves;}
            if(candidate==side||best==area)break;
        }
        if(span==0)return;
        packedWidth=columns?extent:span;packedHeight=columns?span:extent;
        int x=0,y=0,row=0;
        for(var t:tiles){
            int length=columns?t.h:t.w;
            if(x+length>span){x=0;y+=row;}
            if(x==0)row=columns?t.w:t.h;
            rects.put(t.key,new Rect(t,columns?y:x,columns?x:y));x+=length;
        }
    }
    static boolean present(){return !blocks.rects.isEmpty();}
    static boolean modelsPresent(){return hasModelMaps;}
    static boolean contains(Object key){return key!=null&&owners.containsKey(key);}
    static boolean ready(){return blocks.lookup!=null;}
    static void queue(Object key,byte[] n,byte[] s,int depth){
        var field=owners.get(key);if(field==null||n==null&&s==null)return;
        var old=field.dirty.get(key);
        field.dirty.put(key,new Upload(n!=null||old==null?n:old.normal,s!=null||old==null?s:old.spec,n!=null||old==null?depth:old.depth));
        pending.add(field);
    }
    static void flush(){
        if(present()&&top.ceroxe.mcvulkanrt.RenderStatus.current().mode()==top.ceroxe.mcvulkanrt.RenderStatus.Mode.ACTIVE){
            var mc=Minecraft.getInstance();
            if(mc.level!=null){
                if(!blocks.fluidsResolved)blocks.prepareFluids(mc);
                for(var map:blocks.fluidMaps)map.update(mc.level.getGameTime());
            }
        }
        for(var field:pending)field.upload();pending.clear();
    }
    private void upload(){
        if(dirty.isEmpty())return;
        if(lookup==null){
            int levels=1+Integer.numberOfTrailingZeros(page);
            lookup=new Plane(width/page,height/page,GpuFormat.RGBA16_UNORM,"LabPBR page table",1);
            // One descriptor per sprite, not per pixel or POM step. All ray taps clamp
            // to texel centres inside this rectangle, even when two tiles share a mip.
            int span=Math.min(256,rects.size());
            bounds=new Plane(span,Math.ceilDiv(rects.size(),span),GpuFormat.RGBA16_UNORM,"LabPBR tile bounds",1);
            var table=MemoryUtil.memCalloc(span*bounds.texture.getHeight(0)*8);
            try{
                for(var r:rects.values()){
                    var t=r.tile;table.position((t.tag-1)*8);
                    table.putShort((short)r.x).putShort((short)r.y).putShort((short)t.w).putShort((short)t.h);
                }
                bounds.upload(table.clear(),0,0,span,bounds.texture.getHeight(0));
            }finally{MemoryUtil.memFree(table);}
            normals=new Plane(packedWidth,packedHeight,GpuFormat.RGBA8_UNORM,"LabPBR normal / AO / height",levels);
            specular=new Plane(packedWidth,packedHeight,GpuFormat.RGBA8_UNORM,"LabPBR specular / emission",levels);
            // Zeros indicate no material, including not-yet-resident sprites.
            int rows=Math.max(1,Math.min(128,height/page));
            var zeros=MemoryUtil.memCalloc(width/page*rows*8);
            try{for(int y=0;y<height/page;y+=rows)lookup.upload(zeros,0,y,width/page,Math.min(rows,height/page-y));}
            finally{MemoryUtil.memFree(zeros);}
        }
        int bytes=0;
        for(var key:dirty.keySet()){var t=rects.get(key).tile;bytes=Math.max(bytes,Math.max(t.w*t.h*4,t.w/page*(t.h/page)*8));}
        var buf=MemoryUtil.memAlloc(bytes);
        try{
            for(var e:dirty.entrySet()){
                var r=rects.get(e.getKey());var t=r.tile;var u=e.getValue();
                if(u.normal!=null)normals.material(buf,u.normal,r,false);
                if(u.spec!=null)specular.material(buf,u.spec,r,true);
                int flags=resident.getOrDefault(t.key,0)|(u.normal!=null?1:0)|(u.spec!=null?2:0);
                if(u.normal!=null)flags=(flags&3)|(u.depth<<8);
                if(Objects.equals(resident.put(t.key,flags),flags))continue;
                buf.clear();
                // Signed offset modulo 65536, flags and a sprite ID for parallax bounds.
                int tag=t.tag-1;
                flags|=(tag>>>16)<<2;
                for(int i=0;i<t.w/page*(t.h/page);i++)buf.putShort((short)(r.x-t.x)).putShort((short)(r.y-t.y)).putShort((short)flags).putShort((short)tag);
                lookup.upload(buf.flip(),t.x/page,t.y/page,t.w/page,t.h/page);
            }
            dirty.clear();
        }finally{MemoryUtil.memFree(buf);}
    }
    private final Map<Object,Integer> resident=new IdentityHashMap<>();
    static GpuTextureView table(GpuTextureView fallback){return ready()?blocks.lookup.view:fallback;}
    static GpuTextureView bounds(GpuTextureView fallback){return ready()?blocks.bounds.view:fallback;}
    static GpuTextureView normals(GpuTextureView fallback){return ready()?blocks.normals.view:fallback;}
    static GpuTextureView specular(GpuTextureView fallback){return ready()?blocks.specular.view:fallback;}
    static LabPbrAtlas model(GpuTexture texture){var field=atlases.get(texture);return field!=null&&field.lookup!=null?field:null;}
    void bind(com.mojang.blaze3d.systems.RenderPass pass){
        var nearest=RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST);
        pass.bindTexture("LabPageSampler",lookup.view,nearest);pass.bindTexture("LabBoundsSampler",bounds.view,nearest);
        pass.bindTexture("LabNormalSampler",normals.view,RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR,true));
        pass.bindTexture("LabSpecSampler",specular.view,RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.NEAREST,true));
    }
    static void close(){
        for(var field:atlases.values())field.release();
        atlases.clear();owners.clear();pending.clear();blocks=new LabPbrAtlas();hasModelMaps=false;
    }
    private void release(){
        if(lookup!=null)lookup.close();if(bounds!=null)bounds.close();if(normals!=null)normals.close();if(specular!=null)specular.close();
        lookup=bounds=normals=specular=null;rects.clear();dirty.clear();resident.clear();fluidMaps.clear();
    }
}
