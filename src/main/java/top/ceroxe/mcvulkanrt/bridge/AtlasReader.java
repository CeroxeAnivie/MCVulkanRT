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

/** Exact native animation opacity. Minecraft continues to own all RGB raster composition. */
public final class AtlasReader implements AutoCloseable {
    private static final AtomicLong NEXT_ID=new AtomicLong(2);
    private GpuTexture source;
    private long epoch;
    private int width,height,gridWidth;
    private List<Tile> tiles=List.of();
    private Tile[] grid=new Tile[0];
    private final Map<TerrainMesh,Tile[]> meshTiles=new WeakHashMap<>(),meshUsedTiles=new WeakHashMap<>();
    private final Map<FeatureVertices,Map<FeatureGeometry.Material,AtlasFeature>> featureTiles=new WeakHashMap<>();
    private final Set<Tile> selected=new LinkedHashSet<>(),dirty=new LinkedHashSet<>(),materialDirty=new LinkedHashSet<>();
    private final AtlasSelection<Tile> selection=new AtlasSelection<>(selected);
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
                    var tile=new Tile(NEXT_ID.getAndAdd(2),sprite.getU0(),sprite.getV0(),sprite.getU1(),sprite.getV1(),
                        sprite.contents().width(),sprite.contents().height(),(SpritePixels)(Object)sprite.contents());
                    list.add(tile);int x0=Math.round(tile.u0*width),y0=Math.round(tile.v0*height);
                    for(int y=y0/16;y<=(y0+tile.height-1)/16;y++)for(int x=x0/16;x<=(x0+tile.width-1)/16;x++)grid[y*gridWidth+x]=tile;
                }
                tiles=List.copyOf(list);
            }
            if(source.isClosed())return false;
            selection.begin();
            for(var section:terrain.sections())if(section.mesh().cutout&&!selection.mark(section.mesh())){
                var used=meshUsedTiles.computeIfAbsent(section.mesh(),value->new LinkedHashSet<>(Arrays.asList(mapping(value))).toArray(Tile[]::new));
                selection.add(section.mesh(),used);
                for(var tile:used)select(tile,false);
            }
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
    private void select(Tile tile,boolean doubleSided){
        selected.add(tile);int bit=doubleSided?2:1;
        if((tile.requiredVariants&bit)==0){tile.requiredVariants|=bit;materialDirty.add(tile);}
    }
    public AtlasFeature feature(FeatureVertices vertices,FeatureGeometry.Material material){
        return featureTiles.computeIfAbsent(vertices,key->new HashMap<>()).computeIfAbsent(material,key->new AtlasFeature(vertices,key,this));
    }
    public Tile[] mapping(TerrainMesh mesh){return meshTiles.computeIfAbsent(mesh,value->{
        Tile[] result=new Tile[value.vertexCount/4];ByteBuffer v=value.vertices();
        for(int q=0;q<result.length;q++){float u=0,w=0;for(int i=0;i<4;i++){int p=(q*4+i)*28;u+=v.getFloat(p+16);w+=v.getFloat(p+20);}result[q]=find(u*.25f,w*.25f);}
        return result;
    });}
    public Tile tile(Identifier atlas,float u,float v){if(!contains(atlas))throw new IllegalArgumentException("Unknown atlas");return find(u,v);}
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
                for(int side=0;side<2;side++)if((missing&(1<<side))!=0){
                    transaction.upsert(MaterialAsset.builder(tile.materialId(side!=0)).baseColorTextureId(tile.id).doubleSided(side!=0)
                        .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED).blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).build());
                    ComponentTiming.count("atlas.materialsPublished",1);
                }
            }
            return !dirty.isEmpty()||!materialDirty.isEmpty();
        }finally{ComponentTiming.end("atlas.publish",started);}
    }
    public void accepted(){for(var tile:materialDirty)tile.publishedVariants=tile.requiredVariants;dirty.clear();materialDirty.clear();}
    public static byte[] rgba(NativeImage image,int width,int height){
        byte[] out=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        SpritePixelWriter.write(image::getPixel,width,height,0,0,1,0,true,out);return out;
    }
    public static final class Tile{
        public final long id;public final float u0,v0,u1,v1;
        private final int width,height;private final SpritePixels pixels;private byte[] rgba;
        private long revision=Long.MIN_VALUE;private int requiredVariants,publishedVariants;
        Tile(long id,float u0,float v0,float u1,float v1,int width,int height,SpritePixels pixels){
            this.id=id;this.u0=u0;this.v0=v0;this.u1=u1;this.v1=v1;this.width=width;this.height=height;this.pixels=pixels;}
        public long materialId(boolean doubleSided){return id+(doubleSided?1:0);}
        private boolean contains(float u,float v){return u>=u0&&u<=u1&&v>=v0&&v<=v1;}
    }
    public void close(){epoch++;source=null;tiles=List.of();grid=new Tile[0];meshTiles.clear();meshUsedTiles.clear();featureTiles.clear();selection.clear();dirty.clear();materialDirty.clear();}
}
