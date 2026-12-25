package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.Locale;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;

/** High observation optical diagnostics. Disabled unless explicitly requested. */
public final class OpticalDiagnostics {
    public static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.debugGlassDiagnostics");
    private static final boolean WATER_PHOTON_PATH = Boolean.getBoolean("mcvulkanrt.debugWaterPhotonPath");
    private static long waterPathFrame;
    private static Object waterBoundsOwner;
    private static long waterBoundsRevision=Long.MIN_VALUE;
    private static int cachedWaterMeshes,cachedWaterTriangles;
    private static double cachedWaterMinX,cachedWaterMinY,cachedWaterMinZ,cachedWaterMaxX,cachedWaterMaxY,cachedWaterMaxZ;
    private static String cachedWaterBounds="none";
    private static long frame;
    private static final java.util.Map<String,Previous> PREVIOUS = new java.util.HashMap<>();
    private static final java.util.Map<String,Previous> TEST_BASELINES = new java.util.HashMap<>();
    private static final java.util.Map<String,Previous> TEST_RECEIVER_BASELINES = new java.util.HashMap<>();
    private static String firstInvariantSignature;
    private static String firstInvariantDescription;
    private static final java.util.Map<Long,String> FRAME_INVARIANTS=new java.util.LinkedHashMap<>();
    private static final java.util.Map<Long,String> FRAME_INPUTS=new java.util.LinkedHashMap<>();
    private static final java.util.Map<Long,float[]> HOST_RESPONSES=new java.util.LinkedHashMap<>();
    private static final java.util.Map<Long,String> CAMERA_TRANSFORMS=new java.util.LinkedHashMap<>();
    private static final java.util.Map<Long,String> LIGHTMAP_CAPTURE_STATES=new java.util.LinkedHashMap<>();
    private static final java.util.Set<String> EXPORTED_TRACE_STAGES=new java.util.HashSet<>();
    private static volatile boolean TRACE_CAPTURE_ARMED;
    private static String testBaselineInvariantSignature;
    private static long testBaselineCameraSequence=-1;
    private static float[] testBaselineHostResponse;
    private record Previous(int width,int height,float[] values) {}
    private OpticalDiagnostics() {}

    public static void armReceiverTraceCapture(String reason){
        if(!ENABLED)return;
        synchronized(EXPORTED_TRACE_STAGES){EXPORTED_TRACE_STAGES.clear();TRACE_CAPTURE_ARMED=true;}
        MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_TRACE_CAPTURE_ARMED reason={} diagnosticFrame={} tracedFrames={}",
                reason,frame,TerrainRenderer.tracedFrames());
    }

    public static void opticalScene(TerrainFrame.OpticalSections optics, CameraFrame camera) {
        if (!ENABLED || optics == null || camera == null) return;
        StringBuilder out = new StringBuilder(512).append("OPTICAL_SCENE frame=").append(frame++)
                .append(" cameraSeq=").append(camera.sequence).append(" camera=(")
                .append(fmt(camera.x())).append(',').append(fmt(camera.y())).append(',').append(fmt(camera.z()))
                .append(") sections=").append(optics.resident().size()).append(" upserts=").append(optics.upserts().size())
                .append(" removals=").append(optics.removals().size()).append(" revision=").append(optics.revision());
        int meshes=0,vertices=0,triangles=0;
        for (var section : optics.resident()) for (var mesh : section.media()) {
            meshes++;vertices+=mesh.positions().length/3;triangles+=mesh.triangleCount();
            var p = mesh.positions();
            float minX=Float.POSITIVE_INFINITY,minY=Float.POSITIVE_INFINITY,minZ=Float.POSITIVE_INFINITY;
            float maxX=Float.NEGATIVE_INFINITY,maxY=Float.NEGATIVE_INFINITY,maxZ=Float.NEGATIVE_INFINITY;
            for (int i=0;i<p.length;i+=3) { minX=Math.min(minX,p[i]);maxX=Math.max(maxX,p[i]);minY=Math.min(minY,p[i+1]);maxY=Math.max(maxY,p[i+1]);minZ=Math.min(minZ,p[i+2]);maxZ=Math.max(maxZ,p[i+2]); }
            var m=mesh.medium();
            out.append(" | medium=").append(mesh.profileId()).append(" section=")
                    .append(section.x()).append('/').append(section.y()).append('/').append(section.z())
                    .append(" vertices=").append(p.length/3).append(" triangles=").append(mesh.triangleCount())
                    .append(" bounds=").append(fmt(minX)).append(':').append(fmt(maxX)).append(',')
                    .append(fmt(minY)).append(':').append(fmt(maxY)).append(',').append(fmt(minZ)).append(':').append(fmt(maxZ))
                    .append(" ior=").append(fmt(m.indexOfRefraction())).append(" absorption=(")
                    .append(fmt(m.absorption().red())).append(',').append(fmt(m.absorption().green())).append(',').append(fmt(m.absorption().blue())).append(')')
                    .append(" positionsHash=").append(hashFloats(p))
                    .append(" indicesHash=").append(hashInts(mesh.indices()));
        }
        out.append(" totals(meshes/vertices/triangles)=").append(meshes).append('/').append(vertices).append('/').append(triangles);
        MCVulkanRTClient.LOG.info(out.toString());
    }

    /** Low-rate scene/source summary; no GPU readback and no effect on render inputs. */
    public static void waterPhotonPath(TerrainFrame.OpticalSections optics,CameraFrame camera,
            java.util.List<Long> cameraMedia,java.util.List<top.ceroxe.rt.renderer.api.OpticalTriangleEmitter> emitters) {
        if(!WATER_PHOTON_PATH||camera==null)return;
        waterPathFrame++;
        if(WorldFrameCapture.WATER?!WorldFrameCapture.tracesWaterPath():(waterPathFrame&127)!=1)return;
        int waterMeshes,waterTriangles,nearEmitters=0;
        double minEmitterDistance=Double.POSITIVE_INFINITY;
        top.ceroxe.rt.renderer.api.OpticalTriangleEmitter nearestEmitter=null;
        if(optics!=null&&(waterBoundsOwner!=optics.owner()||waterBoundsRevision!=optics.revision())){
            cachedWaterMeshes=cachedWaterTriangles=0;cachedWaterBounds="none";
            cachedWaterMinX=cachedWaterMinY=cachedWaterMinZ=Double.POSITIVE_INFINITY;
            cachedWaterMaxX=cachedWaterMaxY=cachedWaterMaxZ=Double.NEGATIVE_INFINITY;
            var bounds=new StringBuilder();
            for(var section:optics.resident())for(var mesh:section.media())if(mesh.profileId().equals("water")){
                cachedWaterMeshes++;cachedWaterTriangles+=mesh.triangleCount();var p=mesh.positionView();if(!p.hasRemaining())continue;
                float x0=Float.POSITIVE_INFINITY,y0=Float.POSITIVE_INFINITY,z0=Float.POSITIVE_INFINITY;
                float x1=Float.NEGATIVE_INFINITY,y1=Float.NEGATIVE_INFINITY,z1=Float.NEGATIVE_INFINITY;
                for(int i=0;i<p.limit();i+=3){float x=section.x()+p.get(i),y=section.y()+p.get(i+1),z=section.z()+p.get(i+2);
                    x0=Math.min(x0,x);x1=Math.max(x1,x);y0=Math.min(y0,y);y1=Math.max(y1,y);z0=Math.min(z0,z);z1=Math.max(z1,z);}
                cachedWaterMinX=Math.min(cachedWaterMinX,x0);cachedWaterMaxX=Math.max(cachedWaterMaxX,x1);
                cachedWaterMinY=Math.min(cachedWaterMinY,y0);cachedWaterMaxY=Math.max(cachedWaterMaxY,y1);
                cachedWaterMinZ=Math.min(cachedWaterMinZ,z0);cachedWaterMaxZ=Math.max(cachedWaterMaxZ,z1);
                if(bounds.length()<640)bounds.append('[').append(section.x()).append('/').append(section.y()).append('/').append(section.z())
                        .append(':').append(fmt(x0)).append(':').append(fmt(x1)).append(',').append(fmt(y0)).append(':').append(fmt(y1)).append(',').append(fmt(z0)).append(':').append(fmt(z1)).append(']');
            }
            if(Double.isFinite(cachedWaterMinX))cachedWaterBounds=bounds+" union="+fmt((float)cachedWaterMinX)+":"+fmt((float)cachedWaterMaxX)+","+fmt((float)cachedWaterMinY)+":"+fmt((float)cachedWaterMaxY)+","+fmt((float)cachedWaterMinZ)+":"+fmt((float)cachedWaterMaxZ);
            waterBoundsOwner=optics.owner();waterBoundsRevision=optics.revision();
        }
        waterMeshes=cachedWaterMeshes;waterTriangles=cachedWaterTriangles;
        if(Double.isFinite(cachedWaterMinX)&&emitters!=null)for(var e:emitters){
            double dx=Math.max(Math.max(cachedWaterMinX-e.x(),0),e.x()-cachedWaterMaxX),dy=Math.max(Math.max(cachedWaterMinY-e.y(),0),e.y()-cachedWaterMaxY),dz=Math.max(Math.max(cachedWaterMinZ-e.z(),0),e.z()-cachedWaterMaxZ);
            double d=Math.sqrt(dx*dx+dy*dy+dz*dz);
            if(d<=e.reach()){nearEmitters++;if(d<minEmitterDistance){minEmitterDistance=d;nearestEmitter=e;}}
        }
        MCVulkanRTClient.LOG.info("WATER_PHOTON_PATH frame={} cameraSeq={} camera=({},{},{}) cameraMedia={} opticalRevision={} waterMeshes={} waterTriangles={} emitterTriangles={} originsWithinUnionReach={} nearestOriginToUnion={} waterBounds={}",
                waterPathFrame,camera.sequence,fmt((float)camera.x()),fmt((float)camera.y()),fmt((float)camera.z()),cameraMedia,
                optics==null?-1:optics.revision(),waterMeshes,waterTriangles,emitters==null?0:emitters.size(),nearEmitters,
                Double.isFinite(minEmitterDistance)?fmt((float)minEmitterDistance):"none",cachedWaterBounds);
        if(nearestEmitter!=null)MCVulkanRTClient.LOG.info("WATER_PHOTON_SOURCE frame={} position=({},{},{}) reach={} radiance={} edges=({},{},{})/({},{},{})",
                waterPathFrame,fmt((float)nearestEmitter.x()),fmt((float)nearestEmitter.y()),fmt((float)nearestEmitter.z()),nearestEmitter.reach(),nearestEmitter.radiance(),
                nearestEmitter.edgeUx(),nearestEmitter.edgeUy(),nearestEmitter.edgeUz(),nearestEmitter.edgeVx(),nearestEmitter.edgeVy(),nearestEmitter.edgeVz());
    }

    public static void lighting(String stage, int width, int height, boolean indirect, boolean receiver,
            boolean reconstruction, boolean motion, CameraFrame camera, GlTexture mask, GlTexture indirectTexture, GlTexture receiverTexture) {
        if (!ENABLED) return;
        var out = new StringBuilder("OPTICAL_LIGHTING stage=").append(stage).append(" frame=").append(frame)
                .append(" extent=").append(width).append('x').append(height).append(" indirect=").append(indirect)
                .append(" receiver=").append(receiver).append(" reconstruction=").append(reconstruction)
                .append(" motion=").append(motion);
        if(camera!=null)out.append(" cameraSeq=").append(camera.sequence).append(" camera=(")
                .append(fmt(camera.x())).append(',').append(fmt(camera.y())).append(',').append(fmt(camera.z())).append(')');
        if (mask != null) out.append(" mask{").append(stats(stage+"-mask",mask,frame)).append('}');
        if (indirectTexture != null) out.append(" indirectField{").append(stats(stage+"-indirect",indirectTexture,frame)).append('}');
        if (receiverTexture != null) out.append(" receiverPlane{").append(stats(stage+"-receiver",receiverTexture,frame)).append('}');
        MCVulkanRTClient.LOG.info(out.toString());
    }

    public static void indirectChain(String stage,Object... fields){
        if(!ENABLED)return;
        var out=new StringBuilder("OPTICAL_INDIRECT_CHAIN stage=").append(stage);
        for(int i=0;i+1<fields.length;i+=2)
            out.append(' ').append(fields[i]).append('=').append(String.valueOf(fields[i+1]));
        MCVulkanRTClient.LOG.info(out.toString());
    }

    public static void receiverAbCapture(String stage,String screenshotPath,CameraFrame camera,GlTexture indirect,GlTexture receiver,
            GlTexture material,Object sampledView,boolean zeroInput){
        if(!ENABLED)return;
        String zeroTexture="unavailable";
        if(zeroInput&&sampledView instanceof GpuTextureView view&&view.texture() instanceof GlTexture gl){
            int width=gl.getWidth(0),height=gl.getHeight(0),n=Math.multiplyExact(Math.multiplyExact(width,height),4);
            var bytes=MemoryUtil.memAlloc(Math.multiplyExact(n,Float.BYTES));
            int previous=GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            int pack=GL11.glGetInteger(0x0D05),rowLength=GL11.glGetInteger(0x0D02),skipRows=GL11.glGetInteger(0x0D03),skipPixels=GL11.glGetInteger(0x0D04);
            try{
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);GL11.glPixelStorei(0x0D05,1);GL11.glPixelStorei(0x0D02,0);GL11.glPixelStorei(0x0D03,0);GL11.glPixelStorei(0x0D04,0);
                GL45.glGetTextureSubImage(gl.glId(),0,0,0,0,width,height,1,GL11.GL_RGBA,GL11.GL_FLOAT,bytes);
                int error=GL11.glGetError();
                if(error==GL11.GL_NO_ERROR){var values=bytes.order(ByteOrder.nativeOrder()).asFloatBuffer();float[] copy=new float[n];values.get(copy);
                    zeroTexture="id="+gl.glId()+",extent="+width+"x"+height+",hash="+hashFloats(copy)+",stats="+stats("zero-control-verification",gl,frame);}
                else zeroTexture="id="+gl.glId()+",readbackError=0x"+Integer.toHexString(error);
            }finally{GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,previous);GL11.glPixelStorei(0x0D05,pack);GL11.glPixelStorei(0x0D02,rowLength);GL11.glPixelStorei(0x0D03,skipRows);GL11.glPixelStorei(0x0D04,skipPixels);MemoryUtil.memFree(bytes);}
        }
        MCVulkanRTClient.LOG.info("OPTICAL_AB_CAPTURE stage={} screenshotPath={} diagnosticFrame={} tracedFrames={} cameraSeq={} camera={} projection={} invariant={} zeroInput={} zeroTextureReadback={} indirectTextureId={} indirectTexture={} receiverTextureId={} receiverTexture={} materialTextureId={} materialTexture={} samplerViewIdentity={} lightmapCapture={} hostResponse={}",
                stage,screenshotPath,frame,TerrainRenderer.tracedFrames(),camera==null?"missing":camera.sequence,
                camera==null?"missing":camera.x()+","+camera.y()+","+camera.z(),
                camera==null?"missing":CAMERA_TRANSFORMS.getOrDefault(camera.sequence,"missing"),
                camera==null?"missing":FRAME_INVARIANTS.getOrDefault(camera.sequence,"missing"),
                zeroInput,zeroTexture,
                indirect==null?"null":indirect.glId(),indirect==null?"null":indirect.getWidth(0)+"x"+indirect.getHeight(0)+"/"+indirect.getFormat(),
                receiver==null?"null":receiver.glId(),receiver==null?"null":receiver.getWidth(0)+"x"+receiver.getHeight(0)+"/"+receiver.getFormat(),
                material==null?"null":material.glId(),material==null?"null":material.getWidth(0)+"x"+material.getHeight(0)+"/"+material.getFormat(),
                sampledView==null?"null":System.identityHashCode(sampledView),MinecraftLighting.diagnosticCaptureState(),
                hostResponseSummary(camera==null?null:HOST_RESPONSES.get(camera.sequence)));
    }

    public static void receiverPixelCsv(String content){
        if(!ENABLED)return;
        try{
            var directory=net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("diagnostics");
            java.nio.file.Files.createDirectories(directory);
            var output=directory.resolve("optical-receiver-"+java.util.UUID.randomUUID()+".csv");
            java.nio.file.Files.writeString(output,content,java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE);
            MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_PIXEL_CSV path={} bytes={} rowsIncludingHeader={}",
                    output.toAbsolutePath(),java.nio.file.Files.size(output),content.chars().filter(c->c=='\n').count());
        }catch(java.io.IOException failure){
            MCVulkanRTClient.LOG.error("OPTICAL_RECEIVER_PIXEL_CSV_WRITE_FAILED reason={}",failure.toString());
        }
    }

    public static void receiverSamplerBinding(String stage,CameraFrame camera,GlTexture indirect,Object samplerView,
            int framebufferWidth,int framebufferHeight,boolean reconstruction,boolean specular){
        if(!ENABLED)return;
        MCVulkanRTClient.LOG.info("OPTICAL_AB_SAMPLER_BIND stage={} cameraSeq={} camera={} diagnosticFrame={} tracedFrames={} indirectTextureId={} indirectExtent={} samplerViewIdentity={} framebuffer={}x{} reconstruction={} specular={} lightmapCapture={}",
                stage,camera==null?"missing":camera.sequence,camera==null?"missing":camera.x()+","+camera.y()+","+camera.z(),
                frame,TerrainRenderer.tracedFrames(),indirect==null?"null":indirect.glId(),
                indirect==null?"null":indirect.getWidth(0)+"x"+indirect.getHeight(0),
                samplerView==null?"null":System.identityHashCode(samplerView),framebufferWidth,framebufferHeight,
                reconstruction,specular,MinecraftLighting.diagnosticCaptureState());
    }

    public static void receiverDrawBinding(String stage,CameraFrame camera,GpuTextureView sampledView,
            int framebufferWidth,int framebufferHeight,boolean reconstruction,boolean specular){
        if(!ENABLED)return;
        GpuTexture texture=sampledView==null?null:sampledView.texture();
        MCVulkanRTClient.LOG.info("OPTICAL_AB_DRAW_BIND stage={} cameraSeq={} diagnosticFrame={} tracedFrames={} sampledViewIdentity={} sampledTextureIdentity={} sampledTexture={} framebuffer={}x{} reconstruction={} specular={}",
                stage,camera==null?"missing":camera.sequence,frame,TerrainRenderer.tracedFrames(),
                sampledView==null?"null":System.identityHashCode(sampledView),texture==null?"null":System.identityHashCode(texture),
                texture==null?"null":texture.getWidth(0)+"x"+texture.getHeight(0)+"/"+texture.getFormat(),
                framebufferWidth,framebufferHeight,reconstruction,specular);
    }

    public static void frameInputs(long sequence,long cameraSequence,Object cameraToWorld,Object projection,
            Object request,Object invariantInputs,Object publication,Object hostResponse,Object blockSources,Object dynamicSources,Object plan){
        if(!ENABLED)return;
        MCVulkanRTClient.LOG.info("OPTICAL_FRAME_INPUT sequence={} cameraSequence={} plan={} cameraToWorld={} projection={} request={}",
                sequence,cameraSequence,plan,cameraToWorld,projection,request);
        MCVulkanRTClient.LOG.info("OPTICAL_FRAME_INPUT_PUBLICATION sequence={} publication={}",sequence,publication);
        MCVulkanRTClient.LOG.info("OPTICAL_FRAME_INPUT_LIGHTS sequence={} blockSources={} dynamicSources={}",sequence,blockSources,dynamicSources);
        String description=String.valueOf(invariantInputs)+"|publication="+publicationPayloadString(publication)
                +"|block="+blockSources+"|dynamic="+dynamicSources+"|plan="+plan;
        String signature=hashString(description);
        FRAME_INVARIANTS.put(cameraSequence,signature);
        FRAME_INPUTS.put(cameraSequence,description);
        CAMERA_TRANSFORMS.put(cameraSequence,"cameraToWorld="+cameraToWorld+"|projection="+projection);
        LIGHTMAP_CAPTURE_STATES.put(cameraSequence,MinecraftLighting.diagnosticCaptureState());
        if(hostResponse instanceof top.ceroxe.rt.renderer.api.NativeLightingHostResponse value)
            HOST_RESPONSES.put(cameraSequence,value.values().clone());
        while(FRAME_INVARIANTS.size()>256)FRAME_INVARIANTS.remove(FRAME_INVARIANTS.keySet().iterator().next());
        while(FRAME_INPUTS.size()>256)FRAME_INPUTS.remove(FRAME_INPUTS.keySet().iterator().next());
        while(HOST_RESPONSES.size()>256)HOST_RESPONSES.remove(HOST_RESPONSES.keySet().iterator().next());
        while(CAMERA_TRANSFORMS.size()>256)CAMERA_TRANSFORMS.remove(CAMERA_TRANSFORMS.keySet().iterator().next());
        while(LIGHTMAP_CAPTURE_STATES.size()>256)LIGHTMAP_CAPTURE_STATES.remove(LIGHTMAP_CAPTURE_STATES.keySet().iterator().next());
        if(firstInvariantSignature==null){firstInvariantSignature=signature;firstInvariantDescription=description;}
        MCVulkanRTClient.LOG.info("OPTICAL_FRAME_INVARIANTS sequence={} cameraSequence={} signature={} baselineSignature={} matchesBaseline={} baselineInputs={} currentInputs={}",
                sequence,cameraSequence,signature,firstInvariantSignature,signature.equals(firstInvariantSignature),firstInvariantDescription,description);
    }

    private static String publicationPayloadString(Object value){
        if(!(value instanceof top.ceroxe.rt.renderer.api.NativeLightingPublication publication))return String.valueOf(value);
        var text=new StringBuilder().append(publication.instances()).append('|');
        for(var baseline:publication.baselines())text.append(baseline.meshId()).append(':').append(inputFloats(baseline.coordinates())).append('|');
        var lookup=publication.baselineLookup();
        text.append(lookup==null?"null":inputFloats(lookup)).append('|')
                .append(inputBytes(publication.applicationData()));
        var response=publication.hostResponse();
        if(response!=null)text.append('|').append(inputFloats(response.values()));
        return text.toString();
    }

    private static String hashString(String value){
        try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    public static void publicationPayload(long sequence,
            top.ceroxe.rt.renderer.api.NativeLightingPublication publication){
        if(!ENABLED)return;
        if(publication==null){MCVulkanRTClient.LOG.info("OPTICAL_PUBLICATION_PAYLOAD sequence={} publication=null",sequence);return;}
        var lookup=publication.baselineLookup();
        var appData=publication.applicationData();
        MCVulkanRTClient.LOG.info("OPTICAL_PUBLICATION_PAYLOAD sequence={} generation={} instances={} baselines={} lookup={} applicationData={}",
                sequence,publication.generation(),publication.instances(),publication.baselines().size(),
                inputFloats(lookup),inputBytes(appData));
        for(var baseline:publication.baselines())
            MCVulkanRTClient.LOG.info("OPTICAL_PUBLICATION_BASELINE sequence={} meshId={} {}",
                    sequence,baseline.meshId(),inputFloats(baseline.coordinates()));
    }

    public static String inputBytes(ByteBuffer input){
        if(!ENABLED)return "disabled";
        if(input==null)return "null";
        var bytes=input.duplicate();
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            digest.update(bytes);
            return "bytes="+input.remaining()+",sha256="+java.util.HexFormat.of().formatHex(digest.digest());
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    public static String inputFloats(float[] input){
        if(!ENABLED||input==null)return "null";
        var bytes=ByteBuffer.allocate(Math.multiplyExact(input.length,Float.BYTES)).order(ByteOrder.LITTLE_ENDIAN);
        for(float value:input)bytes.putInt(Float.floatToRawIntBits(value));
        bytes.flip();
        return "count="+input.length+",sha256="+inputHash(bytes)+",values="+java.util.Arrays.toString(input);
    }

    public static String floatArrayHash(float[] input){return input==null?"null":hashFloats(input);}

    private static String inputHash(ByteBuffer input){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            digest.update(input.duplicate());
            return java.util.HexFormat.of().formatHex(digest.digest());
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    static void receiverTrace(String stage, GlTexture texture,CameraFrame camera) {
        if (!ENABLED || texture == null) return;
        String meaning=switch(stage){
            case "01h-base-gain-weight" -> "rgba=baseGain.rgb,receiverWeight.a; -1=discarded";
            case "01i-final-gain-path" -> "rgba=finalGain.rgb,tracePath.a; -1=discarded-or-unused";
            case "01j-four-taps" -> "rgba=tapWeights.xyzw; -1=discarded,nonnegative=per-tap receiver weights";
            case "01k-support-ring" -> "rgba=directConfidence,indirectMass,specularMass,missing; -1=field-not-written";
            case "01l-anchor" -> "rgba=anchor.xy,ownerFlag,anchorSupport; all -1=not-applicable";
            default -> "rgba=shader trace payload; -1=sentinel";
        };
        MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_TRACE stage={} meaning={} {}",stage,meaning,stats("trace-"+stage,texture,frame));
        receiverTraceCsv(stage,texture,camera);
    }

    private static void receiverTraceCsv(String stage,GlTexture texture,CameraFrame camera){
        if(!TRACE_CAPTURE_ARMED)return;
        synchronized(EXPORTED_TRACE_STAGES){if(!EXPORTED_TRACE_STAGES.add(stage))return;}
        int width=texture.getWidth(0),height=texture.getHeight(0),n=Math.multiplyExact(Math.multiplyExact(width,height),4);
        if(width>1024||height>768){
            MCVulkanRTClient.LOG.warn("OPTICAL_RECEIVER_TRACE_CSV_SKIPPED stage={} extent={}x{} reason=diagnostic-readback-bound",stage,width,height);
            return;
        }
        var bytes=MemoryUtil.memAlloc(Math.multiplyExact(n,Float.BYTES));
        int previous=GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try{
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);
            GL45.glGetTextureSubImage(texture.glId(),0,0,0,0,width,height,1,GL11.GL_RGBA,GL11.GL_FLOAT,bytes);
            int error=GL11.glGetError();
            if(error!=GL11.GL_NO_ERROR){MCVulkanRTClient.LOG.error("OPTICAL_RECEIVER_TRACE_CSV_READ_FAILED stage={} glError=0x{}",stage,Integer.toHexString(error));return;}
            var values=bytes.order(ByteOrder.nativeOrder()).asFloatBuffer();
            var directory=net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("diagnostics");
            java.nio.file.Files.createDirectories(directory);
            var output=directory.resolve("optical-trace-"+stage+"-"+frame+"-"+System.currentTimeMillis()+".csv");
            try(var writer=java.nio.file.Files.newBufferedWriter(output,java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE)){
                writer.write("diagnosticFrame,cameraSequence,cameraX,cameraY,cameraZ,textureId,width,height,glX,glY,screenX,screenY,u,v,r,g,b,a\n");
                int x0=width/8,x1=width*7/8,y0=height/8,y1=height*7/8;
                for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
                    int i=(y*width+x)*4;float r=values.get(i),g=values.get(i+1),b=values.get(i+2),a=values.get(i+3);
                    if(r==-1f&&g==-1f&&b==-1f&&a==-1f)continue;
                    writer.write(frame+","+(camera==null?"missing":camera.sequence)+","+
                            (camera==null?"missing":camera.x())+","+(camera==null?"missing":camera.y())+","+(camera==null?"missing":camera.z())+","+
                            texture.glId()+","+width+","+height+","+x+","+y+","+x+","+(height-1-y)+","+
                            ((x+.5)/width)+","+((height-y-.5)/height)+","+r+","+g+","+b+","+a+"\n");
                }
            }
            MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_TRACE_CSV stage={} path={} extent={}x{} textureId={} bytes={}",
                    stage,output.toAbsolutePath(),width,height,texture.glId(),java.nio.file.Files.size(output));
            synchronized(EXPORTED_TRACE_STAGES){if(EXPORTED_TRACE_STAGES.size()>=5){TRACE_CAPTURE_ARMED=false;
                MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_TRACE_CAPTURE_COMPLETE diagnosticFrame={} stages={}",frame,EXPORTED_TRACE_STAGES);}}
        }catch(java.io.IOException failure){
            MCVulkanRTClient.LOG.error("OPTICAL_RECEIVER_TRACE_CSV_WRITE_FAILED stage={} reason={}",stage,failure.toString());
        }finally{
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,previous);
            MemoryUtil.memFree(bytes);
        }
    }

    public static void testIndirectSample(String stage, CameraFrame camera, int width, int height, float[] rgba,float[] receiver) {
        int n=Math.multiplyExact(Math.multiplyExact(width,height),4);
        if(!ENABLED||camera==null||rgba==null||rgba.length!=n||receiver==null||receiver.length!=n)return;
        String key="glass-subpixel";
        Previous baseline=TEST_BASELINES.get(key);
        Previous receiverBaseline=TEST_RECEIVER_BASELINES.get(key);
        String invariantSignature=FRAME_INVARIANTS.getOrDefault(camera.sequence,"missing");
        if(baseline==null||stage.equals("baseline")){
            TEST_BASELINES.put(key,new Previous(width,height,rgba.clone()));
            TEST_RECEIVER_BASELINES.put(key,new Previous(width,height,receiver.clone()));
            testBaselineInvariantSignature=invariantSignature;
            testBaselineCameraSequence=camera.sequence;
            float[] response=HOST_RESPONSES.get(camera.sequence);
            testBaselineHostResponse=response==null?null:response.clone();
            logSampleInputs(stage,camera.sequence);
            emitInvariantDiff(camera.sequence);
            MCVulkanRTClient.LOG.info("OPTICAL_TEST_TEXTURE stage={} cameraSeq={} field=INDIRECT_DIFFUSE extent={}x{} rgbaHash={} receiver=NORMAL_DISTANCE receiverRgbaHash={}",
                    stage,camera.sequence,width,height,hashFloats(rgba),hashFloats(receiver));
            MCVulkanRTClient.LOG.info("OPTICAL_TEST_SAMPLE stage={} cameraSeq={} camera=({},{},{}) extent={}x{} baseline=true field=INDIRECT_DIFFUSE receiver=NORMAL_DISTANCE invariantSignature={} matchesBaseline=true",
                    stage,camera.sequence,fmt(camera.x()),fmt(camera.y()),fmt(camera.z()),width,height,invariantSignature);
            return;
        }
        if(baseline.width!=width||baseline.height!=height||receiverBaseline==null
                ||receiverBaseline.width!=width||receiverBaseline.height!=height){
            MCVulkanRTClient.LOG.warn("OPTICAL_TEST_SAMPLE stage={} cameraSeq={} extent={}x{} baselineExtent={}x{} mismatch=true",
                    stage,camera.sequence,width,height,baseline.width,baseline.height);
            return;
        }
        int changed=0,minX=width,minY=height,maxX=-1,maxY=-1,maxAt=-1,receiverChanged=0,overlap=0;
        int darkToLit=0,litToDark=0,litToLit=0;
        int[] rgbChannelChanges=new int[3],receiverChannelChanges=new int[4];
        int receiverMinX=width,receiverMinY=height,receiverMaxX=-1,receiverMaxY=-1;double maxDelta=0,sumDelta=0,maxOverlapDelta=0;
        StringBuilder changes=new StringBuilder(),receiverOnlyChanges=new StringBuilder();float[] old=new float[4],oldReceiver=new float[4];
        for(int pixel=0;pixel<width*height;pixel++){
            int i=pixel*4;double pixelDelta=0;
            double oldPeak=0,newPeak=0;
            for(int c=0;c<3;c++){
                old[c]=baseline.values[i+c];
                double channelDelta=Math.abs((double)rgba[i+c]-old[c]);
                pixelDelta=Math.max(pixelDelta,channelDelta);
                if(channelDelta>1e-5)rgbChannelChanges[c]++;
                oldPeak=Math.max(oldPeak,old[c]);newPeak=Math.max(newPeak,rgba[i+c]);
            }
            old[3]=baseline.values[i+3];
            boolean fieldChanged=pixelDelta>1e-5;double receiverDelta=0;
            for(int c=0;c<4;c++){
                oldReceiver[c]=receiverBaseline.values[i+c];
                double channelDelta=Math.abs((double)receiver[i+c]-oldReceiver[c]);
                receiverDelta=Math.max(receiverDelta,channelDelta);
                if(channelDelta>1e-5)receiverChannelChanges[c]++;
            }
            int x=pixel%width,y=pixel/width;
            if(receiverDelta>1e-5){receiverChanged++;receiverMinX=Math.min(receiverMinX,x);receiverMaxX=Math.max(receiverMaxX,x);receiverMinY=Math.min(receiverMinY,y);receiverMaxY=Math.max(receiverMaxY,y);}
            if(receiverDelta>1e-5&&!fieldChanged){
                if(receiverOnlyChanges.length()>0)receiverOnlyChanges.append(';');
                receiverOnlyChanges.append(x).append(',').append(y).append(':').append(rgba(oldReceiver)).append("->").append(rgba(receiver,i));
            }
            if(!fieldChanged)continue;
            if(oldPeak<=1e-5&&newPeak>1e-5)darkToLit++;
            else if(oldPeak>1e-5&&newPeak<=1e-5)litToDark++;
            else litToLit++;
            if(receiverDelta>1e-5){overlap++;maxOverlapDelta=Math.max(maxOverlapDelta,receiverDelta);}
            changed++;minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);sumDelta+=pixelDelta;
            if(pixelDelta>maxDelta){maxDelta=pixelDelta;maxAt=pixel;}
            if(changes.length()>0)changes.append(';');
            changes.append(x).append(',').append(y).append(':').append(rgba(old)).append("->").append(rgba(rgba,i))
                    .append(" receiver=").append(rgba(oldReceiver)).append("->").append(rgba(receiver,i));
        }
        MCVulkanRTClient.LOG.info("OPTICAL_TEST_SAMPLE stage={} cameraSeq={} camera=({},{},{}) extent={}x{} baseline=initial invariantSignature={} baselineInvariantSignature={} matchesBaselineInputs={} fieldChangedRGB={}/{} fieldBounds={} meanChangedPeakDelta={} maxAt={} transition=darkToLit:{},litToDark:{},litToLit:{} rgbChannelChangedPixels=R:{},G:{},B:{} receiverChangedRGBA={}/{} receiverBounds={} receiverChannelChangedPixels=R:{},G:{},B:{},A:{} changedFieldReceiverOverlap={}/{} maxReceiverDeltaOnFieldChanges={}",
                stage,camera.sequence,fmt(camera.x()),fmt(camera.y()),fmt(camera.z()),width,height,invariantSignature,
                testBaselineInvariantSignature,invariantSignature.equals(testBaselineInvariantSignature),changed,width*height,
                changed==0?"empty":minX+","+minY+":"+maxX+","+maxY,fmt(changed==0?0:sumDelta/changed),
                maxAt<0?"none":maxAt%width+","+maxAt/width+":"+fmt(maxDelta),darkToLit,litToDark,litToLit,
                rgbChannelChanges[0],rgbChannelChanges[1],rgbChannelChanges[2],receiverChanged,width*height,
                receiverChanged==0?"empty":receiverMinX+","+receiverMinY+":"+receiverMaxX+","+receiverMaxY,
                receiverChannelChanges[0],receiverChannelChanges[1],receiverChannelChanges[2],receiverChannelChanges[3],
                overlap,changed,fmt(maxOverlapDelta));
        MCVulkanRTClient.LOG.info("OPTICAL_TEST_TEXTURE stage={} cameraSeq={} field=INDIRECT_DIFFUSE extent={}x{} rgbaHash={} baselineRgbaHash={} receiver=NORMAL_DISTANCE receiverRgbaHash={} baselineReceiverRgbaHash={}",
                stage,camera.sequence,width,height,hashFloats(rgba),hashFloats(baseline.values),hashFloats(receiver),hashFloats(receiverBaseline.values));
        logSampleInputs(stage,camera.sequence);
        emitChanges("glass-subpixel-"+stage,camera.sequence,changes);
        emitChanges("glass-subpixel-receiver-only-"+stage,camera.sequence,receiverOnlyChanges);
        emitHostResponseDelta(stage,camera.sequence);
        emitInvariantDiff(camera.sequence);
    }

    private static void logSampleInputs(String stage,long cameraSequence){
        String baseline=FRAME_INPUTS.get(testBaselineCameraSequence),current=FRAME_INPUTS.get(cameraSequence);
        MCVulkanRTClient.LOG.info("OPTICAL_SAMPLE_INPUTS stage={} baselineCameraSeq={} cameraSeq={} baselineTransform={} currentTransform={} baselineInvariant={} currentInvariant={} baselineHostResponse={} currentHostResponse={} baselineLightmapCapture={} currentLightmapCapture={}",
                stage,testBaselineCameraSequence,cameraSequence,CAMERA_TRANSFORMS.getOrDefault(testBaselineCameraSequence,"missing"),
                CAMERA_TRANSFORMS.getOrDefault(cameraSequence,"missing"),
                FRAME_INVARIANTS.getOrDefault(testBaselineCameraSequence,"missing"),
                FRAME_INVARIANTS.getOrDefault(cameraSequence,"missing"),
                hostResponseSummary(HOST_RESPONSES.get(testBaselineCameraSequence)),
                hostResponseSummary(HOST_RESPONSES.get(cameraSequence)),
                LIGHTMAP_CAPTURE_STATES.getOrDefault(testBaselineCameraSequence,"missing"),
                LIGHTMAP_CAPTURE_STATES.getOrDefault(cameraSequence,"missing"));
        if(baseline==null||current==null)return;
        var a=splitInputs(baseline);var b=splitInputs(current);
        for(String key:java.util.List.of("environment","fog","moon","rain","cameraMedia","sceneRevision","atlasRevision","lightRevision","sourceRevision","receiverLightRange","opticalRevision","opticalSections","diffuseRequested","encoding","blockLightBytes","dynamicLightBytes","hostResponse","opticalTriangleEmitters")){
            if(!java.util.Objects.equals(a.get(key),b.get(key)))MCVulkanRTClient.LOG.info("OPTICAL_SAMPLE_INPUT_FIELD stage={} baselineCameraSeq={} cameraSeq={} field={} baseline={} current={}",
                    stage,testBaselineCameraSequence,cameraSequence,key,summarizeInput(a.get(key)),summarizeInput(b.get(key)));
        }
    }

    private static String hostResponseSummary(float[] values){
        return values==null?"missing":inputFloats(values).split(",values=",2)[0];
    }

    public static void receiverAB(String stage,int x,int y,int width,int height,int fieldWidth,int fieldHeight,float peak,
            float[] receiver,int materialOffset,int onRgb,int offRgb,double[] expectedRgb,double[] residualRgb){
        if(!ENABLED)return;
        MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_AB_PIXEL stage={} xy={},{} extent={}x{} indirectPeak={} fieldTexelPosition={} materialRGBA={} onRGB=#{}, offRGB=#{}, expectedSingleTexelApproxRGB={}, residualCodeRGB={}",
                stage,x,y,width,height,fmt(peak),
                String.format(Locale.ROOT,"(%.6f,%.6f)",(x+.5)*fieldWidth/width,(y+.5)*fieldHeight/height),
                rgba(receiver,materialOffset),String.format(Locale.ROOT,"%06X",onRgb&0xFFFFFF),String.format(Locale.ROOT,"%06X",offRgb&0xFFFFFF),
                java.util.Arrays.toString(expectedRgb),java.util.Arrays.toString(residualRgb));
    }

    public static void receiverABSummary(String stage,int signal,int matched,int brighter,int controls,int stableWithin3,
            int[] residualBuckets,int[] channelMatched,int[] channelBrighter,int[] controlDeltaBuckets,
            String worstPixels,String reasonCounts){
        if(!ENABLED)return;
        MCVulkanRTClient.LOG.info("OPTICAL_RECEIVER_AB_SUMMARY stage={} signal={} formulaMatchedDiagnosticOnly={} brighter={} controls={} controlStableWithin3={} residualMaxCodeBuckets={} channelMatchedRGB={} channelBrighterRGB={} controlMaxDeltaBuckets={} worstPixels={} diagnostics={}",
                stage,signal,matched,brighter,controls,stableWithin3,java.util.Arrays.toString(residualBuckets),
                java.util.Arrays.toString(channelMatched),java.util.Arrays.toString(channelBrighter),
                java.util.Arrays.toString(controlDeltaBuckets),worstPixels,reasonCounts);
    }

    private static String stats(String key,GlTexture texture,long frameIndex) {
        int width=texture.getWidth(0),height=texture.getHeight(0),pixelsCount=Math.multiplyExact(width,height),n=Math.multiplyExact(pixelsCount,4);
        var bytes=MemoryUtil.memAlloc(Math.multiplyExact(n,Float.BYTES));
        var values=bytes.order(ByteOrder.nativeOrder()).asFloatBuffer();
        int previous=GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] packNames={0x0D05,0x0D02,0x0D03,0x0D04,0x806C,0x806B};
        int[] packValues=new int[packNames.length];
        for(int i=0;i<packNames.length;i++){packValues[i]=GL11.glGetInteger(packNames[i]);GL11.glPixelStorei(packNames[i],i==0?1:0);}
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);
            GL45.glGetTextureSubImage(texture.glId(),0,0,0,0,width,height,1,GL11.GL_RGBA,GL11.GL_FLOAT,bytes);
            int error=GL11.glGetError(); if(error!=GL11.GL_NO_ERROR)return "readbackError=0x"+Integer.toHexString(error);
            double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY,sum=0,sum2=0,delta=0,maxDelta=0;
            double[] channelSum=new double[4];double[] channelMin={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
            double[] channelMax={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
            int[] channelPositive=new int[4];int finite=0,nonzeroPixels=0,nan=0,minX=width,minY=height,maxX=-1,maxY=-1;
            int changed=0,changeMinX=width,changeMinY=height,changeMaxX=-1,changeMaxY=-1,maxDeltaPixel=-1;
            StringBuilder changes=new StringBuilder();double maxPixelDelta=0;float[] old=new float[4];
            var prior=PREVIOUS.get(key);boolean comparable=prior!=null&&prior.width==width&&prior.height==height&&prior.values.length==n;
            var current=new float[n];
            for(int pixel=0;pixel<pixelsCount;pixel++){
                boolean pixelNonzero=false;
                boolean pixelChanged=false;double pixelDelta=0;
                int i=pixel*4;
                for(int channel=0;channel<4;channel++){
                    i=pixel*4+channel;double v=values.get(i);current[i]=(float)v;
                    if(!Double.isFinite(v)){nan++;continue;}
                    if(channel<3){min=Math.min(min,v);max=Math.max(max,v);sum+=v;sum2+=v*v;finite++;}
                    channelSum[channel]+=v;
                    channelMin[channel]=Math.min(channelMin[channel],v);channelMax[channel]=Math.max(channelMax[channel],v);
                    if(v>1e-5)channelPositive[channel]++;
                    if(channel<3&&Math.abs(v)>1e-5)pixelNonzero=true;
                    if(comparable&&channel<3&&Float.isFinite(prior.values[i])){old[channel]=prior.values[i];double change=Math.abs(v-prior.values[i]);delta+=change;maxDelta=Math.max(maxDelta,change);pixelDelta=Math.max(pixelDelta,change);pixelChanged|=change>1e-5;}
                }
                if(pixelNonzero){nonzeroPixels++;int x=pixel%width,y=pixel/width;minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,y);maxY=Math.max(maxY,y);}
                if(pixelChanged){
                    int x=pixel%width,y=pixel/width;changed++;changeMinX=Math.min(changeMinX,x);changeMaxX=Math.max(changeMaxX,x);changeMinY=Math.min(changeMinY,y);changeMaxY=Math.max(changeMaxY,y);
                    if(pixelDelta>maxPixelDelta){maxPixelDelta=pixelDelta;maxDeltaPixel=pixel;}
                    if(changes.length()>0)changes.append(';');
                    changes.append(x).append(',').append(y).append(':').append(rgb(old)).append("->").append(rgb(current,i));
                }
            }
            PREVIOUS.put(key,new Previous(width,height,current));
            double mean=finite==0?0:sum/finite,variance=finite==0?0:Math.max(0,sum2/finite-mean*mean);
            String bounds=nonzeroPixels==0?"empty":minX+","+minY+":"+maxX+","+maxY;
            String summary=String.format(Locale.ROOT,"%dx%d rgbMin=%.6g rgbMax=%.6g rgbMean=%.6g rgbSd=%.6g rgbaMean=(%.5g,%.5g,%.5g,%.5g) rgbaRange=(%.5g:%.5g,%.5g:%.5g,%.5g:%.5g,%.5g:%.5g) rgbaPositive=(%d,%d,%d,%d)/%d rgbPixels=%d/%d rgbBounds=%s nan=%d temporalRGB_MAE=%s temporalRGB_Max=%s",
                     width,height,min,max,mean,Math.sqrt(variance),channelSum[0]/Math.max(1,pixelsCount),channelSum[1]/Math.max(1,pixelsCount),channelSum[2]/Math.max(1,pixelsCount),
                     channelSum[3]/Math.max(1,pixelsCount),channelMin[0],channelMax[0],channelMin[1],channelMax[1],channelMin[2],channelMax[2],channelMin[3],channelMax[3],
                     channelPositive[0],channelPositive[1],channelPositive[2],channelPositive[3],pixelsCount,nonzeroPixels,pixelsCount,bounds,nan,
                comparable?fmt(delta/Math.max(1,pixelsCount*3)):"first",comparable?fmt(maxDelta):"first");
            if(comparable){
                String changeBounds=changed==0?"empty":changeMinX+","+changeMinY+":"+changeMaxX+","+changeMaxY;
                summary+=" texelChanges="+changed+"/"+pixelsCount+" bounds="+changeBounds+" maxDeltaAt="
                        +(maxDeltaPixel<0?"none":maxDeltaPixel%width+","+maxDeltaPixel/width+":"+fmt(maxPixelDelta));
                emitChanges(key,frameIndex,changes);
            }
            return summary;
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,previous);
            for(int i=0;i<packNames.length;i++)GL11.glPixelStorei(packNames[i],packValues[i]);
            MemoryUtil.memFree(bytes);
        }
    }
    private static String rgb(float[] values){return String.format(Locale.ROOT,"(%.5g,%.5g,%.5g)",values[0],values[1],values[2]);}
    private static String rgb(float[] values,int offset){return String.format(Locale.ROOT,"(%.5g,%.5g,%.5g)",values[offset],values[offset+1],values[offset+2]);}
    private static String rgba(float[] values){return String.format(Locale.ROOT,"(%.5g,%.5g,%.5g,%.5g)",values[0],values[1],values[2],values[3]);}
    private static String rgba(float[] values,int offset){return String.format(Locale.ROOT,"(%.5g,%.5g,%.5g,%.5g)",values[offset],values[offset+1],values[offset+2],values[offset+3]);}
    private static void emitChanges(String key,long frameIndex,StringBuilder changes){
        final int chunkSize=3000;
        int endLimit=changes.length(),start=0,part=0;
        while(start<endLimit){
            int end=Math.min(start+chunkSize,endLimit);
            if(end<endLimit){int split=changes.lastIndexOf(";",end);if(split>start)end=split+1;}
            MCVulkanRTClient.LOG.info("OPTICAL_TEXEL_DELTA frame={} texture={} part={} data={}",frameIndex,key,part++,changes.substring(start,end));start=end;
        }
    }
    private static String hashFloats(float[] values){
        var bytes=ByteBuffer.allocate(Math.multiplyExact(values.length,Float.BYTES)).order(ByteOrder.LITTLE_ENDIAN);
        for(float value:values)bytes.putInt(Float.floatToRawIntBits(value));bytes.flip();
        return inputHash(bytes);
    }
    private static String hashInts(int[] values){
        var bytes=ByteBuffer.allocate(Math.multiplyExact(values.length,Integer.BYTES)).order(ByteOrder.LITTLE_ENDIAN);
        for(int value:values)bytes.putInt(value);bytes.flip();
        return inputHash(bytes);
    }
    private static void emitInvariantDiff(long cameraSequence){
        String baseline=FRAME_INPUTS.get(testBaselineCameraSequence),current=FRAME_INPUTS.get(cameraSequence);
        if(baseline==null||current==null){MCVulkanRTClient.LOG.warn("OPTICAL_INPUT_DIFF baselineCameraSeq={} cameraSeq={} available=false",testBaselineCameraSequence,cameraSequence);return;}
        var a=splitInputs(baseline);var b=splitInputs(current);int changed=0;
        for(var entry:a.entrySet())if(!java.util.Objects.equals(entry.getValue(),b.get(entry.getKey()))){
            changed++;MCVulkanRTClient.LOG.info("OPTICAL_INPUT_DIFF baselineCameraSeq={} cameraSeq={} field={} baseline={} current={}",testBaselineCameraSequence,cameraSequence,entry.getKey(),summarizeInput(entry.getValue()),summarizeInput(b.get(entry.getKey())));
        }
        for(var entry:b.entrySet())if(!a.containsKey(entry.getKey())){changed++;MCVulkanRTClient.LOG.info("OPTICAL_INPUT_DIFF baselineCameraSeq={} cameraSeq={} field={} baseline=<absent> current={}",testBaselineCameraSequence,cameraSequence,entry.getKey(),summarizeInput(entry.getValue()));}
        MCVulkanRTClient.LOG.info("OPTICAL_INPUT_DIFF_SUMMARY baselineCameraSeq={} cameraSeq={} changedFields={}",testBaselineCameraSequence,cameraSequence,changed);
    }
    private static java.util.Map<String,String> splitInputs(String description){
        var fields=new java.util.LinkedHashMap<String,String>();
        for(String item:description.split("\\|(?=[A-Za-z][A-Za-z0-9]*=)")){int equals=item.indexOf('=');if(equals>0)fields.put(item.substring(0,equals),item.substring(equals+1));}
        return fields;
    }
    private static String summarizeInput(String value){
        if(value==null)return "null";
        if(value.length()<=256)return value;
        return "chars="+value.length()+",sha256="+hashString(value)+",prefix="+value.substring(0,160);
    }
    private static void emitHostResponseDelta(String stage,long cameraSequence){
        if(testBaselineHostResponse==null){MCVulkanRTClient.LOG.warn("OPTICAL_HOST_RESPONSE_DELTA stage={} cameraSeq={} baselineAvailable=false",stage,cameraSequence);return;}
        float[] current=HOST_RESPONSES.get(cameraSequence);
        if(current==null){MCVulkanRTClient.LOG.warn("OPTICAL_HOST_RESPONSE_DELTA stage={} cameraSeq={} currentAvailable=false",stage,cameraSequence);return;}
        if(current.length!=testBaselineHostResponse.length){MCVulkanRTClient.LOG.warn("OPTICAL_HOST_RESPONSE_DELTA stage={} cameraSeq={} baselineCount={} currentCount={} mismatch=true",stage,cameraSequence,testBaselineHostResponse.length,current.length);return;}
        int changed=0;StringBuilder deltas=new StringBuilder();
        for(int i=0;i<current.length;i++){float before=testBaselineHostResponse[i],after=current[i];if(Float.floatToRawIntBits(before)==Float.floatToRawIntBits(after))continue;
            int texel=i/3,channel=i%3,x=texel%16,y=texel/16;changed++;if(deltas.length()>0)deltas.append(';');
            deltas.append(x).append(',').append(y).append('.').append("RGB".charAt(channel)).append(':').append(before).append("->").append(after);
        }
        MCVulkanRTClient.LOG.info("OPTICAL_HOST_RESPONSE_DELTA stage={} cameraSeq={} baselineCameraSeq={} count={} changedComponents={} baselineHash={} currentHash={}",stage,cameraSequence,testBaselineCameraSequence,current.length,changed,inputFloats(testBaselineHostResponse).split(",values=",2)[0],inputFloats(current).split(",values=",2)[0]);
        emitChanges("host-response-"+stage,cameraSequence,deltas);
    }
    private static String fmt(double value){return String.format(Locale.ROOT,"%.4f",value);}
}
