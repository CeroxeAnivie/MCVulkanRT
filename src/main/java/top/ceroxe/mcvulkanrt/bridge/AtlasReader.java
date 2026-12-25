package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import top.ceroxe.mcvulkanrt.mixin.TextureAtlasAccessor;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;

/** Publishes exact animated opacity and per-sprite material inputs for ray lighting. */
public final class AtlasReader implements AutoCloseable {
    private static final AtomicLong NEXT_ID=new AtomicLong(2);
    private static final int SURFACE_TEXTURE_OFFSET=7;
    private static final int MASKED_VARIANTS=3, OPAQUE_VARIANT=4, TRANSMISSIVE_VARIANT=8, OPAQUE_COLOR_VARIANT=16;
    private static final int SURFACE_TEXTURE=32, EMISSIVE_VARIANT=64, TILE_ID_STRIDE=10;
    private final Set<Tile> pendingSurfaces=new LinkedHashSet<>();
    private final Map<Identifier,AtlasLayout> featureAtlases=new HashMap<>();
    private GpuTexture source;
    private ResourceManager resourceManager;
    private long epoch,contentRevision;
    private int width,height,gridWidth;
    private List<Tile> tiles=List.of();
    private Tile torchTile;
    private final Map<Identifier,Tile> roughnessTiles=new HashMap<>();
    private Tile[] grid=new Tile[0];
    private final Map<TerrainMesh,Tile[]> meshTiles=new WeakHashMap<>(),meshUsedTiles=new WeakHashMap<>();
    private final Map<FeatureVertices,Map<FeatureGeometry.Material,AtlasFeature>> featureTiles=new WeakHashMap<>();
    private final Set<Tile> selected=new LinkedHashSet<>(),dirty=new LinkedHashSet<>(),materialDirty=new LinkedHashSet<>();
    private final List<Tile> animatedRoughness=new ArrayList<>();
    private final AtlasSelection<Tile> selection=new AtlasSelection<>(selected);
    private final Map<TerrainFrame.Location,TerrainMesh> residentCutouts=new HashMap<>();
    private final Map<TerrainFrame.Location,Tile[]> residentSampledTerrain=new HashMap<>();
    private TerrainFrame.SceneDelta lastSelection;
    public long generation(){return epoch;}
    public long contentRevision(){return contentRevision;}
    public boolean hasMaskedTerrain(){return !residentCutouts.isEmpty()||residentTranslucent!=0;}
    public int residentCutoutCount(){return residentCutouts.size();}
    public int residentTranslucentCount(){return residentTranslucent;}
    private int residentTranslucent;
    public boolean contains(Identifier texture){return BlockAtlas.TEXTURE_LOCATION.equals(texture)||featureAtlases.containsKey(texture);}
    public boolean poll(TerrainFrame terrain){return poll(terrain,List.of());}
    public boolean poll(TerrainFrame terrain,Iterable<FeatureGeometry.Part> features){
        long started=ComponentTiming.start();
        try {
            var client=Minecraft.getInstance();
            var atlas=BlockAtlas.get(client);
            var current=atlas.getTexture();
            if(current!=source)prepareAtlases(client);
            if(source.isClosed())return false;
            selection.begin();
            selectTerrain(terrain);
            for(var part:features)if((part.visibilityMask()&2)!=0&&contains(part.material().texture())){
                var feature=feature(part.vertices(),part.material());
                if(!selection.mark(feature)){
                    selection.add(feature,feature.tiles());
                    for(var tile:feature.tiles())selectSurface(tile,part.material());
                }
            }
            selection.end();
            ComponentTiming.count("atlas.selectionAddedSources",selection.added());
            ComponentTiming.count("atlas.selectionRemovedSources",selection.removed());
            ComponentTiming.count("atlas.selectionStableOrderFrames",selection.stableOrder()?1:0);
            ComponentTiming.count("atlas.selectedTiles",selected.size());
        } finally {ComponentTiming.end("atlas.select",started);}
        return sampleSelected();
    }
    // Recheck only the selected inputs. Do not rebuild terrain selection, advance
    // publication, or consume dirty data before a cancelled packet is retired.
    public boolean stillPublished(long revision){
        if(revision!=contentRevision || source==null || source.isClosed()
                || BlockAtlas.get(Minecraft.getInstance()).getTexture()!=source || !sampleSelected()
                || !dirty.isEmpty() || !materialDirty.isEmpty() || !pendingSurfaces.isEmpty())return false;
        for(var tile:animatedRoughness)if(selected.contains(tile)&&!tile.maps.unchanged(LabPbr.tick()))return false;
        return true;
    }
    private boolean sampleSelected(){
        long started=ComponentTiming.start();
        try {
            for(var tile:selected){
                long revision=tile.pixels.mcvulkanrt$revision();
                int variants=tile.requiredVariants;
                boolean rgb=(variants&(TRANSMISSIVE_VARIANT|OPAQUE_COLOR_VARIANT|SURFACE_TEXTURE|EMISSIVE_VARIANT))!=0
                    ||tile.torchFlame&&(variants&MASKED_VARIANTS)!=0;
                if(!rgb&&(variants&MASKED_VARIANTS)==0)continue;
                boolean newRgb=rgb&&!tile.rgbCaptured;
                if(tile.rgba==null||revision!=tile.revision||newRgb){
                    var image=tile.pixels.mcvulkanrt$image();
                    if(image==null||image.isClosed()){
                        if((variants&(MASKED_VARIANTS|TRANSMISSIVE_VARIANT|SURFACE_TEXTURE|EMISSIVE_VARIANT))!=0)return false;
                        continue; // Opaque coverage needs no image; keep the last color or the scalar material.
                    }
                    boolean initial=tile.rgba==null;
                    if(initial){tile.rgba=new byte[Math.multiplyExact(Math.multiplyExact(tile.width,tile.height),4)];Arrays.fill(tile.rgba,(byte)255);}
                    boolean changed=tile.pixels.mcvulkanrt$writeRgba(tile.width,tile.height,rgb,tile.rgba);
                    if(initial||changed||newRgb){dirty.add(tile);tile.invalidateTorchPatches();}
                    tile.rgbCaptured=rgb;
                    if(newRgb&&(variants&OPAQUE_COLOR_VARIANT)!=0)require(tile,OPAQUE_COLOR_VARIANT);
                    tile.revision=revision;
                    ComponentTiming.count("atlas.samples",1);ComponentTiming.count("atlas.sampledPixels",(long)tile.width*tile.height);
                    if(changed)ComponentTiming.count("atlas.contentChanges",1);
                }else ComponentTiming.count("atlas.clockHits",1);
            }
            return true;
        }finally{ComponentTiming.end("atlas.sample",started);}
    }
    public void ensureAtlases(Minecraft client){
        if(BlockAtlas.get(client).getTexture()!=source)prepareAtlases(client);
    }
    public void prepareAtlases(Minecraft client){
        prepareAtlas(BlockAtlas.get(client),client.getResourceManager());
        client.getAtlasManager().forEach((id,atlas)->prepareFeatureAtlas(atlas));
    }
    private void prepareAtlas(net.minecraft.client.renderer.texture.TextureAtlas atlas, ResourceManager resources){
        close();
        source=atlas.getTexture();resourceManager=resources;
        width=source.getWidth(0);height=source.getHeight(0);gridWidth=(width+15)/16;
        grid=new Tile[Math.multiplyExact(gridWidth,(height+15)/16)];
        var list=new ArrayList<Tile>();
        for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()){
            var contents=sprite.contents();
            var tile=new Tile(NEXT_ID.getAndAdd(TILE_ID_STRIDE),sprite.getU0(),sprite.getV0(),sprite.getU1(),sprite.getV1(),
                    contents.width(),contents.height(),(SpritePixels)(Object)contents,contents.name());
            if(tile.torchFlame)torchTile=tile;
            roughnessTiles.put(tile.spriteName,tile);
            list.add(tile);
            int x0=Math.round(tile.u0*width),y0=Math.round(tile.v0*height);
            for(int y=y0/16;y<=(y0+tile.height-1)/16;y++)for(int x=x0/16;x<=(x0+tile.width-1)/16;x++)grid[y*gridWidth+x]=tile;
        }
        tiles=List.copyOf(list);
    }
    /** Called after all atlases have stitched, including ones supplied by Fabric. */
    private void prepareFeatureAtlas(net.minecraft.client.renderer.texture.TextureAtlas atlas){
        if(BlockAtlas.TEXTURE_LOCATION.equals(atlas.location()))return;
        var sprites=((TextureAtlasAccessor)atlas).mcvulkanrt$sprites();
        if(sprites.isEmpty())return;
        LabPbrAtlas.prepare(atlas);
        int w=atlas.getTexture().getWidth(0),h=atlas.getTexture().getHeight(0),stride=(w+15)/16;
        var buckets=new Tile[Math.multiplyExact(stride,(h+15)/16)];
        var spritesByUv=new ArrayList<Tile>(sprites.size());
        for(var sprite:sprites){
            var contents=sprite.contents();
            var tile=new Tile(NEXT_ID.getAndAdd(TILE_ID_STRIDE),sprite.getU0(),sprite.getV0(),sprite.getU1(),sprite.getV1(),
                    contents.width(),contents.height(),(SpritePixels)(Object)contents,contents.name());
            int x0=Math.round(tile.u0*w),y0=Math.round(tile.v0*h);
            for(int y=y0/16;y<=(y0+tile.height-1)/16;y++)for(int x=x0/16;x<=(x0+tile.width-1)/16;x++)buckets[y*stride+x]=tile;
            spritesByUv.add(tile);
        }
        featureAtlases.put(atlas.location(),new AtlasLayout(w,h,stride,buckets,spritesByUv));
    }
    private record AtlasLayout(int width,int height,int stride,Tile[] grid,List<Tile> tiles){
        Tile find(float u,float v){return findTile(width,height,stride,grid,tiles,u,v);}
    }
    void selectTerrain(TerrainFrame terrain){
        var delta=terrain.sceneDelta();
        if(delta!=null&&delta==lastSelection)return;
        boolean incremental=delta!=null&&lastSelection!=null&&delta.owner()==lastSelection.owner()
                &&delta.previousRevision()==lastSelection.revision();
        if(incremental){
            for(var key:delta.removals()){
                var old=residentCutouts.remove(key);if(old!=null)selection.release(meshUsedTiles.get(old));
                var sampled=residentSampledTerrain.remove(key);
                if(sampled!=null){if(key.layer().translucent())residentTranslucent--;selection.release(sampled);}
            }
        }else{
            for(var old:residentCutouts.values())selection.release(meshUsedTiles.get(old));
            residentCutouts.clear();
            for(var old:residentSampledTerrain.values())selection.release(old);
            residentSampledTerrain.clear();residentTranslucent=0;
        }
        for(var section:incremental?delta.upserts():terrain.sections()){
            var mesh=section.mesh();
            if(!mesh.cutout){
                boolean translucent=mesh.layer.translucent();
                if(translucent||mesh.layer==ChunkSectionLayer.SOLID){
                    var location=section.location();
                    var used=meshUsedTiles.computeIfAbsent(mesh,value->uniqueSampledTiles(mapping(value),translucent));
                    // A replacement mesh can use the same sprites but mark different faces as emissive.
                    if(!translucent&&mesh.hasAtlasCenters()&&mesh.hasEmissiveVertices()){
                        var quads=mapping(mesh);
                        for(int quad=0;quad<quads.length;quad++)if(mesh.emissiveVertex(quad*4))
                            require(quads[quad],OPAQUE_COLOR_VARIANT|EMISSIVE_VARIANT);
                    }
                    var old=residentSampledTerrain.put(location,used);
                    if(old==null&&translucent)residentTranslucent++;
                    if(Arrays.equals(old,used)){residentSampledTerrain.put(location,old);continue;}
                    if(old!=null)selection.release(old);
                    selection.retain(used);
                    int variants=translucent?TRANSMISSIVE_VARIANT:OPAQUE_VARIANT|OPAQUE_COLOR_VARIANT;
                    for(var tile:used){
                        if(translucent&&tile.blocksLight)require(tile,OPAQUE_VARIANT|OPAQUE_COLOR_VARIANT);
                        else if(translucent && !tile.authoredOptical() && !tile.torchFlame) selectSurface(tile,mesh.layer);
                        else require(tile,translucent&&tile.torchFlame?1:variants);
                    }
                }else for(var tile:mapping(mesh))if(tile!=null)require(tile,OPAQUE_VARIANT);
                continue;
            }
            var old=residentCutouts.put(section.location(),mesh);if(old==mesh)continue;
            if(old!=null)selection.release(meshUsedTiles.get(old));
            var used=meshUsedTiles.computeIfAbsent(mesh,value->new LinkedHashSet<>(Arrays.asList(mapping(value))).toArray(Tile[]::new));
            selection.retain(used);for(var tile:used){
                if(tile.torchFlame)select(tile,false);
                else if(tile.blocksLight){if(tile.mappedFluid())require(tile,OPAQUE_VARIANT|OPAQUE_COLOR_VARIANT);}
                else selectSurface(tile,mesh.layer);
            }
        }
        lastSelection=delta;
    }
    private static Tile[] uniqueSampledTiles(Tile[] tiles,boolean translucent){
        var unique=new LinkedHashSet<Tile>();
        for(var tile:tiles)if(tile!=null&&(!translucent||!tile.blocksLight||tile.mappedFluid()))unique.add(tile);
        return unique.toArray(Tile[]::new);
    }
    private void select(Tile tile,boolean doubleSided){
        selected.add(tile);require(tile,doubleSided?2:1);
    }
    private void selectSurface(Tile tile,ChunkSectionLayer layer){
        selectSurface(tile,tile.terrainSurface(layer));
    }
    private void selectSurface(Tile tile,FeatureGeometry.Material material){
        if(tile.usesMaskTexture(material)){select(tile,material.doubleSided());return;}
        tile.surfaceMaterial(material);
        require(tile,material.surface().mode()==MaterialAsset.BlendMode.OPAQUE?OPAQUE_COLOR_VARIANT:SURFACE_TEXTURE);
        if(tile.publishedSurfaces<tile.surfaces.size())pendingSurfaces.add(tile);
    }
    private void require(Tile tile,int variants){
        tile.requiredVariants|=variants;
        if((tile.publishedVariants&variants)!=variants)materialDirty.add(tile);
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
    public Tile tile(Identifier atlas,float u,float v){
        if(BlockAtlas.TEXTURE_LOCATION.equals(atlas))return find(u,v);
        var layout=featureAtlases.get(atlas);
        if(layout==null)throw new IllegalArgumentException("Unknown atlas: "+atlas);
        return layout.find(u,v);
    }
    public Tile roughnessTile(Identifier sprite){return roughnessTiles.get(sprite);}
    public Tile torchTile(){return torchTile;}
    public List<TorchFlameEmission.Patch> torchPatches(){return torchTile==null?List.of():torchTile.torchPatches();}
    private Tile find(float u,float v){
        return findTile(width,height,gridWidth,grid,tiles,u,v);
    }
    private static Tile findTile(int width,int height,int gridWidth,Tile[] grid,List<Tile> tiles,float u,float v){
        int x=Math.clamp((int)(u*width)/16,0,gridWidth-1),y=Math.clamp((int)(v*height)/16,0,(height+15)/16-1);
        var tile=grid[y*gridWidth+x];if(tile!=null&&tile.contains(u,v))return tile;
        for(var candidate:tiles)if(candidate.contains(u,v))return candidate;
        throw new IllegalStateException("No native sprite covers UV "+u+","+v);
    }
    public boolean publish(SceneTransaction.Builder transaction){
        long started=ComponentTiming.start();
        try{
            for(var tile:dirty)publishTextures(transaction,tile,tile.requiredVariants);
            var pending=materialDirty.iterator();
            while(pending.hasNext()){
                var tile=pending.next();
                // A section can retire while the atlas waits for its first usable image.
                if(!selected.contains(tile)){
                    if(tile.rgba==null)tile.requiredVariants&=~MASKED_VARIANTS;
                    if(!tile.rgbCaptured)tile.requiredVariants&=~(TRANSMISSIVE_VARIANT|OPAQUE_COLOR_VARIANT|EMISSIVE_VARIANT);
                }
                int available=tile.availableVariants();
                int missing=available&~tile.publishedVariants;
                if(missing==0){pending.remove();continue;}
                if(!dirty.contains(tile)){
                    int textures=(tile.publishedVariants&MASKED_VARIANTS)!=0?missing&~MASKED_VARIANTS:missing;
                    publishTextures(transaction,tile,textures);
                }
                if(tile.spriteName!=null&&!tile.roughnessResolved){
                    var baseTexture=SurfaceRoughness.spriteTexture(tile.spriteName);
                    // Each atlas tile reserves adjacent IDs for material variants.
                    var roughness=resourceManager==null?SurfaceRoughness.defaults(baseTexture)
                        :SurfaceRoughness.read(resourceManager,baseTexture,tile.width,tile.height,tile.id+1,tile.pixels.mcvulkanrt$animation(),tile.pixels);
                    tile.roughness=roughness.factor();tile.metallic=roughness.metal();tile.maps=roughness;
                    tile.incidentAlbedo=representativeAlbedo(tile);
                    if(roughness.animated())animatedRoughness.add(tile);
                    tile.roughnessResolved=true;
                }
                if(tile.maps!=null&&!tile.maps.animated())tile.maps.publish(transaction);
                if((missing&EMISSIVE_VARIANT)!=0){
                    var luminous=MaterialAsset.builder(tile.emissiveMaterialId()).baseColorRgba8(0xff000000)
                            .emissive(new Rgb(1,1,1)).emissiveTextureId(tile.opaqueColorTextureId());
                    if(tile.maps!=null)tile.maps.apply(luminous);
                    transaction.upsert(luminous.build());
                }
                if((missing&(OPAQUE_VARIANT|OPAQUE_COLOR_VARIANT))!=0){
                    boolean textured=(available&OPAQUE_COLOR_VARIANT)!=0;
                    var material=MaterialAsset.builder(tile.opaqueMaterialId()).roughness(tile.roughness).metallic(tile.metallic)
                            .baseColorRgba8(textured?0xffffffff:tile.incidentAlbedo);
                    if(textured){
                        material.baseColorTextureId(tile.opaqueColorTextureId());
                        // Face baking can classify the cropped flame and handle as entirely opaque.
                        if(tile.torchFlame)applyTorchEmission(material,tile);
                    }
                    if(tile.maps!=null)tile.maps.apply(material);
                    transaction.upsert(material.build());
                    ComponentTiming.count("atlas.materialsPublished",1);
                }
                if((missing&TRANSMISSIVE_VARIANT)!=0){
                    float ior=TerrainOptics.indexOfRefraction(tile.spriteName);
                    var material=MaterialAsset.builder(tile.transmissiveMaterialId())
                        .transmission(1f).indexOfRefraction(ior)
                        .roughness(tile.roughness).doubleSided(true).baseColorTextureId(tile.transmissionTextureId());
                    // Stained glass is a full interface on its submitted faces. Blending by the
                    // raster alpha admits unfiltered light and projects the painted borders onto receivers.
                    if (tile.stainedGlass) {
                        material.blendMode(MaterialAsset.BlendMode.MASKED)
                                .alphaTestSource(MaterialAsset.AlphaTestSource.COLOR_TEXTURE);
                    } else {
                        PipelineSurface.of(ChunkSectionLayer.TRANSLUCENT.pipeline()).apply(material);
                    }
                    if(tile.maps!=null)tile.maps.apply(material);
                    transaction.upsert(material.build());
                    if(tile.stainedGlass){var pane=MaterialAsset.builder(tile.paneFilterId())
                            .transmission(1).indexOfRefraction(ior).roughness(tile.roughness).doubleSided(true)
                            .baseColorTextureId(tile.paneFilterId()).blendMode(MaterialAsset.BlendMode.MASKED)
                            .alphaTestSource(MaterialAsset.AlphaTestSource.COLOR_TEXTURE);
                        if(tile.maps!=null)tile.maps.apply(pane);
                        transaction.upsert(pane.build());}
                    ComponentTiming.count("atlas.transmissiveMaterialsPublished",tile.stainedGlass?2:1);
                }
                for(int side=0;side<2;side++)if((missing&(1<<side))!=0){
                    var material=MaterialAsset.builder(tile.materialId(side!=0)).baseColorTextureId(tile.id).doubleSided(side!=0)
                        .blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(tile.torchFlame?TorchFlameEmission.ALPHA_CUTOFF:.1f).roughness(tile.roughness).metallic(tile.metallic)
                        .baseColorRgba8(tile.torchFlame?0xffffffff:tile.incidentAlbedo);
                    if(tile.torchFlame)applyTorchEmission(material,tile);
                    if(tile.maps!=null)tile.maps.apply(material);
                    transaction.upsert(material.build());
                    ComponentTiming.count("atlas.materialsPublished",1);
                }
            }
            boolean surfaceUpdate=false;
            for(var tile:pendingSurfaces){
                if(!tile.rgbCaptured || !selected.contains(tile))continue;
                int index=0;
                for(var entry:tile.surfaces.entrySet()){
                    if(index++<tile.publishedSurfaces)continue;
                    var key=entry.getKey();
                    var builder=key.surface().apply(MaterialAsset.builder(entry.getValue())).doubleSided(key.doubleSided())
                            .roughness(tile.roughness).metallic(tile.metallic).baseColorTextureId(key.surface().mode()==MaterialAsset.BlendMode.OPAQUE
                                    ?tile.opaqueColorTextureId():tile.id+SURFACE_TEXTURE_OFFSET);
                    if(tile.maps!=null)tile.maps.apply(builder);
                    transaction.upsert(builder.build());
                }
                surfaceUpdate=true;
            }
            boolean animatedUpdate=false;
            for(var tile:animatedRoughness){
                if(!selected.contains(tile)&&!materialDirty.contains(tile))continue;
                tile.maps.update(LabPbr.tick());
                animatedUpdate|=tile.maps.publish(transaction);
            }
            return surfaceUpdate||animatedUpdate||!dirty.isEmpty()||!materialDirty.isEmpty();
        }finally{ComponentTiming.end("atlas.publish",started);}
    }

    private static void applyTorchEmission(MaterialAsset.Builder material,Tile tile){
        material.emissive(TorchFlameEmission.DEFAULT_RADIANCE).emissiveTextureId(tile.emissionTextureId());
    }

    private static void publishTextures(SceneTransaction.Builder transaction,Tile tile,int variants){
        if(tile.rgbCaptured&&(variants&SURFACE_TEXTURE)!=0){
            transaction.upsert(TextureAsset.builder(tile.id+SURFACE_TEXTURE_OFFSET,tile.width,tile.height).pixelsRgba8(tile.rgba)
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).build());
        }
        if(tile.torchFlame&&tile.rgbCaptured&&(variants&(MASKED_VARIANTS|OPAQUE_COLOR_VARIANT))!=0){
            transaction.upsert(TorchFlameEmission.build(tile.emissionTextureId(),tile.width,tile.height,tile.rgba));
            ComponentTiming.count("atlas.uploadBytes",tile.rgba.length);
        }
        if((variants&MASKED_VARIANTS)!=0){
            if(tile.torchFlame){
                // Its tiny cutout needs the actual RGB. Single-mip masks use exact shadow taps.
                transaction.upsert(TextureAsset.builder(tile.id,tile.width,tile.height).pixelsRgba8(tile.rgba)
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).build());
                ComponentTiming.count("atlas.uploadBytes",tile.rgba.length);
            }else{
                var opacity=ShadowOpacityMips.build(tile.width,tile.height,tile.rgba);
                transaction.upsert(TextureAsset.builder(tile.id,tile.width,tile.height).mipChainRgba8(opacity.levels(),opacity.rgba())
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.LINEAR).build());
                ComponentTiming.count("atlas.uploadBytes",opacity.rgba().length);
            }
        }
        if(tile.rgbCaptured&&(variants&TRANSMISSIVE_VARIANT)!=0){
            // Keep the RGB stain, including pack replacements, in a separate texture from raster alpha.
            byte[] transmission=tile.stainedGlass?TerrainOptics.stainedFacePixels(tile.rgba,false)
                    :tile.glass?TerrainOptics.clearGlassTransmissionPixels(tile.rgba):tile.rgba;
            transaction.upsert(TextureAsset.builder(tile.transmissionTextureId(),tile.width,tile.height).pixelsRgba8(transmission)
                .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.SRGB).build());
            ComponentTiming.count("atlas.uploadBytes",transmission.length);
            if(tile.stainedGlass){
                var pane=TerrainOptics.stainedFacePixels(tile.rgba,true);
                transaction.upsert(TextureAsset.builder(tile.paneFilterId(),tile.width,tile.height).pixelsRgba8(pane)
                        .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST).colorSpace(TextureAsset.ColorSpace.SRGB).build());
                ComponentTiming.count("atlas.uploadBytes",pane.length);
            }
        }
        if(tile.rgbCaptured&&(variants&OPAQUE_COLOR_VARIANT)!=0){
            byte[] opaque=PipelineSurface.opaquePixels(tile.rgba);
            // Opaque ray terminals sample at sub-texel positions. Filter the
            // per-sprite color without changing exact alpha tests on cutouts.
            transaction.upsert(TextureAsset.builder(tile.opaqueColorTextureId(),tile.width,tile.height).pixelsRgba8(opaque)
                .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.LINEAR).colorSpace(TextureAsset.ColorSpace.SRGB).build());
            ComponentTiming.count("atlas.uploadBytes",opaque.length);
        }
    }
    private static int representativeAlbedo(Tile tile){
        var image=tile.pixels==null?null:tile.pixels.mcvulkanrt$image();
        if(image==null||image.isClosed())return 0xffffffff;
        // Scalar fallback for untextured receivers and alpha-only cutout materials.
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
        if(!dirty.isEmpty()||!materialDirty.isEmpty()||!pendingSurfaces.isEmpty())contentRevision++;
        else for(var tile:animatedRoughness)if(selected.contains(tile)&&!tile.maps.unchanged(LabPbr.tick())){contentRevision++;break;}
        for(var tile:pendingSurfaces){
            if(tile.rgbCaptured && selected.contains(tile))tile.publishedSurfaces=tile.surfaces.size();
        }
        pendingSurfaces.clear();
        for(var tile:materialDirty){tile.publishedVariants=tile.availableVariants();if(tile.maps!=null)tile.maps.accepted();}
        for(var tile:animatedRoughness)tile.maps.accepted();
        dirty.clear();materialDirty.clear();
    }
    public static final class Tile{
        public final long id;public final float u0,v0,u1,v1;
        private final int width,height;private final SpritePixels pixels;private byte[] rgba;
        double coverageAlpha(double u,double v){
            if(rgba==null)return 1;
            int x=Math.clamp((int)Math.floor((u-u0)*width/(u1-u0)),0,width-1);
            int y=Math.clamp((int)Math.floor((v-v0)*height/(v1-v0)),0,height-1);
            return (rgba[(y*width+x)*4+3]&255)/255.;
        }
        private final Identifier spriteName;
        private final boolean glass,stainedGlass,blocksLight,torchFlame;
        private Map<FeatureGeometry.Material,Long> surfaces;
        private long cutoutSurfaceId=-1, translucentSurfaceId=-1;
        private int publishedSurfaces;
        private List<TorchFlameEmission.Patch> torchPatches=List.of();
        private boolean torchPatchesDirty;
        private boolean rgbCaptured;
        private boolean roughnessResolved;
        private float roughness=SurfaceRoughness.UNSPECIFIED,metallic;
        private int incidentAlbedo=0xffffffff;
        private SurfaceRoughness.Sample maps;
        private long revision=Long.MIN_VALUE;private int requiredVariants,publishedVariants;
        Tile(long id,float u0,float v0,float u1,float v1,int width,int height,SpritePixels pixels,Identifier spriteName){
            this.id=id;this.u0=u0;this.v0=v0;this.u1=u1;this.v1=v1;this.width=width;this.height=height;this.pixels=pixels;
            this.spriteName=spriteName;glass=TerrainOptics.isGlassSprite(spriteName);
            stainedGlass=TerrainOptics.isStainedGlassSprite(spriteName);
            blocksLight=TerrainOptics.isOpaqueFluidSprite(spriteName);
            torchFlame=TorchFlameEmission.matches(spriteName);
        }
        public long terrainMaterial(boolean cutout,boolean translucent){
            if(!cutout&&!translucent)return opaqueMaterialId();
            // Resource-pack alpha can put a torch face in the translucent terrain layer.
            // Its ray material is still masked emission, not a refractive volume.
            if(torchFlame)return id;
            if(blocksLight)return mappedFluid()?opaqueMaterialId():1;
            if(translucent && authoredOptical())return transmissiveMaterialId();
            if(translucent){
                if(translucentSurfaceId<0)translucentSurfaceId=surfaceMaterial(terrainSurface(ChunkSectionLayer.TRANSLUCENT));
                return translucentSurfaceId;
            }
            if(cutoutSurfaceId<0)cutoutSurfaceId=surfaceMaterial(terrainSurface(ChunkSectionLayer.CUTOUT));
            return cutoutSurfaceId;
        }
        private boolean mappedFluid(){return blocksLight&&LabPbrAtlas.contains(pixels);}
        private boolean authoredOptical(){return glass || spriteName!=null && spriteName.getNamespace().equals("minecraft")
                && TerrainOptics.indexOfRefraction(spriteName)==TerrainOptics.ICE_IOR;}
        private FeatureGeometry.Material terrainSurface(ChunkSectionLayer layer){
            var pipeline=layer.pipeline();
            return new FeatureGeometry.Material(BlockAtlas.TEXTURE_LOCATION,!pipeline.isCull(),PipelineSurface.of(pipeline));
        }
        private boolean usesMaskTexture(FeatureGeometry.Material material){
            var surface=material.surface();
            return surface.mode()==MaterialAsset.BlendMode.MASKED && surface.cutoff()==.1f
                    && surface.testSource()!=MaterialAsset.AlphaTestSource.COLOR_TEXTURE;
        }
        long surfaceMaterial(FeatureGeometry.Material material){
            if(usesMaskTexture(material))return materialId(material.doubleSided());
            if(surfaces==null)surfaces=new LinkedHashMap<>();
            return surfaces.computeIfAbsent(material,unused->NEXT_ID.getAndIncrement());
        }
        public long materialId(boolean doubleSided){return id+(doubleSided?1:0);}
        public long opaqueMaterialId(){return id+2;}
        public long transmissiveMaterialId(){return id+3;}
        public boolean fullGlassFace(){return glass&&!blocksLight;}
        private long paneFilterId(){return id+8;}
        /** Vanilla panes reuse the block sprite. Identify their broad faces by the actual emitted plane. */
        public long translucentShadowMaterial(ByteBuffer vertices,int quad){
            if(stainedGlass){
                int base=quad*4*28;
                for(int axis=0;axis<=2;axis+=2){
                    int offset=base+axis*4;
                    float plane=vertices.getFloat(offset), fraction=plane-(float)Math.floor(plane);
                    if((fraction==7f/16 || fraction==9f/16) && vertices.getFloat(offset+28)==plane
                            && vertices.getFloat(offset+56)==plane && vertices.getFloat(offset+84)==plane)return paneFilterId();
                }
            }
            return terrainMaterial(false,true);
        }
        private long transmissionTextureId(){return id+4;}
        private long opaqueColorTextureId(){return id+5;}
        private long emissionTextureId(){return id+6;}
        public long emissiveMaterialId(){return id+9;}
        private int availableVariants(){return rgbCaptured?requiredVariants:requiredVariants&~(OPAQUE_COLOR_VARIANT|SURFACE_TEXTURE|EMISSIVE_VARIANT);}
        public Identifier spriteName(){return spriteName;}
        public boolean hasMaterialTexture(){return maps!=null&&maps.mapped();}
        private boolean contains(float u,float v){return u>=u0&&u<=u1&&v>=v0&&v<=v1;}
        void invalidateTorchPatches(){if(torchFlame)torchPatchesDirty=true;}
        private List<TorchFlameEmission.Patch> torchPatches(){
            if(torchPatchesDirty){
                var next=rgbCaptured&&rgba!=null?TorchFlameEmission.patches(width,height,rgba):List.<TorchFlameEmission.Patch>of();
                if(!next.equals(torchPatches))torchPatches=next;
                torchPatchesDirty=false;
            }
            return torchPatches;
        }
    }
    public void close(){epoch++;source=null;resourceManager=null;tiles=List.of();torchTile=null;grid=new Tile[0];roughnessTiles.clear();animatedRoughness.clear();meshTiles.clear();meshUsedTiles.clear();featureTiles.clear();featureAtlases.clear();selection.clear();residentCutouts.clear();residentSampledTerrain.clear();residentTranslucent=0;lastSelection=null;dirty.clear();materialDirty.clear();pendingSurfaces.clear();}
}
