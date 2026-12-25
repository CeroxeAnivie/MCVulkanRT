package top.ceroxe.mcvulkanrt.renderer;

import java.util.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import top.ceroxe.rt.renderer.api.*;

/** Current caster selection and motion provenance; mesh residency has its own bounded lifetime. */
final class FeatureScene {
    private static final long MATERIAL_BASE=1L<<44;
    private static final int SHADOW_MASK=2;
    // Meshes presented by the feature raster are not primary terrain receivers.
    static final int TRAVERSAL_MASK=SHADOW_MASK|4|8;
    private static final int MAX_PARKED_SLOTS=256;
    private static final int PARKED_SLOT_FRAMES=12;
    private static final int MAX_PENDING_TEXTURE_READS=8,MAX_TEXTURE_READ_BYTES=4*1024*1024;
    private static final int MAX_EXACT_TEXTURE_BYTES_PER_FRAME=1024*1024,MAX_EXACT_TEXTURES_PER_FRAME=2;
    private static final boolean AUDIT_REUSE=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private record FallbackKey(FeatureGeometry.Material material,int index){}
    static final class Image {
        final Object texture,gpu;final long revision;int width=1,height=1;byte[] rgba;boolean ready,pending,unsupported,exactRequired;
        Image(Object texture,Object gpu,long revision){this.texture=texture;this.gpu=gpu;this.revision=revision;}
        boolean matchesSource(Object texture,Object gpu){return this.texture==texture&&this.gpu==gpu;}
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
        ResidentFeatureGeometry.Mesh mesh,submittedMesh;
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
    private final Map<Identifier,Image> images=new HashMap<>();
    private final Map<FeatureGeometry.Material,Material> materials=new HashMap<>();
    private final List<FeatureGeometry.Part> selected=new ArrayList<>();
    private final List<AffineTransform> selectedPoses=new ArrayList<>();
    private FeatureGeometry.Frame selectionFrame;
    record ImageSample(Image image,long observedRevision,boolean ready){
        static ImageSample capture(Image image,long revision){return new ImageSample(image,revision,image.ready&&image.revision==revision);}
        boolean current(Image candidate,Object texture,Object gpu,long revision){
            return image==candidate&&image.matchesSource(texture,gpu)&&observedRevision==revision
                    &&ready==(image.ready&&image.revision==revision);
        }
    }
    private final Map<Identifier,ImageSample> sampledImages=new HashMap<>();
    private long materialRevision;
    private final List<FeatureGeometry.Part> atlasParts=new ArrayList<>();
    Iterable<FeatureGeometry.Part> atlasParts(){return atlasParts;}
    private AtlasReader atlas;
    private long nextMaterial,epoch,transformsUploaded;
    private int pendingReads;
    private int exactBytes,exactReads;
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
        selected.clear();selectedPoses.clear();atlasParts.clear();
        exactBytes=exactReads=0;
        selectionFrame=frame;sampledImages.clear();
        if(!frame.complete())return false;
        Set<Identifier> seen=new HashSet<>();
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
            // A directional caster bound cannot exclude reflected, refracted or
            // bounced paths. The capture's live owner set bounds this selection.
            var key=part.material().texture();
            if(atlas!=null&&atlas.contains(key)){
                if(atlas.feature(part.vertices(),part.material()).empty())continue;
                atlasParts.add(part);select(part,transform);continue;
            }
            var image=images.get(key);
            if(seen.add(key)){
                var texture=key==null?null:Minecraft.getInstance().getTextureManager().getTexture(key);
                var gpu=texture==null?null:texture.getTexture();
                long revision=contentRevision(texture,gpu);
                if(image!=null&&image.matchesSource(texture,gpu)&&image.pending&&image.revision!=revision)image.exactRequired=true;
                if(image==null||!image.matchesSource(texture,gpu)||(!image.pending&&image.revision!=revision)){
                    var next=new Image(texture,gpu,revision);
                    if(image!=null&&image.matchesSource(texture,gpu))next.exactRequired=image.exactRequired;
                    if(image!=null&&image.texture!=texture)stopWatching(image);
                    images.put(key,next);image=next;
                }
                if(!image.ready&&!image.pending&&!image.unsupported&&image.revision==revision)read(key,image);
                // While an older read drains, the only valid current fallback
                // is omission. Never apply its stale alpha to a new revision.
                sampledImages.put(key,ImageSample.capture(image,revision));
            }
            // A fresh GPU-only texture can miss one or more frames. Defer just its casters.
            if(sampledImages.get(key).ready())select(part,transform);
            else top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.castersAwaitingAlpha",1);
        }
        // Keep outstanding reads until their fence signals.
        for(var entry:materials.entrySet())if(residents.hasMaterial(entry.getValue().id))seen.add(entry.getKey().texture());
        images.entrySet().removeIf(entry->{
            if(entry.getValue().pending||seen.contains(entry.getKey()))return false;
            stopWatching(entry.getValue());return true;
        });
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.selectTextures",started);}
    }
    private void select(FeatureGeometry.Part part,AffineTransform pose){
        selected.add(part);
        selectedPoses.add(pose);
    }
    // Terrain sections do not bound reflected entities. Include every active
    // world-space pose (also nonuniform scale and mirrored parts), never a
    // parked pose. One block-light section covers level 15 + emitter radius.
    SectionRange lightRange(SectionRange terrain){
        if(terrain==null||selected.isEmpty())return terrain;
        double[] local=new double[6];
        int[] bounds={terrain.minX(),terrain.minY(),terrain.minZ(),terrain.maxX(),terrain.maxY(),terrain.maxZ()};
        for(int i=0;i<selected.size();i++){
            selected.get(i).vertices().copyLocalBounds(local);
            var pose=selectedPoses.get(i);
            for(int row=0;row<3;row++){
                double low=pose.element(row*4+3),high=low;
                for(int axis=0;axis<3;axis++){
                    double scale=pose.element(row*4+axis);
                    double a=scale*local[axis],b=scale*local[axis+3];
                    low+=Math.min(a,b);high+=Math.max(a,b);
                }
                if(!Double.isFinite(low)||!Double.isFinite(high))return null;
                bounds[row]=Math.min(bounds[row],(int)Math.floor((low-16.)/16.));
                bounds[row+3]=Math.max(bounds[row+3],(int)Math.floor((high+16.)/16.));
            }
        }
        return new SectionRange(bounds[0],bounds[1],bounds[2],bounds[3],bounds[4],bounds[5]);
    }
    // Keep the admitted subset, not all captured geometry. Only poll mutates
    // the selection; neither poll nor validation changes the submitted batch.
    record Selection(List<FeatureGeometry.Part> parts,List<AffineTransform> poses,long materials,boolean complete,
            Map<Identifier,ImageSample> images){
        Selection(List<FeatureGeometry.Part> parts,List<AffineTransform> poses,long materials,boolean complete){
            this(parts,poses,materials,complete,Map.of());
        }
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
        // Untextured features legitimately use null as the texture key.
        return new Selection(List.copyOf(selected),List.copyOf(selectedPoses),materialRevision,selectionFrame.complete(),
                Collections.unmodifiableMap(new HashMap<>(sampledImages)));
    }
    boolean sameCapture(FeatureGeometry.Frame frame){return selectionFrame==frame;}
    boolean stillSelected(Selection previous,FeatureGeometry.Frame frame,CameraFrame camera,AtlasReader atlas,TerrainFrame terrain){
        if(!previous.complete()||!frame.complete()||previous.materials()!=materialRevision)return false;
        if(selectionFrame!=frame&&!poll(frame,camera,atlas,terrain))return false;
        if(!previous.matches(selected,selectedPoses,materialRevision))return false;
        if(!previous.images().equals(sampledImages))return false;
        for(var entry:sampledImages.entrySet()){
            var key=entry.getKey();var sample=entry.getValue();var image=sample.image();
            if(image!=images.get(key))return false;
            var texture=key==null?null:Minecraft.getInstance().getTextureManager().getTexture(key);
            var gpu=texture==null?null:texture.getTexture();
            if(!sample.current(image,texture,gpu,contentRevision(texture,gpu)))return false;
        }
        for(var material:materials.entrySet()){
            var value=material.getValue();
            if(value.resolvedEpoch!=epoch||value.usesAtlas)continue;
            var sample=sampledImages.get(material.getKey().texture());
            if(sample==null||!sample.ready()||value.image!=sample.image())return false;
            if(value.maps!=null&&value.maps.animated()&&!value.maps.unchanged(Minecraft.getInstance().level.getGameTime()))return false;
        }
        return true;
    }
    private static long contentRevision(Object texture,GpuTexture gpu){
        if(gpu!=null&&gpu.isClosed())return Long.MIN_VALUE;
        if(gpu instanceof GpuTextureContent content)return content.mcvulkanrt$contentRevision();
        if(texture instanceof DynamicTextureRevision dynamic)return dynamic.mcvulkanrt$revision();
        return 0;
    }
    private static void stopWatching(Image image){
        if(image.texture instanceof DynamicTextureRevision dynamic)dynamic.mcvulkanrt$stopWatchingUpload();
    }
    private void read(Identifier key,Image image){
        if(key==null){image.ready=true;return;}
        if(!(image.gpu instanceof GpuTexture texture)||texture.isClosed()){
            image.unsupported=true;ComponentTiming.count("entity.textureUnavailable",1);return;
        }
        if(image.texture instanceof DynamicTextureRevision dynamic){
            var upload=dynamic.mcvulkanrt$watchUpload();
            if(upload!=null&&upload.texture()==texture&&upload.revision()==image.revision){
                image.width=upload.width();image.height=upload.height();image.rgba=upload.rgba();image.ready=true;return;
            }
        }
        // ResourceReloadable textures get an owned texture object per upload.
        // Only that initial immutable generation can use the fast package read.
        if(image.revision==1&&image.texture instanceof net.minecraft.client.renderer.texture.SimpleTexture packaged
                &&packaged.getClass()==net.minecraft.client.renderer.texture.SimpleTexture.class&&key.equals(packaged.resourceId())){
            var resource=Minecraft.getInstance().getResourceManager().getResource(key);
            if(resource.isPresent())try(var stream=resource.get().open();var pixels=NativeImage.read(stream)){
                if(pixels.getWidth()==texture.getWidth(0)&&pixels.getHeight()==texture.getHeight(0)){
                    image.width=pixels.getWidth();image.height=pixels.getHeight();image.rgba=rgba(pixels);image.ready=true;return;
                }
            }catch(java.io.IOException failure){ComponentTiming.count("entity.texturePackageReadFailed",1);}
        }
        image.width=texture.getWidth(0);image.height=texture.getHeight(0);
        long bytes=4L*image.width*image.height;
        if(!(texture instanceof GpuTextureContent)||image.revision==0||texture.getFormat()!=GpuFormat.RGBA8_UNORM
                ||texture.getDepthOrLayers()!=1||bytes>MAX_TEXTURE_READ_BYTES){
            image.unsupported=true;ComponentTiming.count("entity.textureUntrackedOrOversize",1);return;
        }
        if(image.exactRequired&&texture instanceof com.mojang.blaze3d.opengl.GlTexture gl&&exactRead(gl,image,(int)bytes))return;
        if(pendingReads>=MAX_PENDING_TEXTURE_READS)return;
        int size=(int)bytes;GpuBuffer buffer=null;boolean handedOff=false;
        try{
            buffer=RenderSystem.getDevice().createBuffer(()->"MCVulkanRT feature texture",GpuBuffer.USAGE_MAP_READ|GpuBuffer.USAGE_COPY_DST,size);
            var readback=buffer;
            image.pending=true;pendingReads++;
            RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(texture,readback,0,()->{
                if(!image.pending)return; // The encoder may have registered a callback before a failed copy.
                image.pending=false;pendingReads--;
                try(readback){
                    if(images.get(key)!=image)return;
                    if(contentRevision(image.texture,texture)!=image.revision){image.exactRequired=true;return;}
                    try(var mapped=readback.map(true,false)){
                        image.rgba=new byte[size];mapped.data().duplicate().get(image.rgba);image.ready=true;
                    }
                }catch(RuntimeException failure){image.unsupported=true;ComponentTiming.count("entity.textureMapFailed",1);}
            },0);
            handedOff=true;
        }catch(RuntimeException failure){image.unsupported=true;ComponentTiming.count("entity.textureCopyFailed",1);}
        finally{
            if(!handedOff){if(image.pending){image.pending=false;pendingReads--;}if(buffer!=null)buffer.close();}
        }
    }
    /** Slow producer exception only: a fenced copy that is always overtaken
     * would omit a supported animated render target forever. */
    private boolean exactRead(com.mojang.blaze3d.opengl.GlTexture texture,Image image,int bytes){
        if(exactReads>=MAX_EXACT_TEXTURES_PER_FRAME||exactBytes+bytes>MAX_EXACT_TEXTURE_BYTES_PER_FRAME)return false;
        var caps=org.lwjgl.opengl.GL.getCapabilities();
        if(!caps.OpenGL45&&!caps.GL_ARB_get_texture_sub_image)return false;
        exactReads++;exactBytes+=bytes;
        var staging=org.lwjgl.system.MemoryUtil.memAlloc(bytes);
        int pbo=org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL21C.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment=org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_PACK_ALIGNMENT);
        int row=org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_PACK_ROW_LENGTH);
        int rows=org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_ROWS);
        int cols=org.lwjgl.opengl.GL11C.glGetInteger(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_PIXELS);
        try{
            org.lwjgl.opengl.GL15C.glBindBuffer(org.lwjgl.opengl.GL21C.GL_PIXEL_PACK_BUFFER,0);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_ALIGNMENT,1);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_ROW_LENGTH,0);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_ROWS,0);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_PIXELS,0);
            org.lwjgl.opengl.GL45C.glGetTextureSubImage(texture.glId(),0,0,0,0,image.width,image.height,1,
                    org.lwjgl.opengl.GL11C.GL_RGBA,org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE,staging);
            if(org.lwjgl.opengl.GL11C.glGetError()!=org.lwjgl.opengl.GL11C.GL_NO_ERROR){
                ComponentTiming.count("entity.textureExactFailed",1);return false;
            }
            image.rgba=new byte[bytes];staging.get(image.rgba);image.ready=true;
            ComponentTiming.count("entity.textureExactBytes",bytes);return true;
        }catch(RuntimeException failure){ComponentTiming.count("entity.textureExactFailed",1);return false;}
        finally{
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_ALIGNMENT,alignment);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_ROW_LENGTH,row);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_ROWS,rows);
            org.lwjgl.opengl.GL11C.glPixelStorei(org.lwjgl.opengl.GL11C.GL_PACK_SKIP_PIXELS,cols);
            org.lwjgl.opengl.GL15C.glBindBuffer(org.lwjgl.opengl.GL21C.GL_PIXEL_PACK_BUFFER,pbo);
            org.lwjgl.system.MemoryUtil.memFree(staging);
        }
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
                var sample=sampledImages.get(source.texture());
                var image=sample==null||!sample.ready()?null:sample.image();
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
            int mask=active?TRAVERSAL_MASK:0;
            if(!active&&primitive!=null&&primitive.visibilityMask()==0)continue;
            var submitted=entry.submittedMesh;
            boolean rigid=active&&submitted!=null&&(submitted==entry.mesh||submitted.vertices.sameMotionGeometry(entry.mesh.vertices));
            var previous=previousPose(rigid,entry.transform,entry.submittedTransform);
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
        var sample=sampledImages.get(source.texture());
        var image=sample==null||!sample.ready()?null:sample.image();
        if(image==null||!image.ready)throw new IllegalStateException("Incomplete caster image");
        if(material.image==image){
            if(material.maps==null||!material.maps.animated())return false;
            material.maps.update(Minecraft.getInstance().level.getGameTime());
            boolean changed=material.maps.publish(transaction);material.maps.accepted();return changed;
        }
        SurfaceRoughness.Sample maps=null;
        var builder=source.surface().apply(MaterialAsset.builder(material.id)).doubleSided(source.doubleSided())
                .roughness(SurfaceRoughness.fallback(source.texture())).metallic(SurfaceRoughness.metallic(source.texture()));
        if(image.rgba!=null){
            var pixels=source.surface().mode()==MaterialAsset.BlendMode.OPAQUE?PipelineSurface.opaquePixels(image.rgba):image.rgba;
            transaction.upsert(TextureAsset.builder(material.id,image.width,image.height).pixelsRgba8(pixels)
                    .colorSpace(TextureAsset.ColorSpace.SRGB).filter(TextureAsset.Filter.NEAREST).build());
            builder.baseColorTextureId(material.id);
            if(source.texture()!=null&&image.gpu instanceof com.mojang.blaze3d.textures.GpuTexture gpu&&!(image.texture instanceof net.minecraft.client.renderer.texture.DynamicTexture)){
                maps=SurfaceRoughness.standalone(Minecraft.getInstance().getResourceManager(),source.texture(),image.width,image.height,material.id+1,gpu);
                if(!maps.mapped())builder.roughness(maps.factor()).metallic(maps.metal());
                maps.apply(builder);maps.publish(transaction);maps.accepted();
            }
        }else if(material.image!=null&&material.image.rgba!=null)transaction.removeTexture(material.id);
        if(material.maps!=null)material.maps.retireReplaced(transaction,maps);
        material.maps=maps;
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
    // The primitive ABI carries a previous affine pose, not previous vertices.
    // On deformation/topology replacement do not reproject the new vertices
    // through a stale affine pose as if it described the last published shape.
    static AffineTransform previousPose(boolean rigid,AffineTransform current,AffineTransform submitted){
        return rigid&&submitted!=null?submitted:current;
    }
    /** Advance motion provenance only for the exact batch that actually rendered. */
    void submitted(FramePrimitiveBatch batch){
        if(batch!=framePrimitives)throw new IllegalStateException("Submitted feature batch no longer current");
        long stage=ComponentTiming.start();
        for(var entry:submittedSlots){
            if(entry.mesh==null)entries.remove(entry.key);
            else if(entry.seen!=epoch){entry.submittedTransform=null;entry.submittedMesh=null;}
        }
        submittedSlots.clear();
        for(var entry:primitiveSlots){
            if(entry.seen!=epoch)continue;
            entry.submittedTransform=entry.transform;
            entry.submittedMesh=entry.mesh;
            submittedSlots.add(entry);
        }
        ComponentTiming.end("entity.sceneCommitPoses",stage);
    }
    void resetAssets(){entries.clear();primitiveSlots.clear();parkedSlots.clear();submittedSlots.clear();framePrimitives=FramePrimitiveBatch.empty();residents.clear();materials.clear();nextMaterial=epoch=0;lastParts=lastCasters=0;auditCamera=null;auditSameCamera=false;auditPoseSamples=0;}
    void reset(){resetAssets();selected.clear();selectedPoses.clear();atlasParts.clear();images.values().forEach(FeatureScene::stopWatching);images.clear();sampledImages.clear();selectionFrame=null;atlas=null;}
    void close(){
        long meshesUploaded = residents.takeUploadCount();
        var logger = top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG;
        if (logger.isDebugEnabled()) {
            logger.debug("Entity lighting geometry work: meshesUploaded={}, framePrimitiveRecordsBuilt={}",meshesUploaded,transformsUploaded);
        }
        reset();transformsUploaded=0;
    }
}
