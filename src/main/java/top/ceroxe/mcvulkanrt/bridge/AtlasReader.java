package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;

/** Publishes exact animated opacity and per-sprite material inputs for ray lighting. */
public final class AtlasReader implements AutoCloseable {
    private static final AtomicLong NEXT_ID=new AtomicLong(2);
    private GpuTexture source;
    private long epoch;
    private int width,height,gridWidth;
    private List<Tile> tiles=List.of();
    private final Map<Identifier,Tile> roughnessTiles=new HashMap<>();
    private Tile[] grid=new Tile[0];
    private final Map<TerrainMesh,Tile[]> meshTiles=new WeakHashMap<>(),meshUsedTiles=new WeakHashMap<>();
    private final Map<FeatureVertices,Map<FeatureGeometry.Material,AtlasFeature>> featureTiles=new WeakHashMap<>();
    private final Set<Tile> selected=new LinkedHashSet<>(),dirty=new LinkedHashSet<>(),materialDirty=new LinkedHashSet<>();
    private final List<SurfaceRoughness.AnimatedMap> animatedRoughness=new ArrayList<>();
    private final AtlasSelection<Tile> selection=new AtlasSelection<>(selected);
    private final Map<TerrainFrame.Location,TerrainMesh> residentCutouts=new HashMap<>();
    private TerrainFrame.SceneDelta lastSelection;
    public long generation(){return epoch;}
    public boolean contains(Identifier texture){return TextureAtlas.LOCATION_BLOCKS.equals(texture);}
    public boolean poll(TerrainFrame terrain){return poll(terrain,List.of());}
    public boolean poll(TerrainFrame terrain,Iterable<FeatureGeometry.Part> features){
        long started=ComponentTiming.start();
        try {
            var atlas=Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
            var current=atlas.getTexture();
            if(current!=source){
                close();source=current;width=current.getWidth(0);height=current.getHeight(0);gridWidth=(width+15)/16;
                grid=new Tile[Math.multiplyExact(gridWidth,(height+15)/16)];var list=new ArrayList<Tile>();
                for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()){
                    var tile=new Tile(NEXT_ID.getAndAdd(4),sprite.getU0(),sprite.getV0(),sprite.getU1(),sprite.getV1(),
                        sprite.contents().width(),sprite.contents().height(),(SpritePixels)(Object)sprite.contents());
                    tile.spriteName=sprite.contents().name();
                    if(SurfaceRoughness.ENABLED)roughnessTiles.put(tile.spriteName,tile);
                    list.add(tile);int x0=Math.round(tile.u0*width),y0=Math.round(tile.v0*height);
                    for(int y=y0/16;y<=(y0+tile.height-1)/16;y++)for(int x=x0/16;x<=(x0+tile.width-1)/16;x++)grid[y*gridWidth+x]=tile;
                }
                tiles=List.copyOf(list);
            }
            if(source.isClosed())return false;
            selection.begin();
            selectTerrain(terrain);
            for(var part:features)if((part.visibilityMask()&2)!=0&&contains(part.material().texture())){
                var feature=feature(part.vertices(),part.material());
                if(!selection.mark(feature)){
                    selection.add(feature,feature.tiles());
                    for(var tile:feature.tiles())select(tile,part.material().doubleSided());
                }
            }
            selection.end();
            ComponentTiming.count("atlas.selectionAddedSources",selection.added());
            ComponentTiming.count("atlas.selectionRemovedSources",selection.removed());
            ComponentTiming.count("atlas.selectionStableOrderFrames",selection.stableOrder()?1:0);
            ComponentTiming.count("atlas.selectedTiles",selected.size());
        } finally {ComponentTiming.end("atlas.select",started);}
        started=ComponentTiming.start();
        try {
            for(var tile:selected){
                long revision=tile.pixels.mcvulkanrt$revision();
                if(tile.rgba==null||revision!=tile.revision){
                    var image=tile.pixels.mcvulkanrt$image();if(image==null||image.isClosed())return false;
                    boolean initial=tile.rgba==null;
                    if(initial){tile.rgba=new byte[Math.multiplyExact(Math.multiplyExact(tile.width,tile.height),4)];Arrays.fill(tile.rgba,(byte)255);}
                    boolean changed=tile.pixels.mcvulkanrt$writeRgba(tile.width,tile.height,false,tile.rgba);
                    if(initial||changed)dirty.add(tile);
                    tile.revision=revision;
                    ComponentTiming.count("atlas.samples",1);ComponentTiming.count("atlas.sampledPixels",(long)tile.width*tile.height);
                    if(changed)ComponentTiming.count("atlas.contentChanges",1);
                }else ComponentTiming.count("atlas.clockHits",1);
            }
            return true;
        }finally{ComponentTiming.end("atlas.sample",started);}
    }
    private void selectTerrain(TerrainFrame terrain){
        var delta=terrain.sceneDelta();
        if(delta!=null&&delta==lastSelection)return;
        boolean incremental=delta!=null&&lastSelection!=null&&delta.owner()==lastSelection.owner()
                &&delta.previousRevision()==lastSelection.revision();
        if(incremental){
            for(var key:delta.removals()){
                var old=residentCutouts.remove(key);if(old!=null)selection.release(meshUsedTiles.get(old));
            }
        }else{
            for(var old:residentCutouts.values())selection.release(meshUsedTiles.get(old));
            residentCutouts.clear();
        }
        for(var section:incremental?delta.upserts():terrain.sections()){
            var mesh=section.mesh();
            if(!mesh.cutout){
                for(var tile:mapping(mesh)){
                    if(tile!=null&&(tile.requiredVariants&4)==0){tile.requiredVariants|=4;materialDirty.add(tile);}
                }
                continue;
            }
            var old=residentCutouts.put(section.location(),mesh);if(old==mesh)continue;
            if(old!=null)selection.release(meshUsedTiles.get(old));
            var used=meshUsedTiles.computeIfAbsent(mesh,value->new LinkedHashSet<>(Arrays.asList(mapping(value))).toArray(Tile[]::new));
            selection.retain(used);for(var tile:used)select(tile,false);
        }
        lastSelection=delta;
    }
    private void select(Tile tile,boolean doubleSided){
        selected.add(tile);int bit=doubleSided?2:1;
        if((tile.requiredVariants&bit)==0){tile.requiredVariants|=bit;materialDirty.add(tile);}
    }
    public AtlasFeature feature(FeatureVertices vertices,FeatureGeometry.Material material){
        return featureTiles.computeIfAbsent(vertices,key->new HashMap<>()).computeIfAbsent(material,key->new AtlasFeature(vertices,key,this));
    }
    public Tile[] mapping(TerrainMesh mesh){return meshTiles.computeIfAbsent(mesh,value->{
        Tile[] result=new Tile[value.vertexCount/4];ByteBuffer v=value.hasAtlasCenters()?null:value.vertices();
        for(int q=0;q<result.length;q++){
            if(value.hasAtlasCenters())result[q]=find(value.atlasCenterU(q),value.atlasCenterV(q));
            else {float u=0,w=0;for(int i=0;i<4;i++){int p=(q*4+i)*28;u+=v.getFloat(p+16);w+=v.getFloat(p+20);}result[q]=find(u*.25f,w*.25f);}
        }
        return result;
    });}
    public Tile tile(Identifier atlas,float u,float v){if(!contains(atlas))throw new IllegalArgumentException("Unknown atlas");return find(u,v);}
    public Tile roughnessTile(Identifier sprite){return roughnessTiles.get(sprite);}
    private Tile find(float u,float v){
        int x=Math.clamp((int)(u*width)/16,0,gridWidth-1),y=Math.clamp((int)(v*height)/16,0,(height+15)/16-1);
        var tile=grid[y*gridWidth+x];if(tile!=null&&tile.contains(u,v))return tile;
        for(var candidate:tiles)if(candidate.contains(u,v))return candidate;
        throw new IllegalStateException("No native sprite covers UV "+u+","+v);
    }
    public boolean publish(SceneTransaction.Builder transaction){
        long started=ComponentTiming.start();
        try{
            for(var tile:dirty){
                var opacity=ShadowOpacityMips.build(tile.width,tile.height,tile.rgba);
                transaction.upsert(TextureAsset.builder(tile.id,tile.width,tile.height).mipChainRgba8(opacity.levels(),opacity.rgba())
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.LINEAR).build());
                ComponentTiming.count("atlas.uploadBytes",opacity.rgba().length);
            }
            for(var tile:materialDirty){int missing=tile.requiredVariants&~tile.publishedVariants;
                if(missing==0)continue;
                if(tile.spriteName!=null&&!tile.roughnessResolved){
                    var baseTexture=SurfaceRoughness.spriteTexture(tile.spriteName);
                    // Separate namespaces: +1 is the roughness texture and the two-sided material;
                    // +2 is the opaque material, which does not bind a coverage texture.
                    var roughness=SurfaceRoughness.read(Minecraft.getInstance().getResourceManager(),baseTexture,tile.width,tile.height,tile.id+1,tile.pixels.mcvulkanrt$animation());
                    tile.roughness=roughness.factor();tile.pendingRoughness=roughness.texture();
                    if(SurfaceRoughness.ENABLED)tile.incidentAlbedo=representativeAlbedo(tile);
                    if(tile.pendingRoughness!=null)tile.roughnessTextureId=tile.pendingRoughness.id();
                    if(roughness.animation()!=null){
                        tile.roughnessTextureId=tile.id+1;
                        animatedRoughness.add(roughness.animation());
                    }
                    tile.roughnessResolved=true;
                }
                if(tile.pendingRoughness!=null)transaction.upsert(tile.pendingRoughness);
                if((missing&4)!=0){
                    var material=MaterialAsset.builder(tile.opaqueMaterialId()).roughness(tile.roughness)
                            .baseColorRgba8(tile.incidentAlbedo);
                    if(tile.hasRoughnessTexture())material.metallicRoughnessTextureId(tile.roughnessTextureId);
                    transaction.upsert(material.build());
                    ComponentTiming.count("atlas.materialsPublished",1);
                }
                for(int side=0;side<2;side++)if((missing&(1<<side))!=0){
                    var material=MaterialAsset.builder(tile.materialId(side!=0)).baseColorTextureId(tile.id).doubleSided(side!=0)
                        .blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).roughness(tile.roughness)
                        .baseColorRgba8(tile.incidentAlbedo);
                    if(tile.roughnessTextureId>=0)material.metallicRoughnessTextureId(tile.roughnessTextureId);
                    transaction.upsert(material.build());
                    ComponentTiming.count("atlas.materialsPublished",1);
                }
            }
            boolean animatedUpdate=false;
            for(var animation:animatedRoughness){
                var texture=animation.update();
                if(texture!=null){transaction.upsert(texture);animatedUpdate=true;}
            }
            return animatedUpdate||!dirty.isEmpty()||!materialDirty.isEmpty();
        }finally{ComponentTiming.end("atlas.publish",started);}
    }
    private static int representativeAlbedo(Tile tile){
        var image=tile.pixels.mcvulkanrt$image();
        if(image==null||image.isClosed())return 0xffffffff;
        // Reflected radiance needs the sprite's color. A bounded average avoids uploading opaque RGB textures.
        int columns=Math.min(tile.width,16),rows=Math.min(tile.height,16);
        float red=0,green=0,blue=0,weight=0;
        for(int y=0;y<rows;y++)for(int x=0;x<columns;x++){
            int argb=image.getPixel((2*x+1)*tile.width/(2*columns),(2*y+1)*tile.height/(2*rows));
            float alpha=(argb>>>24)/255f;
            weight+=alpha;
            red+=linearChannel(argb>>>16)*alpha;
            green+=linearChannel(argb>>>8)*alpha;
            blue+=linearChannel(argb)*alpha;
        }
        if(weight==0)return 0xffffffff;
        return 0xff000000|Math.round(255*red/weight)|Math.round(255*green/weight)<<8|Math.round(255*blue/weight)<<16;
    }

    private static float linearChannel(int value){
        float srgb=(value&255)/255f;
        return srgb<=.04045f?srgb/12.92f:(float)Math.pow((srgb+.055f)/1.055f,2.4);
    }
    public void accepted(){
        for(var tile:materialDirty){tile.publishedVariants=tile.requiredVariants;tile.pendingRoughness=null;}
        for(var animation:animatedRoughness)animation.accepted();
        dirty.clear();materialDirty.clear();
    }
    public static byte[] rgba(NativeImage image,int width,int height){
        byte[] out=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        SpritePixelWriter.write(image::getPixel,width,height,0,0,1,0,true,out);return out;
    }
    public static final class Tile{
        public final long id;public final float u0,v0,u1,v1;
        private final int width,height;private final SpritePixels pixels;private byte[] rgba;
        private Identifier spriteName;
        private boolean roughnessResolved;
        private float roughness=SurfaceRoughness.UNSPECIFIED;
        private int incidentAlbedo=0xffffffff;
        private long roughnessTextureId=-1;
        private TextureAsset pendingRoughness;
        private long revision=Long.MIN_VALUE;private int requiredVariants,publishedVariants;
        Tile(long id,float u0,float v0,float u1,float v1,int width,int height,SpritePixels pixels){
            this.id=id;this.u0=u0;this.v0=v0;this.u1=u1;this.v1=v1;this.width=width;this.height=height;this.pixels=pixels;}
        public long materialId(boolean doubleSided){return id+(doubleSided?1:0);}
        public long opaqueMaterialId(){return id+2;}
        public boolean hasRoughnessTexture(){return roughnessTextureId>=0;}
        private boolean contains(float u,float v){return u>=u0&&u<=u1&&v>=v0&&v<=v1;}
    }
    public void close(){epoch++;source=null;tiles=List.of();grid=new Tile[0];roughnessTiles.clear();animatedRoughness.clear();meshTiles.clear();meshUsedTiles.clear();featureTiles.clear();selection.clear();residentCutouts.clear();lastSelection=null;dirty.clear();materialDirty.clear();}
}
