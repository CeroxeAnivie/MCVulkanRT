package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.*;

/** Current caster selection and motion provenance; mesh residency has its own bounded lifetime. */
final class FeatureScene {
    private static final long MATERIAL_BASE=1L<<44;
    private static final int SHADOW_MASK=2;
    private static final int MAX_PARKED_SLOTS=256;
    private static final int PARKED_SLOT_FRAMES=12;
    private static final boolean AUDIT_REUSE=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private record FallbackKey(FeatureGeometry.Material material,int index){}
    private static final class Image {
        final Object texture,gpu;final long revision;int width=1,height=1;byte[] rgba;boolean ready;
        Image previousReady;
        Image(Object texture,Object gpu,long revision){this.texture=texture;this.gpu=gpu;this.revision=revision;}
        Image usable(){return ready?this:previousReady;}
    }
    private static final class Material {
        final long id;
        Image image;
        SurfaceRoughness.Sample maps;
        long resolvedEpoch,imageBytes;
        boolean usesAtlas;
        Material(long id){this.id=id;}
    }
    private static final class Entry {
        final Object key;
        ResidentFeatureGeometry.Mesh mesh;
        AffineTransform transform, submittedTransform;
        PrimitiveInstance primitive;
        long seen;
        Entry(Object key){this.key=key;}
    }
    private final Map<Object,Entry> entries=new HashMap<>();
    private final List<Entry> primitiveSlots=new ArrayList<>();
    private final LinkedHashSet<Entry> parkedSlots=new LinkedHashSet<>();
    private final List<Entry> submittedSlots=new ArrayList<>();
    private final ArrayList<PrimitiveInstance> batchRows=new ArrayList<>();
    private FramePrimitiveBatch framePrimitives=FramePrimitiveBatch.empty();
    private final ResidentFeatureGeometry residents;
    private final int parkedSlotLimit;
    private final double[] localBounds=new double[6];
    private final double[] transformedBounds=new double[6];
    private final Map<Identifier,Image> images=new HashMap<>();
    private final Map<FeatureGeometry.Material,Material> materials=new HashMap<>();
    private final List<FeatureGeometry.Part> selected=new ArrayList<>();
    private final List<AffineTransform> selectedPoses=new ArrayList<>();
    private FeatureGeometry.Frame selectionFrame;
    private final Map<Identifier,Image> sampledImages=new HashMap<>();
    private long materialRevision;
    private final List<FeatureGeometry.Part> atlasParts=new ArrayList<>();
    Iterable<FeatureGeometry.Part> atlasParts(){return atlasParts;}
    private AtlasReader atlas;
    private long nextMaterial,epoch,transformsUploaded,culled;
    private CameraFrame auditCamera;
    private boolean auditSameCamera;
    private int auditPoseSamples;
    private int auditMeshSamples;
    private static volatile int lastParts,lastCasters;
    FeatureScene(){this(ResidentFeatureGeometry.Limits.configured(),MAX_PARKED_SLOTS);}
    FeatureScene(ResidentFeatureGeometry.Limits limits,int parkedSlotLimit){
        residents=new ResidentFeatureGeometry(limits);
        this.parkedSlotLimit=parkedSlotLimit;
    }
    int residentMeshCount(){return residents.size();}
    long residentBytes(){return residents.bytes();}
    public static int partCount(){return lastParts;}
    public static int shadowParts(){return lastCasters;}
    boolean poll(FeatureGeometry.Frame frame){return poll(frame,null);}
    boolean poll(FeatureGeometry.Frame frame,CameraFrame camera){return poll(frame,camera,null);}
    boolean poll(FeatureGeometry.Frame frame,CameraFrame camera,AtlasReader atlas){
        return poll(frame,camera,atlas,null);
    }
    boolean poll(FeatureGeometry.Frame frame,CameraFrame camera,AtlasReader atlas,TerrainFrame terrain){
        this.atlas=atlas;
        if(AUDIT_REUSE){auditSameCamera=camera!=null&&camera.sameView(auditCamera);auditCamera=camera;}
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var frustum=camera==null?null:new CasterFrustum(camera);
        var light=TerrainBridge.environment();
        var sun=new ShadowCasterVolume.Direction(-light.sunDirectionX(),-light.sunDirectionY(),-light.sunDirectionZ(),light.sunIntensity()>0);
        var moon=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.shadowMoon();
        selected.clear();selectedPoses.clear();atlasParts.clear();
        selectionFrame=frame;sampledImages.clear();
        if(!frame.complete())return false;
        Set<Identifier> seen=new HashSet<>();
        int sealedCasters=0;
        AffineTransform sectionOrigin=null;
        for(var part:frame.parts()){
            if((part.visibilityMask()&SHADOW_MASK)==0)continue;
            var transform=part.transform();
            if(part.identity()==null&&transform==AffineTransform.identity()){
                if(sectionOrigin==null)sectionOrigin=new AffineTransform(1,0,0,frame.x(),0,1,0,frame.y(),0,0,1,frame.z());
                transform=sectionOrigin;
            }else if(part.identity()==null){
                transform=new AffineTransform(
                        transform.element(0),transform.element(1),transform.element(2),(float)(transform.element(3)+frame.x()),
                        transform.element(4),transform.element(5),transform.element(6),(float)(transform.element(7)+frame.y()),
                        transform.element(8),transform.element(9),transform.element(10),(float)(transform.element(11)+frame.z()));
            }
            var box=transformedBounds;
            part.vertices().copyLocalBounds(localBounds);
            FeatureBounds.transform(localBounds,transform,box);
            if(frustum!=null&&!frustum.mayCast(box,sun,moon)){culled++;continue;}
            // Anonymous parts share positional identities. Keep their ordering and motion history intact.
            if(part.identity()!=null && OffscreenTerrain.hidesCaster(terrain,camera,box)){culled++;sealedCasters++;continue;}
            if(!OffscreenTerrain.mayCast(box[0],box[1],box[2],box[3],box[4],box[5])){culled++;continue;}
            var key=part.material().texture();
            if(atlas!=null&&atlas.contains(key)){
                if(atlas.feature(part.vertices(),part.material()).empty())continue;
                atlasParts.add(part);select(part,transform);continue;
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
                sampledImages.put(key,image.usable());
            }
            // A fresh GPU-only texture can miss one or more frames. Defer just its casters.
            if(image.usable()!=null)select(part,transform);
            else top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.castersAwaitingAlpha",1);
        }
        // Keep outstanding reads even if the caster leaves the frustum before its fence signals.
        ComponentTiming.count("entity.sealedCasterParts",sealedCasters);
        for(var entry:materials.entrySet())if(residents.hasMaterial(entry.getValue().id))seen.add(entry.getKey().texture());
        images.entrySet().removeIf(entry->entry.getValue().ready&&!seen.contains(entry.getKey()));
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.selectTextures",started);}
    }
    private void select(FeatureGeometry.Part part,AffineTransform pose){
        selected.add(part);
        selectedPoses.add(pose);
    }
    // Keep the admitted subset, not all captured geometry. Only poll mutates
    // the selection; neither poll nor validation changes the submitted batch.
    record Selection(List<FeatureGeometry.Part> parts,List<AffineTransform> poses,long materials,boolean complete){
        boolean matches(List<FeatureGeometry.Part> current,List<AffineTransform> transforms,long revision){
            if(!complete || materials!=revision || parts.size()!=current.size() || !poses.equals(transforms))return false;
            for(int i=0;i<parts.size();i++){
                var a=parts.get(i);var b=current.get(i);
                if(a==b)continue;
                if(!Objects.equals(a.identity(),b.identity()) || a.visibilityMask()!=b.visibilityMask()
                        || !a.material().equals(b.material()) || (a.vertices()!=b.vertices()&&!a.vertices().same(b.vertices())))return false;
            }
            return true;
        }
    }
    Selection selection(){
        return new Selection(List.copyOf(selected),List.copyOf(selectedPoses),materialRevision,selectionFrame.complete());
    }
    boolean sameCapture(FeatureGeometry.Frame frame){return selectionFrame==frame;}
    boolean stillSelected(Selection previous,FeatureGeometry.Frame frame,CameraFrame camera,AtlasReader atlas,TerrainFrame terrain){
        if(!previous.complete()||!frame.complete()||previous.materials()!=materialRevision)return false;
        if(selectionFrame!=frame&&!poll(frame,camera,atlas,terrain))return false;
        if(!previous.matches(selected,selectedPoses,materialRevision))return false;
        for(var entry:sampledImages.entrySet()){
            var key=entry.getKey();var image=images.get(key);
            if(image==null||image.usable()!=entry.getValue())return false;
            if(key==null)continue;
            var texture=Minecraft.getInstance().getTextureManager().getTexture(key);
            if(texture!=image.texture||texture.getTexture()!=image.gpu
                    || texture instanceof DynamicTextureRevision dynamic&&dynamic.mcvulkanrt$revision()!=image.revision)return false;
        }
        for(var material:materials.entrySet()){
            var value=material.getValue();
            if(value.resolvedEpoch!=epoch||value.usesAtlas)continue;
            if(value.image!=sampledImages.get(material.getKey().texture()))return false;
            if(value.maps!=null&&value.maps.animated()&&!value.maps.unchanged(Minecraft.getInstance().level.getGameTime()))return false;
        }
        return true;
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
        long started=ComponentTiming.start();
        try {
        boolean changed=false,batchChanged=false;int index=0;epoch++;residents.begin(epoch);
        FeatureGeometry.Material lastSource=null;
        Material material=null;
        int materialResolutions=0;
        long stage=ComponentTiming.start();
        for(int selectedIndex=0;selectedIndex<selected.size();selectedIndex++){
            var part=selected.get(selectedIndex);var source=part.material();
            if(source!=lastSource){
                material=materials.get(source);
                if(material==null){material=new Material(MATERIAL_BASE+4*nextMaterial++);materials.put(source,material);}
                lastSource=source;
            }
            if(material.resolvedEpoch!=epoch){
                material.usesAtlas=atlas!=null&&atlas.contains(source.texture());
                var cached=images.get(source.texture());
                var image=cached==null?null:cached.usable();
                material.imageBytes=material.usesAtlas||image==null||image.rgba==null?0:2L*image.rgba.length;
                material.resolvedEpoch=epoch;
                materialResolutions++;
            }
            Object key=part.identity()==null?new FallbackKey(source,index++):part.identity();
            var entry=entries.get(key);
            var active=entry==null?null:entry.mesh;
            var previous=active!=null?active:residents.idleMesh(part.identity());
            var vertices=part.vertices();
            var geometry=residents.resolve(material.id,source,vertices,previous,material.usesAtlas);
            if(AUDIT_REUSE && auditMeshSamples<8 && ComponentTiming.windowActive() && previous!=null
                    && geometry!=previous && geometry.id==previous.id){
                auditMeshSamples++;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("FEATURE_MESH_REPLACED: mesh={}, capture={}, texture={}, oldIndices={}, newIndices={}, poseChanged={}",
                        geometry.id,System.identityHashCode(part.identity()),source.texture(),previous.vertices.indexCount(),
                        vertices.indexCount(),!selectedPoses.get(selectedIndex).equals(entry==null?null:entry.transform));
            }
            residents.imageBytes(material.id,material.imageBytes);
            if(entry==null){entry=new Entry(key);entries.put(key,entry);}
            if(active==null){primitiveSlots.add(entry);batchChanged=true;}
            else if(entry.seen!=epoch-1)parkedSlots.remove(entry);
            if(active!=geometry){
                if(active!=null)residents.release(active,null);
                residents.retain(geometry);
                entry.mesh=geometry;
            }else residents.touch(geometry);
            if(previous!=null&&previous!=geometry)residents.supersede(previous);
            entry.transform=selectedPoses.get(selectedIndex);entry.seen=epoch;
        }
        ComponentTiming.end("entity.sceneIdentityAndAssets",stage);
        ComponentTiming.count("entity.materialResolutions",materialResolutions);
        stage=ComponentTiming.start();
        batchChanged|=retireMissingCasters();
        if(residents.overBudget())ComponentTiming.count("entity.activeGeometryExceedsResidentBudget",1);
        ComponentTiming.count("entity.residentMeshes",residents.size());
        ComponentTiming.count("entity.residentBytes",residents.bytes());
        for(var it=materials.entrySet().iterator();it.hasNext();){
            var item=it.next();var retired=item.getValue();
            if(residents.hasMaterial(retired.id)){
                if(retired.resolvedEpoch==epoch&&resolveMaterial(transaction,item.getKey(),retired)){
                    materialRevision++;changed=true;
                }
                continue;
            }
            if(retired.image!=null){transaction.removeMaterial(retired.id);if(retired.image.rgba!=null)transaction.removeTexture(retired.id);}
            if(retired.maps!=null)retired.maps.retire(transaction);
            if(retired.image!=null)changed=true;
            it.remove();
        }
        changed|=residents.publish(transaction,atlas);
        ComponentTiming.end("entity.sceneRetire",stage);
        stage=ComponentTiming.start();
        for(var entry:primitiveSlots){
            var primitive=entry.primitive;
            boolean active=entry.seen==epoch;
            int mask=active?SHADOW_MASK:0;
            if(!active&&primitive!=null&&primitive.visibilityMask()==0)continue;
            var previous=!active||entry.submittedTransform==null?entry.transform:entry.submittedTransform;
            if(primitive==null||primitive.meshAssetId()!=entry.mesh.id
                    ||primitive.visibilityMask()!=mask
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
                primitive=PrimitiveInstance.builder(entry.mesh.id).visibilityMask(mask).castsShadow(active)
                        .transform(entry.transform).previousTransform(previous).build();
                entry.primitive=primitive;transformsUploaded++;batchChanged=true;
            }
        }
        ComponentTiming.end("entity.scenePoseRows",stage);
        if(AUDIT_REUSE&&top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED)
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.batch."+(batchChanged?"changed":"stable"),1);
        if(batchChanged){
            stage=ComponentTiming.start();
            batchRows.ensureCapacity(primitiveSlots.size());
            try {
                for(var entry:primitiveSlots)batchRows.add(entry.primitive);
                framePrimitives=FramePrimitiveBatch.of(batchRows);
            } finally {
                batchRows.clear();
                ComponentTiming.end("entity.sceneSnapshot",stage);
            }
        }
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.featureFramePrimitives",framePrimitives.size());
        ComponentTiming.count("entity.parkedCasterSlots",parkedSlots.size());
        lastParts=primitiveSlots.size()-parkedSlots.size();lastCasters=lastParts;return changed;
        } finally {ComponentTiming.end("entity.sceneBuild",started);}
    }
    private boolean resolveMaterial(SceneTransaction.Builder transaction,FeatureGeometry.Material source,Material material){
        material.usesAtlas=atlas!=null&&atlas.contains(source.texture());
        if(material.usesAtlas)return false;
        var cached=images.get(source.texture());
        var image=cached==null?null:cached.usable();
        if(image==null||!image.ready)throw new IllegalStateException("Incomplete caster image");
        if(material.image==image){
            if(material.maps==null||!material.maps.animated())return false;
            material.maps.update(Minecraft.getInstance().level.getGameTime());
            boolean changed=material.maps.publish(transaction);material.maps.accepted();return changed;
        }
        var builder=source.surface().apply(MaterialAsset.builder(material.id)).doubleSided(source.doubleSided())
                .roughness(SurfaceRoughness.fallback(source.texture())).metallic(SurfaceRoughness.metallic(source.texture()));
        if(image.rgba!=null){
            var pixels=source.surface().mode()==MaterialAsset.BlendMode.OPAQUE?PipelineSurface.opaquePixels(image.rgba):image.rgba;
            transaction.upsert(TextureAsset.builder(material.id,image.width,image.height).pixelsRgba8(pixels)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).filter(TextureAsset.Filter.NEAREST).build());
            builder.baseColorTextureId(material.id);
            if(source.texture()!=null&&image.gpu instanceof com.mojang.blaze3d.textures.GpuTexture gpu&&!(image.texture instanceof net.minecraft.client.renderer.texture.DynamicTexture)){
                var maps=SurfaceRoughness.standalone(Minecraft.getInstance().getResourceManager(),source.texture(),image.width,image.height,material.id+1,gpu);
                if(!maps.mapped())builder.roughness(maps.factor()).metallic(maps.metal());
                maps.apply(builder);maps.publish(transaction);maps.accepted();material.maps=maps;
            }
        }
        transaction.upsert(builder.build());material.image=image;return true;
    }
    private boolean retireMissingCasters(){
        boolean retired=false;
        for(var entry:primitiveSlots){
            if(entry.seen!=epoch-1)continue;
            if(parkedSlotLimit!=0&&!(entry.key instanceof FallbackKey))parkedSlots.add(entry);
            else{retireSlot(entry);retired=true;}
        }
        residents.trim();
        // Masked slots still pin a mesh and cost a TLAS row. Expire them in
        // omission order, including under pressure from mandatory live meshes.
        while(!parkedSlots.isEmpty()){
            var oldest=parkedSlots.getFirst();
            boolean overBudget=residents.overBudget();
            if(!overBudget&&parkedSlots.size()<=parkedSlotLimit&&epoch-oldest.seen<PARKED_SLOT_FRAMES)break;
            parkedSlots.removeFirst();
            retireSlot(oldest);retired=true;
            if(overBudget)residents.trim();
        }
        residents.trim();
        if(!retired)return false;
        // Compact only actual evictions. Changing visibility leaves every ordinal intact.
        int limit=primitiveSlots.size(),relocated=0;
        for(int slot=0;slot<limit;){
            if(primitiveSlots.get(slot).mesh!=null){slot++;continue;}
            while(--limit>slot){
                var tail=primitiveSlots.get(limit);
                if(tail.mesh!=null){primitiveSlots.set(slot++,tail);relocated++;break;}
            }
        }
        primitiveSlots.subList(limit,primitiveSlots.size()).clear();
        ComponentTiming.count("entity.casterSlotRelocations",relocated);
        return true;
    }
    private void retireSlot(Entry entry){
        residents.release(entry.mesh,entry.key instanceof FallbackKey?null:entry.key);
        entry.mesh=null;
        entry.transform=null;
        entry.primitive=null;
        // A rejected omission must preserve the last rendered pose for re-entry.
        if(entry.submittedTransform==null)entries.remove(entry.key);
    }
    FramePrimitiveBatch primitives(){return framePrimitives;}
    /** Advance motion provenance only for the exact batch that actually rendered. */
    void submitted(FramePrimitiveBatch batch){
        if(batch!=framePrimitives)throw new IllegalStateException("Submitted feature batch no longer current");
        long stage=ComponentTiming.start();
        for(var entry:submittedSlots){
            if(entry.mesh==null)entries.remove(entry.key);
            else if(entry.seen!=epoch)entry.submittedTransform=null;
        }
        submittedSlots.clear();
        for(var entry:primitiveSlots){
            if(entry.seen!=epoch)continue;
            entry.submittedTransform=entry.transform;
            submittedSlots.add(entry);
        }
        ComponentTiming.end("entity.sceneCommitPoses",stage);
    }
    void resetAssets(){entries.clear();primitiveSlots.clear();parkedSlots.clear();submittedSlots.clear();framePrimitives=FramePrimitiveBatch.empty();residents.clear();materials.clear();nextMaterial=epoch=0;lastParts=lastCasters=0;auditCamera=null;auditSameCamera=false;auditPoseSamples=0;}
    void reset(){resetAssets();selected.clear();selectedPoses.clear();atlasParts.clear();images.clear();sampledImages.clear();selectionFrame=null;atlas=null;}
    void close(){
        long meshesUploaded = residents.takeUploadCount();
        var logger = top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG;
        if (logger.isDebugEnabled()) {
            logger.debug("Entity shadow geometry work: meshesUploaded={}, framePrimitiveRecordsBuilt={}, culled={}",
                    meshesUploaded,transformsUploaded,culled);
        }
        reset();transformsUploaded=culled=0;
    }
}
