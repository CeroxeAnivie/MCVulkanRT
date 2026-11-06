package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;

/** Stable IDs, per-frame removal and copied CPU data. Never retain native feature buffers. */
final class FeatureScene {
    private final long meshBase,materialBase;
    FeatureScene() {this(1L<<48,1L<<44);}
    FeatureScene(long meshBase,long materialBase) {this.meshBase=meshBase;this.materialBase=materialBase;}
    private final ArrayList<Entry> entries = new ArrayList<>();
    private final Map<FeatureGeometry.Material, Material> materials = new HashMap<>();
    private final HashSet<FeatureGeometry.Material> usedMaterials = new HashSet<>();
    private int nextMaterial;
    private record Material(long id, boolean textured, Object texture, long revision) {}
    private record Image(byte[] rgba, int width, int height) {}
    private record Entry(FeatureGeometry.Part part, int x, int y, int z, long material, AffineTransform transform) {}
    int count() { return entries.size(); }
    boolean synchronize(FeatureGeometry.Frame frame, SceneTransaction.Builder transaction, AtlasReader atlas,
            java.util.List<NativeLightingPublication.Instance> attributes) {
        try(var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.FEATURE_SYNC)) {
        if (!frame.complete()) throw new IllegalStateException("Incomplete world feature capture");
        boolean changed = false;
        usedMaterials.clear();
        int i=0;
        for (var part : frame.parts()) {
            Entry old = i < entries.size() ? entries.get(i) : null;
            long id=meshBase+i;
            long material;
            var source=part.material();
            int roles=roles(part);
            if (old==null || roles(old.part)!=roles)
                attributes.add(new NativeLightingPublication.Instance(id,roles,1,0,1,1,0,0));
            if (atlas.contains(source.texture())) material=1;
            else {
                boolean firstUse=usedMaterials.add(source);
                Material retained=materials.get(source);
                Object nativeTexture=source.texture()==null ? null : Minecraft.getInstance().getTextureManager().getTexture(source.texture());
                long textureRevision=nativeTexture instanceof DynamicTextureRevision dynamic ? dynamic.mcvulkanrt$revision() : 0;
                if(retained==null) {
                    Image image=read(source,nativeTexture);
                    retained=new Material(materialBase+nextMaterial++,image.rgba!=null,nativeTexture,textureRevision); materials.put(source,retained);
                    var builder=MaterialAsset.builder(retained.id).doubleSided(source.doubleSided())
                            .blendMode(source.blended()?MaterialAsset.BlendMode.TRANSLUCENT:MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f);
                    if (image.rgba != null) {
                        transaction.upsert(TextureAsset.builder(retained.id,image.width,image.height)
                                .pixelsRgba8(image.rgba).colorSpace(TextureAsset.ColorSpace.SRGB)
                                .filter(TextureAsset.Filter.NEAREST).build());
                        builder.baseColorTextureId(retained.id);
                    }
                    transaction.upsert(builder.build()); changed=true;
                } else if(firstUse && (retained.texture!=nativeTexture || retained.revision!=textureRevision)) {
                    Image image=read(source,nativeTexture);
                    if(image.rgba!=null) {
                        transaction.upsert(TextureAsset.builder(retained.id,image.width,image.height).pixelsRgba8(image.rgba)
                                .colorSpace(TextureAsset.ColorSpace.SRGB).filter(TextureAsset.Filter.NEAREST).build());
                        if(!retained.textured) transaction.upsert(MaterialAsset.builder(retained.id).baseColorTextureId(retained.id)
                                .doubleSided(source.doubleSided()).blendMode(source.blended()?MaterialAsset.BlendMode.TRANSLUCENT:MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f).build());
                        retained=new Material(retained.id,true,nativeTexture,textureRevision); materials.put(source,retained); changed=true;
                    }
                }
                material=retained.id;
            }
            if (old==null || old.material!=material || !old.part.material().equals(source)
                    || !part.vertices().same(old.part.vertices())) {
                MeshAsset asset;
                if (atlas.contains(source.texture())) {
                    var v=part.vertices(); float[] uv=v.uv().clone();
                    long[] ids=new long[v.indices().length/3];
                    for (int t=0;t<ids.length;t++) {
                        int a=v.indices()[t*3],b=v.indices()[t*3+1],c=v.indices()[t*3+2];
                        var tile=atlas.tile(source.texture(),(v.uv()[a*2]+v.uv()[b*2]+v.uv()[c*2])/3,
                                (v.uv()[a*2+1]+v.uv()[b*2+1]+v.uv()[c*2+1])/3);
                        ids[t]=tile.materialId(source.blended()?MaterialAsset.BlendMode.TRANSLUCENT:tile.opaque
                                ? MaterialAsset.BlendMode.OPAQUE : MaterialAsset.BlendMode.MASKED);
                        for (int corner=0;corner<3;corner++) {
                            int index=v.indices()[t*3+corner];
                            uv[index*2]=(v.uv()[index*2]-tile.u0)/(tile.u1-tile.u0);
                            uv[index*2+1]=(v.uv()[index*2+1]-tile.v0)/(tile.v1-tile.v0);
                        }
                    }
                    asset=MeshAsset.builder(id,v.positions(),v.indices(),ids).normals(v.normals())
                            .textureCoordinates(uv).lightmapCoordinates(v.light()).vertexColorsRgba8(v.colors()).build();
                } else asset=part.vertices().asset(id,material);
                transaction.upsert(asset); changed=true;
            }
            var local=part.transform();
            boolean moved=old==null;
            for(int e=0;e<12&&!moved;e++) {
                float value=local.element(e)+(e==3?frame.x():e==7?frame.y():e==11?frame.z():0);
                moved=Float.compare(old.transform.element(e),value)!=0;
            }
            AffineTransform transform;
            if(moved) {
                var world=new float[12];
                for(int e=0;e<12;e++)world[e]=local.element(e)+(e==3?frame.x():e==7?frame.y():e==11?frame.z():0);
                transform=new AffineTransform(world);
                transaction.upsert(SceneInstance.builder(id,id)
                        .transform(transform).build());
                changed=true;
            } else transform=old.transform;
            Entry entry=new Entry(part,frame.x(),frame.y(),frame.z(),material,transform);
            if (i<entries.size()) entries.set(i,entry); else entries.add(entry);
            i++;
        }
        while(entries.size()>i) {
            int last=entries.size()-1; long id=meshBase+last;
            entries.remove(last); transaction.removeInstance(id).removeMesh(id); changed=true;
        }
        // The scene owns textures only while a live feature refers to them. API transactions
        // retire the corresponding GPU assets after in-flight work has released its references.
        for (var iterator=materials.entrySet().iterator();iterator.hasNext();) {
            var entry=iterator.next();
            if (usedMaterials.contains(entry.getKey())) continue;
            transaction.removeMaterial(entry.getValue().id);
            if (entry.getValue().textured) transaction.removeTexture(entry.getValue().id);
            iterator.remove(); changed=true;
        }
        return changed;

        }
    }
    private static int roles(FeatureGeometry.Part part) {
        // Raster-culled models remain secondary contributors. Blended surfaces stay MC-owned.
        boolean receiver=(part.visibilityMask()&1)!=0 && !part.material().blended();
        return (receiver?1:0)|2|4|(part.material().doubleSided()?16:0);
    }
    private static Image read(FeatureGeometry.Material source,Object nativeTexture) {
        if(source.texture()==null) return new Image(null,1,1);
        if(nativeTexture instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic) {
            var image=dynamic.getPixels();
            if(image!=null && !image.isClosed()) return new Image(AtlasReader.rgba(image,image.getWidth(),image.getHeight()),image.getWidth(),image.getHeight());
        }
        var resource=Minecraft.getInstance().getResourceManager().getResource(source.texture());
        if(resource.isPresent()) try(var stream=resource.get().open();var image=NativeImage.read(stream)) {
            return new Image(AtlasReader.rgba(image,image.getWidth(),image.getHeight()),image.getWidth(),image.getHeight());
        } catch(java.io.IOException failure) {
            throw new IllegalStateException("Feature texture decode failed: "+source.texture(),failure);
        }
        top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.warn("Feature texture has no CPU resource; using white RT albedo: {}",source.texture());
        return new Image(null,1,1);
    }
    void reset() { entries.clear(); materials.clear(); usedMaterials.clear(); nextMaterial=0; }
}
