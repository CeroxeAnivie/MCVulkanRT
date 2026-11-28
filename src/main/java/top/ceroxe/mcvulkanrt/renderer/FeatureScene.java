package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;

/** Stable native caster identities. Share baked meshes; update only exact changed poses. */
final class FeatureScene {
    private static final long MESH_BASE=1L<<48,MATERIAL_BASE=1L<<44;
    private static final boolean AUDIT_REUSE=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private record FallbackKey(FeatureGeometry.Material material,int index){}
    private record Selected(FeatureGeometry.Part part,AffineTransform transform){}
    private static final class Image {
        final Object texture,gpu;final long revision;int width=1,height=1;byte[] rgba;boolean ready;
        Image previousReady;
        Image(Object texture,Object gpu,long revision){this.texture=texture;this.gpu=gpu;this.revision=revision;}
        Image usable(){return ready?this:previousReady;}
    }
    private record Material(long id,Image image){}
    private static final class Geometry {
        final long id,material;final FeatureVertices vertices;long used;int users;
        Geometry(long id,long material,FeatureVertices vertices){this.id=id;this.material=material;this.vertices=vertices;}
    }
    private static final class Entry {
        final Object key;
        Geometry mesh;AffineTransform transform;PrimitiveInstance primitive;long seen;
        Entry(Object key,Geometry mesh){this.key=key;this.mesh=mesh;mesh.users++;}
    }
    private final Map<Object,Entry> entries=new HashMap<>();
    private final List<Entry> primitiveSlots=new ArrayList<>();
    private final Map<Object,AffineTransform> submittedTransforms=new HashMap<>();
    private FramePrimitiveBatch framePrimitives=FramePrimitiveBatch.empty();
    private final IdentityHashMap<FeatureVertices,Map<Long,Geometry>> geometries=new IdentityHashMap<>();
    private final double[] localBounds=new double[6];
    private final double[] transformedBounds=new double[6];
    private final Map<Identifier,Image> images=new HashMap<>();
    private final Map<FeatureGeometry.Material,Material> materials=new HashMap<>();
    private final List<Selected> selected=new ArrayList<>();
    private final List<FeatureGeometry.Part> atlasParts=new ArrayList<>();
    Iterable<FeatureGeometry.Part> atlasParts(){return atlasParts;}
    private AtlasReader atlas;
    private long nextMaterial,nextMesh,epoch,meshesUploaded,transformsUploaded,culled;
    private CameraFrame auditCamera;
    private boolean auditSameCamera;
    private int auditPoseSamples;
    private static volatile int lastParts,lastCasters;
    public static int partCount(){return lastParts;}
    public static int shadowParts(){return lastCasters;}
    boolean poll(FeatureGeometry.Frame frame){return poll(frame,null);}
    boolean poll(FeatureGeometry.Frame frame,CameraFrame camera){return poll(frame,camera,null);}
    boolean poll(FeatureGeometry.Frame frame,CameraFrame camera,AtlasReader atlas){
        this.atlas=atlas;
        if(AUDIT_REUSE){auditSameCamera=camera!=null&&camera.sameView(auditCamera);auditCamera=camera;}
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var frustum=camera==null?null:new CasterFrustum(camera);
        var light=TerrainBridge.environment();
        var sun=new ShadowCasterVolume.Direction(-light.sunDirectionX(),-light.sunDirectionY(),-light.sunDirectionZ(),light.sunIntensity()>0);
        var moon=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.shadowMoon();
        selected.clear();atlasParts.clear();
        if(!frame.complete())return false;
        Set<Identifier> seen=new HashSet<>();
        for(var part:frame.parts()){
            if((part.visibilityMask()&2)==0)continue;
            var transform=part.transform();
            if(part.identity()==null){float[] a=new float[12];transform.elements().get(a);a[3]+=frame.x();a[7]+=frame.y();a[11]+=frame.z();transform=new AffineTransform(a);}
            var box=transformedBounds;
            part.vertices().copyLocalBounds(localBounds);
            FeatureBounds.transform(localBounds,transform,box);
            if(frustum!=null&&!frustum.mayCast(box,sun,moon)){culled++;continue;}
            if(!OffscreenTerrain.mayCast(box[0],box[1],box[2],box[3],box[4],box[5])){culled++;continue;}
            var key=part.material().texture();
            if(atlas!=null&&atlas.contains(key)){
                atlasParts.add(part);selected.add(new Selected(part,transform));continue;
            }
            var image=images.get(key);
            if(seen.add(key)){
                var texture=key==null?null:Minecraft.getInstance().getTextureManager().getTexture(key);
                Object gpu=texture==null?null:texture.getTexture();
                long revision=texture instanceof DynamicTextureRevision dynamic?dynamic.mcvulkanrt$revision():0;
                boolean sameTexture=image!=null&&image.texture==texture&&image.gpu==gpu;
                if(!sameTexture||(image.ready&&image.revision!=revision)){
                    var next=new Image(texture,gpu,revision);
                    if(sameTexture)next.previousReady=image;
                    images.put(key,next);read(key,next);image=next;
                    if(image.ready)image.previousReady=null;
                }
            }
            // A fresh GPU-only texture can miss one or more frames. Defer just its casters.
            if(image.usable()!=null)selected.add(new Selected(part,transform));
            else top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.castersAwaitingAlpha",1);
        }
        // Keep outstanding reads even if the caster leaves the frustum before its fence signals.
        images.entrySet().removeIf(entry->entry.getValue().ready&&!seen.contains(entry.getKey()));
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.selectTextures",started);}
    }
    private void read(Identifier key,Image image){
        if(key==null){image.ready=true;return;}
        if(image.texture instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic){
            var pixels=dynamic.getPixels();if(pixels!=null&&!pixels.isClosed()){image.width=pixels.getWidth();image.height=pixels.getHeight();image.rgba=rgba(pixels);image.ready=true;return;}
        }
        var resource=Minecraft.getInstance().getResourceManager().getResource(key);
        if(resource.isPresent())try(var stream=resource.get().open();var pixels=NativeImage.read(stream)){
            image.width=pixels.getWidth();image.height=pixels.getHeight();image.rgba=rgba(pixels);image.ready=true;return;
        }catch(java.io.IOException failure){throw new IllegalStateException("Native caster texture "+key,failure);}
        var texture=((net.minecraft.client.renderer.texture.AbstractTexture)image.texture).getTexture();
        image.width=texture.getWidth(0);image.height=texture.getHeight(0);int size=Math.multiplyExact(Math.multiplyExact(image.width,image.height),4);
        var buffer=RenderSystem.getDevice().createBuffer(()->"MCVulkanRT caster alpha",GpuBuffer.USAGE_MAP_READ|GpuBuffer.USAGE_COPY_DST,size);
        try{RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(texture,buffer,0,()->{
            try(buffer;var mapped=buffer.map(true,false)){if(images.get(key)!=image)return;image.rgba=new byte[size];mapped.data().duplicate().get(image.rgba);image.ready=true;image.previousReady=null;}
        },0);}catch(RuntimeException failure){buffer.close();throw failure;}
    }
    private static byte[] rgba(NativeImage image){
        int width=image.getWidth(),height=image.getHeight();byte[] bytes=new byte[Math.multiplyExact(Math.multiplyExact(width,height),4)];
        for(int y=0;y<height;y++)for(int x=0;x<width;x++){int c=image.getPixel(x,y),p=(y*width+x)*4;bytes[p]=(byte)(c>>>16);bytes[p+1]=(byte)(c>>>8);bytes[p+2]=(byte)c;bytes[p+3]=(byte)(c>>>24);}return bytes;
    }
    boolean synchronize(SceneTransaction.Builder transaction){
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        boolean changed=false,batchChanged=false;int index=0;epoch++;Set<FeatureGeometry.Material> usedMaterials=new HashSet<>();
        for(var selectedPart:selected){
            var part=selectedPart.part;var source=part.material();usedMaterials.add(source);var cached=images.get(source.texture());
            var image=cached==null?null:cached.usable();
            boolean atlasTexture=atlas!=null&&atlas.contains(source.texture());
            if(!atlasTexture&&(image==null||!image.ready))throw new IllegalStateException("Incomplete caster image");
            var material=materials.get(source);
            if(atlasTexture){
                if(material==null){material=new Material(MATERIAL_BASE+nextMaterial++,null);materials.put(source,material);}
            }else if(material==null||material.image!=image){
                long id=material==null?MATERIAL_BASE+nextMaterial++:material.id;
                var builder=MaterialAsset.builder(id).doubleSided(source.doubleSided()).blendMode(MaterialAsset.BlendMode.MASKED).alphaCutoff(.1f)
                    .roughness(SurfaceRoughness.fallback(source.texture()));
                if(image.rgba!=null){transaction.upsert(TextureAsset.builder(id,image.width,image.height).pixelsRgba8(image.rgba).colorSpace(TextureAsset.ColorSpace.LINEAR).filter(TextureAsset.Filter.NEAREST).build());builder.baseColorTextureId(id);}
                transaction.upsert(builder.build());material=new Material(id,image);materials.put(source,material);changed=true;
            }
            Object key=part.identity()==null?new FallbackKey(source,index++):part.identity();
            var previous=entries.get(key);var vertices=part.vertices();
            Geometry geometry=previous!=null&&previous.mesh.material==material.id&&previous.mesh.vertices==vertices?previous.mesh:null;
            Map<Long,Geometry> variants=null;
            if(geometry==null){variants=geometries.get(vertices);geometry=variants==null?null:variants.get(material.id);}
            if(geometry==null&&previous!=null&&previous.mesh.material==material.id&&vertices.same(previous.mesh.vertices))geometry=previous.mesh;
            if(geometry==null){
                long id=MESH_BASE+nextMesh++;
                if(previous!=null&&previous.mesh.material==material.id
                        &&previous.mesh.users==1&&previous.mesh.used!=epoch){
                    // A real deformation changes this one owner's mesh, not its
                    // identity. Never overwrite a mesh already shared or selected.
                    var oldVariants=geometries.get(previous.mesh.vertices);
                    if(oldVariants!=null)oldVariants.remove(material.id,previous.mesh);
                    id=previous.mesh.id;
                    top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.featureMeshIdentitiesRetained",1);
                }
                geometry=new Geometry(id,material.id,vertices);
                if(variants==null){variants=new HashMap<>();geometries.put(vertices,variants);}
                variants.put(material.id,geometry);
                transaction.upsert(atlasTexture?atlas.feature(vertices,source).asset(geometry.id):vertices.asset(geometry.id,material.id));meshesUploaded++;changed=true;
            }
            geometry.used=epoch;
            var entry=previous;
            if(entry==null){entry=new Entry(key,geometry);entries.put(key,entry);primitiveSlots.add(entry);batchChanged=true;}
            else if(entry.mesh!=geometry){entry.mesh.users--;geometry.users++;entry.mesh=geometry;}
            entry.transform=selectedPart.transform;entry.seen=epoch;
        }
        // The backend keys transient instances by dense slot. Fill holes from
        // the tail so a disappearing caster does not renumber the live suffix.
        int limit=primitiveSlots.size();int relocated=0;
        for(int slot=0;slot<limit;){
            var entry=primitiveSlots.get(slot);
            if(entry.seen==epoch){slot++;continue;}
            entries.remove(entry.key);entry.mesh.users--;batchChanged=true;
            while(--limit>slot){
                var tail=primitiveSlots.get(limit);
                if(tail.seen==epoch){primitiveSlots.set(slot++,tail);relocated++;break;}
                entries.remove(tail.key);tail.mesh.users--;
            }
        }
        if(batchChanged)primitiveSlots.subList(limit,primitiveSlots.size()).clear();
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.casterSlotRelocations",relocated);
        for(var outer=geometries.entrySet().iterator();outer.hasNext();){var entry=outer.next();for(var iterator=entry.getValue().values().iterator();iterator.hasNext();){var mesh=iterator.next();if(mesh.used==epoch)continue;transaction.removeMesh(mesh.id);iterator.remove();changed=true;}if(entry.getValue().isEmpty())outer.remove();}
        for(var iterator=materials.entrySet().iterator();iterator.hasNext();){var entry=iterator.next();if(usedMaterials.contains(entry.getKey()))continue;if(entry.getValue().image!=null){transaction.removeMaterial(entry.getValue().id);if(entry.getValue().image.rgba!=null)transaction.removeTexture(entry.getValue().id);}iterator.remove();changed=true;}
        for(var entry:primitiveSlots){
            var previous=submittedTransforms.getOrDefault(entry.key,entry.transform);
            var primitive=entry.primitive;
            if(primitive==null||primitive.meshAssetId()!=entry.mesh.id
                    ||!primitive.transform().equals(entry.transform)||!primitive.previousTransform().equals(previous)){
                if(AUDIT_REUSE&&top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED){
                    boolean meshChanged=primitive!=null&&primitive.meshAssetId()!=entry.mesh.id;
                    boolean currentChanged=primitive!=null&&!primitive.transform().equals(entry.transform);
                    boolean previousChanged=primitive!=null&&!primitive.previousTransform().equals(previous);
                    var prefix=auditSameCamera?"entity.primitive.sameCamera.":"entity.primitive.movingCamera.";
                    if(primitive==null)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(prefix+"new",1);
                    if(meshChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(prefix+"meshChanged",1);
                    if(currentChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(prefix+"currentTransformChanged",1);
                    if(previousChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(prefix+"previousTransformChanged",1);
                    if(auditSameCamera&&currentChanged&&auditPoseSamples++<8)
                        top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("FEATURE_PRIMITIVE_CHANGE: identity={}, meshChanged={}, currentTransformChanged={}, previousTransformChanged={}",
                                entry.key,meshChanged,currentChanged,previousChanged);
                }
                primitive=PrimitiveInstance.builder(entry.mesh.id).visibilityMask(2)
                        .transform(entry.transform).previousTransform(previous).build();
                entry.primitive=primitive;transformsUploaded++;batchChanged=true;
            }
        }
        if(AUDIT_REUSE&&top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED)
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.batch."+(batchChanged?"changed":"stable"),1);
        if(batchChanged){
            var batch=FramePrimitiveBatch.builder();
            for(var entry:primitiveSlots)batch.add(entry.primitive);
            framePrimitives=batch.build();
        }
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.featureFramePrimitives",framePrimitives.size());
        lastParts=entries.size();lastCasters=lastParts;return changed;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.sceneBuild",started);}
    }
    FramePrimitiveBatch primitives(){return framePrimitives;}
    /** Advance motion provenance only for the exact batch that actually rendered. */
    void submitted(FramePrimitiveBatch batch){
        if(batch!=framePrimitives)throw new IllegalStateException("Submitted feature batch no longer current");
        submittedTransforms.clear();
        for(var entry:primitiveSlots)submittedTransforms.put(entry.key,entry.transform);
    }
    void resetAssets(){var current=List.copyOf(selected);var currentAtlas=List.copyOf(atlasParts);reset();selected.addAll(current);atlasParts.addAll(currentAtlas);}
    void reset(){entries.clear();primitiveSlots.clear();submittedTransforms.clear();framePrimitives=FramePrimitiveBatch.empty();geometries.clear();materials.clear();selected.clear();atlasParts.clear();nextMesh=nextMaterial=epoch=0;lastParts=lastCasters=0;auditCamera=null;auditSameCamera=false;auditPoseSamples=0;}
    void close(){top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("ENTITY_GEOMETRY_WORK: meshesUploaded={}, framePrimitiveRecordsBuilt={}, culled={}",meshesUploaded,transformsUploaded,culled);reset();images.clear();meshesUploaded=transformsUploaded=culled=0;}
}
