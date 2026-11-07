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
import top.ceroxe.rt.renderer.api.*;

/** Borrow every native atlas and its animation clock. Own only selected CPU color tiles. */
public final class AtlasReader implements AutoCloseable {
    private static final AtomicLong NEXT_ID=new AtomicLong(2);
    public record MaterialProfile(float roughness,float metallic,float transmission,float indexOfRefraction) {}
    private final Map<Identifier,Atlas> atlases=new HashMap<>();
    private final ArrayList<Tile> selected=new ArrayList<>();
    private final LinkedHashSet<Tile> dirty=new LinkedHashSet<>();
    private long epoch, selectionEpoch;
    private List<TerrainFrame.Section> previousSections;
    private final IdentityHashMap<Tile,Integer> terrainReferences=new IdentityHashMap<>();
    static final class MeshTiles {
        final Object atlasToken;
        final Tile[] mapping, used;
        MeshTiles(Object token,Tile[] mapping) {
            atlasToken=token;this.mapping=mapping;
            used=new LinkedHashSet<>(Arrays.asList(mapping)).toArray(Tile[]::new);
        }
    }
    public long generation() { return epoch; }
    /** Explicit client regression check; opt-in atlas creation can occur during measured movement. */
    public int validateLookup() {
        int checked=0;
        for(var atlas:atlases.values()) for(var tile:atlas.tiles) {
            for(float x:new float[]{0,.25f,.5f,.75f,1}) for(float y:new float[]{0,.25f,.5f,.75f,1}) {
                float u=tile.u0+(tile.u1-tile.u0)*x,v=tile.v0+(tile.v1-tile.v0)*y;
                var expected=atlas.reference(u,v);
                if(atlas.find(u,v)!=expected) throw new AssertionError("Atlas lookup changed at "+u+","+v+" for "+tile.name);
                checked++;
            }
        }
        return checked;
    }

    public boolean poll(TerrainFrame terrain,FeatureGeometry.Frame features) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.ATLAS)) {
        selected.clear();
        selectionEpoch++;
        prepare(TextureAtlas.LOCATION_BLOCKS);
        // Observe resource replacement even for an atlas whose feature is temporarily invisible.
        for(var location:List.copyOf(atlases.keySet())) prepare(location);
        if (previousSections != terrain.sections()) {
            var delta=terrain.delta();
            if (delta!=null && delta.base()==previousSections) {
                for(var section:delta.removals()) retainTerrain(section,-1);
                for(var section:delta.upserts()) retainTerrain(section,1);
            } else {
                terrainReferences.clear();
                for(var section:terrain.sections()) retainTerrain(section,1);
            }
            previousSections=terrain.sections();
        }
        for(var tile:terrainReferences.keySet()) select(tile);
        for(var part:features.parts()) {
            var location=part.material().texture();
            if(location==null || !(Minecraft.getInstance().getTextureManager().getTexture(location) instanceof TextureAtlas)) continue;
            var atlas=prepare(location); var vertices=part.vertices();
            for(int i=0;i<vertices.indices().length;i+=3) {
                int a=vertices.indices()[i]*2,b=vertices.indices()[i+1]*2,c=vertices.indices()[i+2]*2;
                select(atlas.find((vertices.uv()[a]+vertices.uv()[b]+vertices.uv()[c])/3,
                        (vertices.uv()[a+1]+vertices.uv()[b+1]+vertices.uv()[c+1])/3));
            }
        }
        for(var tile:selected) update(tile);
        return true;

        }
    }

    private void retainTerrain(TerrainFrame.Section section,int change) {
        for(var tile:tiles(section.mesh()).used) {
            int count=terrainReferences.getOrDefault(tile,0)+change;
            if(count<0) throw new IllegalStateException("Unmatched terrain tile removal");
            if(count==0) terrainReferences.remove(tile); else terrainReferences.put(tile,count);
        }
    }

    private Atlas prepare(Identifier location) {
        var nativeAtlas=(TextureAtlas)Minecraft.getInstance().getTextureManager().getTexture(location);
        var previous=atlases.get(location);
        if(previous!=null && previous.source==nativeAtlas.getTexture()) return previous;
        var atlas=new Atlas(nativeAtlas); atlases.put(location,atlas);
        if(Boolean.getBoolean("mcvulkanrt.validateAtlasLookup")) {
            int checked=validateLookup();
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("MC_ATLAS_LOOKUP_EQUIVALENCE_OK: atlas={}, checks={}",location,checked);
        }
        if(previous!=null) {
            // Scene reset retires old IDs atomically; surviving atlases must be republished too.
            epoch++; dirty.clear();
            previousSections=null;terrainReferences.clear();
            for(var retained:atlases.values()) for(var tile:retained.tiles) {
                tile.materialsPublished=false;
                if(tile.rgba!=null) dirty.add(tile);
            }
        }
        return atlas;
    }

    private void update(Tile tile) {
        long revision=tile.image.mcvulkanrt$revision();
        if(tile.rgba!=null && tile.revision==revision) return;
        byte[] rgba=tile.image.mcvulkanrt$rgba(tile.width,tile.height);
        if(!Arrays.equals(rgba,tile.rgba)) { tile.rgba=rgba; dirty.add(tile); }
        tile.revision=revision;
    }

    public static byte[] rgba(NativeImage image,int width,int height) {
        byte[] bytes=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
            int argb=image.getPixel(x,y),offset=(y*width+x)*4;
            bytes[offset]=(byte)(argb>>>16); bytes[offset+1]=(byte)(argb>>>8);
            bytes[offset+2]=(byte)argb; bytes[offset+3]=(byte)(argb>>>24);
        }
        return bytes;
    }

    public boolean contains(Identifier location) { return atlases.containsKey(location); }
    public Tile tile(float u,float v) { return tile(TextureAtlas.LOCATION_BLOCKS,u,v); }
    public Tile tile(Identifier location,float u,float v) {
        var tile=atlases.get(location).find(u,v); select(tile); update(tile); return tile;
    }
    private void select(Tile tile) {
        if(tile.selectionEpoch==selectionEpoch) return;
        tile.selectionEpoch=selectionEpoch;selected.add(tile);
    }
    public Tile[] mapping(TerrainMesh mesh) {
        return tiles(mesh).mapping;
    }
    private MeshTiles tiles(TerrainMesh mesh) {
        var atlas=atlases.get(TextureAtlas.LOCATION_BLOCKS);
        var cached=mesh.atlasTiles;
        if(cached==null||cached.atlasToken!=atlas.token) {
            Tile[] result=new Tile[mesh.vertexCount/4]; ByteBuffer vertices=mesh.vertices();
            for(int q=0;q<result.length;q++) {
                float u=0,v=0;
                for(int i=0;i<4;i++) {int p=(q*4+i)*28;u+=vertices.getFloat(p+16);v+=vertices.getFloat(p+20);}
                result[q]=atlas.find(u*.25f,v*.25f);
            }
            mesh.atlasTiles=cached=new MeshTiles(atlas.token,result);
        }
        return cached;
    }
    public boolean publish(SceneTransaction.Builder transaction) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.ATLAS_PUBLISH)) {
        for(var tile:dirty) {
            transaction.upsert(TextureAsset.builder(tile.id,tile.width,tile.height)
                    .addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).filter(TextureAsset.Filter.NEAREST)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).pixelsRgba8(tile.rgba).build());
            if(!tile.materialsPublished) {
                publishMaterial(transaction,tile,MaterialAsset.BlendMode.OPAQUE);
                publishMaterial(transaction,tile,MaterialAsset.BlendMode.MASKED);
                publishMaterial(transaction,tile,MaterialAsset.BlendMode.TRANSLUCENT);
            }
        }
        return !dirty.isEmpty();

        }
    }
    private static void publishMaterial(SceneTransaction.Builder transaction,Tile tile,MaterialAsset.BlendMode mode) {
        transaction.upsert(material(tile.materialId(mode),tile.id,tile.profile,mode));
    }
    static MaterialAsset material(long id,long texture,MaterialProfile profile,MaterialAsset.BlendMode mode) {
        var builder=MaterialAsset.builder(id).baseColorTextureId(texture).doubleSided(true)
                .shadingModel(MaterialAsset.ShadingModel.PHYSICALLY_BASED)
                .roughness(profile.roughness()).metallic(profile.metallic()).blendMode(mode)
                .transmission(mode==MaterialAsset.BlendMode.OPAQUE?0:profile.transmission()).indexOfRefraction(profile.indexOfRefraction());
        if(mode==MaterialAsset.BlendMode.MASKED) builder.alphaCutoff(.1f);
        if(mode==MaterialAsset.BlendMode.TRANSLUCENT) builder.transmission(Math.max(.5f,profile.transmission()))
                .indexOfRefraction(profile.indexOfRefraction());
        return builder.build();
    }
    public void accepted() {for(var tile:dirty) tile.materialsPublished=true;dirty.clear();}
    public static MaterialProfile profile(String spritePath) {
        String path=Objects.requireNonNull(spritePath).toLowerCase(Locale.ROOT);
        String name=path.substring(path.lastIndexOf('/')+1);
        if(path.startsWith("block/")) {
            if(name.equals("water_still")||name.equals("water_flow")||name.equals("water_overlay"))
                return new MaterialProfile(.035f,0,.96f,1.333f);
            if(name.equals("glass")||name.equals("glass_pane_top")||name.equals("tinted_glass")
                    ||name.matches("[a-z_]+_stained_glass(?:_pane_top)?"))
                return new MaterialProfile(.045f,0,.94f,1.52f);
            if(name.equals("ice")||name.matches("frosted_ice_[0-3]")) return new MaterialProfile(.09f,0,.78f,1.31f);
            // These native blocks are opaque despite containing "ice" in their names.
            if(name.equals("packed_ice")||name.equals("blue_ice")) return new MaterialProfile(.12f,0,0,1.31f);
        }
        if(path.endsWith("_block") && (path.contains("iron") || path.contains("gold")
                || path.contains("copper") || path.contains("netherite")))
            return new MaterialProfile(.28f,.72f,0,1.5f);
        if(path.contains("leaves") || path.contains("fern") || path.contains("grass"))
            return new MaterialProfile(.92f,0,0,1.5f);
        return new MaterialProfile(.84f,0,0,1.5f);
    }
    public static final class Tile {
        public final long id;
        private final long opaqueMaterialId,maskedMaterialId,translucentMaterialId;
        public final float u0,v0,u1,v1;
        public final boolean opaque;
        public final MaterialProfile profile;
        public final Identifier name;
        private final int width,height;
        private final SpritePixels image;
        private byte[] rgba;
        private long revision=Long.MIN_VALUE;
        private long selectionEpoch=Long.MIN_VALUE;
        private boolean materialsPublished;
        private Tile(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {
            id=NEXT_ID.getAndIncrement();
            opaqueMaterialId=NEXT_ID.getAndIncrement();maskedMaterialId=NEXT_ID.getAndIncrement();translucentMaterialId=NEXT_ID.getAndIncrement();
            name=sprite.contents().name();profile=AtlasReader.profile(name.getPath());
            u0=sprite.getU0();v0=sprite.getV0();u1=sprite.getU1();v1=sprite.getV1();
            width=sprite.contents().width();height=sprite.contents().height();
            image=(SpritePixels)(Object)sprite.contents();
            opaque=PixelOpacity.opaque(image.mcvulkanrt$image());
        }
        public long materialId(MaterialAsset.BlendMode mode) {
            return switch(mode) {
                case OPAQUE -> opaqueMaterialId;
                case MASKED -> maskedMaterialId;
                case TRANSLUCENT -> translucentMaterialId;
            };
        }
        private boolean contains(float u,float v) { return u>=u0 && u<=u1 && v>=v0 && v<=v1; }
    }
    private static final class Atlas {
        final Object token=new Object();
        final GpuTexture source;
        final int width,height,gridWidth;
        final List<Tile> tiles;
        final Tile[] grid;
        final SpriteUvIndex candidates;
        Atlas(TextureAtlas atlas) {
            source=atlas.getTexture();width=source.getWidth(0);height=source.getHeight(0);gridWidth=(width+15)/16;
            grid=new Tile[Math.multiplyExact(gridWidth,(height+15)/16)];
            var entries=new ArrayList<Tile>();
            for(var sprite:((TextureAtlasAccessor)atlas).mcvulkanrt$sprites()) {
                var tile=new Tile(sprite);entries.add(tile);int sx=sprite.getX(),sy=sprite.getY();
                for(int y=sy/16;y<=(sy+tile.height-1)/16;y++) for(int x=sx/16;x<=(sx+tile.width-1)/16;x++) {
                    grid[y*gridWidth+x]=tile;
                }
            }
            tiles=List.copyOf(entries);
            float[] bounds=new float[tiles.size()*4];
            for(int i=0;i<tiles.size();i++) {
                var tile=tiles.get(i);int p=i*4;
                bounds[p]=tile.u0;bounds[p+1]=tile.v0;bounds[p+2]=tile.u1;bounds[p+3]=tile.v1;
            }
            candidates=new SpriteUvIndex(width,height,bounds);
        }
        Tile find(float u,float v) {
            int x=Math.clamp((int)(u*width)/16,0,gridWidth-1),y=Math.clamp((int)(v*height)/16,0,(height+15)/16-1);
            var tile=grid[y*gridWidth+x]; if(tile!=null && tile.contains(u,v)) return tile;
            // Closed-bound candidates preserve the full scan's order, including exact cell edges.
            for(int index:candidates.candidates(u,v)) {
                var candidate=tiles.get(index);if(candidate.contains(u,v)) return candidate;
            }
            throw new IllegalStateException("No native sprite covers atlas UV "+u+","+v);
        }
        private Tile reference(float u,float v) {
            int x=Math.clamp((int)(u*width)/16,0,gridWidth-1),y=Math.clamp((int)(v*height)/16,0,(height+15)/16-1);
            var tile=grid[y*gridWidth+x];if(tile!=null&&tile.contains(u,v)) return tile;
            for(var candidate:tiles) if(candidate.contains(u,v)) return candidate;
            throw new IllegalStateException("No native sprite covers atlas UV "+u+","+v);
        }
    }
    @Override public void close() {
        epoch++;atlases.clear();selected.clear();dirty.clear();previousSections=null;terrainReferences.clear();
    }
}
