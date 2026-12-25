package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.textures.GpuTexture;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** One render-thread request captures one base frame; ordinary play never reads pixels back. */
public final class WorldFrameCapture {
    private static final boolean PHOTON_ONLY = Boolean.getBoolean("mcvulkanrt.capturePhotonOnly");
    private static final boolean GRASS = Boolean.getBoolean("mcvulkanrt.grassStill") && Boolean.getBoolean("mcvulkanrt.debugReceiverTrace");
    private static final boolean PBR_DIAGNOSTICS = Boolean.getBoolean("mcvulkanrt.tracePbrReceiver");
    static final boolean FIELD = Boolean.getBoolean("mcvulkanrt.traceWorldOcclusion");
    private static final int EVENT_ROWS = Integer.getInteger("mcvulkanrt.tracePhotonRows",0);
    private static final boolean OPTICAL_COMPARISON = System.getProperty("mcvulkanrt.opticalMotionCapture") != null;
    static final boolean WATER = PHOTON_ONLY && Boolean.getBoolean("mcvulkanrt.debugWaterPhotonPath");
    private static final boolean BANK_MOTION = Boolean.getBoolean("mcvulkanrt.waterBankMotion") || Boolean.getBoolean("mcvulkanrt.waterBankWalk");
    private static final int[] REGION = region(System.getProperty("mcvulkanrt.photonRegion", ""), WATER);
    private static Path pending, active, awaitingDisplay;
    private static final String LIGHTING_SERIES=System.getProperty("mcvulkanrt.lightingSeries","");
    private static final boolean SETTLED_CAPTURE=Boolean.getBoolean("mcvulkanrt.captureSettledLighting");
    private static final int SERIES_LIMIT=Math.clamp(Integer.getInteger("mcvulkanrt.lightingSeriesFrames",32),1,96);
    private static int seriesFrame;
    // Begin only on delivered frames. Limit automatic capture to a small, explicit ROI.
    static void delivered(CameraFrame camera,long sequence,long generation,long revision,long attributes,boolean reused){
        if(SETTLED_CAPTURE){
            if(active==null)return;
        }else{
            if(LIGHTING_SERIES.isBlank()||active!=null||seriesFrame>=SERIES_LIMIT)return;
            if(REGION.length!=4||(long)REGION[2]*REGION[3]>131072L)throw new IllegalArgumentException("Lighting series needs a bounded photonRegion");
            active=Path.of(LIGHTING_SERIES).resolve("frame-"+(++seriesFrame)+"-"+camera.sequence);
            scene("01-opaque-raster");
        }
        var client=Minecraft.getInstance();
        var blocks=new StringBuilder();
        var base=net.minecraft.core.BlockPos.containing(camera.x(),camera.y(),camera.z());
        for(int dy=0;dy>=-12;dy--)for(int dz=-6;dz<=6;dz++)for(int dx=-6;dx<=6;dx++){
            var p=base.offset(dx,dy,dz);
            var state=client.level.getBlockState(p);
            if(state.isAir())continue;
            blocks.append(p.toShortString()).append('\t').append(state).append('\t')
                    .append(client.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,p.above())).append('\t')
                    .append(client.level.getBrightness(net.minecraft.world.level.LightLayer.SKY,p.above())).append('\n');
        }
        try{
            if(SETTLED_CAPTURE){
                var response=MinecraftLighting.hostResponse();
                java.nio.file.Files.writeString(active.resolve("host-response.txt"),MinecraftLighting.diagnosticCaptureState()+"\n"
                        +(response==null?"absent":java.util.Arrays.toString(response.values())));
                var lightmap=client.gameRenderer.lightmap().texture();
                DielectricProbe.writeImage(active,"01-vanilla-lightmap",lightmap);
            }
            java.nio.file.Files.writeString(active.resolve("scene.tsv"),"camera\tnative\tgeneration\tscene\tattributes\treused\n"
                    +camera.sequence+"\t"+sequence+"\t"+generation+"\t"+revision+"\t"+attributes+"\t"+reused+"\n"
                    +"xyz\tstate\tblockAbove\tskyAbove\n"+blocks);
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        signal("01v-material",TerrainDiffuseReceiver.current()==null?null:TerrainDiffuseReceiver.current().texture());
        signal("01m-receiver-displacement",TerrainDiffuseReceiver.motion()==null?null:TerrainDiffuseReceiver.motion().texture());
    }
    private WorldFrameCapture() {}
    static int[] region(String value,boolean water){
        if(value.isBlank()&&!water)return new int[0];
        int[] r=java.util.Arrays.stream(value.split(",",-1)).map(String::trim).mapToInt(Integer::parseInt).toArray();
        if(r.length!=4||r[0]<0||r[1]<0||r[2]<1||r[3]<1||water&&(r[2]>256||r[3]>256))
            throw new IllegalArgumentException("Expected photonRegion=x,y,width,height (water trace maximum 256x256)");
        return r;
    }
    static int[] map(int[] r,int w,int h,int tw,int th,boolean top){
        if((long)r[0]+r[2]>w||(long)r[1]+r[3]>h)throw new IllegalArgumentException("Photon ROI outside viewport");
        int x=(int)((long)r[0]*tw/w),y=(int)((long)r[1]*th/h);
        int right=(int)Math.ceilDiv((long)(r[0]+r[2])*tw,w),bottom=(int)Math.ceilDiv((long)(r[1]+r[3])*th,h);
        return new int[]{x,top?y:th-bottom,right-x,bottom-y};
    }
    private static int glY(GpuTexture t){return t.getHeight(0)-REGION[1]-REGION[3];}
    public static void request(Path directory) { pending = directory; }
    static void begin() { active = pending; pending = null; awaitingDisplay = null; }
    public static void end() { active = null; }
    static boolean tracesWaterPath(){return WATER && active!=null;}
    static boolean grassFrame(){return GRASS && active!=null;}
    public static void display(com.mojang.blaze3d.textures.GpuTextureView color) {
        if (awaitingDisplay == null) return;
        var directory=awaitingDisplay;
        awaitingDisplay=null;
        if(REGION.length==0)DielectricProbe.writeImage(directory,"14-display-input",color.texture());
        else DielectricProbe.writeImage(directory,"14-display-input",color.texture(),REGION[0],glY(color.texture()),REGION[2],REGION[3]);
    }
    static void scene(String stage) {
        if (active == null) return;
        if (PHOTON_ONLY && !WATER && !stage.equals("01-opaque-raster") && !stage.equals("13-world-final")) return;
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (REGION.length!=0 && stage.equals("01-opaque-raster")){
            map(REGION,target.width,target.height,target.width,target.height,false);
            DielectricProbe.writePlane(active,stage+"-depth",target.getDepthTexture(),true,REGION[0],glY(target.getDepthTexture()),REGION[2],REGION[3]);
        }
        texture(stage,target.getColorTexture());
        if (stage.equals("01-opaque-raster") || stage.equals("13-world-final")) {
            if (!PHOTON_ONLY && REGION.length==0) DielectricProbe.writePlane(active,stage+"-depth",target.getDepthTexture(),true);
            if(!PHOTON_ONLY && stage.equals("13-world-final")){
                if(REGION.length!=0)interfaceDepth(stage+"-depth",target.getDepthTexture());
                if(!BANK_MOTION)awaitingDisplay=active;
            }
            if(stage.equals("01-opaque-raster")) {
                var c=TerrainBridge.cameraFrame();
                try { java.nio.file.Files.createDirectories(active);
                    java.nio.file.Files.writeString(active.resolve("camera.json"),"{\"sequence\":"+c.sequence+",\"extent\":["+c.width+","+c.height+"],\"roi\":"+java.util.Arrays.toString(REGION)+",\"viewToWorld\":"+java.util.Arrays.toString(c.cameraToWorld())+",\"projection\":"+java.util.Arrays.toString(c.projection())+"}"); }
                catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
            }
        }
    }
    static void interfaceDepth(String stage, GpuTexture depth) {
        if(active==null || depth==null || PHOTON_ONLY&&!WATER)return;
        if(BANK_MOTION && stage.equals("13-world-final-depth"))return;
        if(WATER&&stage.equals("08-fill-depth")){
            int x=Math.max(0,REGION[0]-64),right=Math.min(depth.getWidth(0),REGION[0]+REGION[2]+64);
            DielectricProbe.writePlane(active,"08-depth-column",depth,true,x,0,right-x,depth.getHeight(0)-REGION[1]);
        }
        if(REGION.length==0)DielectricProbe.writePlane(active,stage,depth,true);
        else DielectricProbe.writePlane(active,stage,depth,true,REGION[0],glY(depth),REGION[2],REGION[3]);
    }
    static void texture(String stage, GpuTexture texture) {
        if(BANK_MOTION && !(stage.equals("07-after-absorption") || stage.equals("08-before-dielectric")
                || stage.equals("09-after-dielectric") || stage.equals("09a-interface-coverage")
                || stage.equals("10-after-water") || stage.equals("13-world-final")))return;
        if (active!=null && texture!=null && REGION.length!=0) {
            if (stage.equals("13-world-final") || stage.equals("01-opaque-raster") || stage.equals("02-rt-light")
                    || ((!PHOTON_ONLY || WATER) && texture.getWidth(0)==TerrainBridge.cameraFrame().width
                        && texture.getHeight(0)==TerrainBridge.cameraFrame().height))
                DielectricProbe.writeImage(active,stage,texture,REGION[0],glY(texture),REGION[2],REGION[3]);
            return;
        }
        if (active != null && texture != null && (!PHOTON_ONLY || stage.equals("13-world-final"))) DielectricProbe.writeImage(active, stage, texture);
    }
    static boolean requested() { return active != null; }
    static void casterSubmissions(CharSequence boxes){
        if(active==null || boxes==null || !(PBR_DIAGNOSTICS||FIELD))return;
        try { java.nio.file.Files.writeString(active.resolve("01-feature-bounds.txt"),boxes); }
        catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    static void sourceRecords(CharSequence sources){
        if(active==null || !(PBR_DIAGNOSTICS||FIELD))return;
        try { java.nio.file.Files.writeString(active.resolve("01-light-sources.txt"),sources); }
        catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    static void featureOwners(CharSequence materials,java.nio.ByteBuffer cells){
        if(active==null || !(FIELD||PBR_DIAGNOSTICS) || materials==null)return;
        try {
            java.nio.file.Files.writeString(active.resolve("01-feature-materials.txt"),materials);
            try(var output=java.nio.channels.FileChannel.open(active.resolve("01-feature-owners.bin"),
                    java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)){
                while(cells.hasRemaining())output.write(cells);
            }
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    static void projectedFeatures(java.nio.ByteBuffer data){
        if(active==null || !(FIELD || PBR_DIAGNOSTICS && Boolean.getBoolean("mcvulkanrt.captureDirectReplay")))return;
        try(var output=java.nio.channels.FileChannel.open(active.resolve("01-feature-projection.bin"),
                java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)){
            var bytes=data.duplicate();while(bytes.hasRemaining())output.write(bytes);
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
    }
    // Explicitly bounded light-space readback, bottom row first, two physical
    // layers. The header is 20 float UBO values, then x,y,size,draws as ints.
    static void casterField(java.nio.ByteBuffer uniforms,int texture,int side,int draws,int filter,LocalCasterField local,int lampDepth,int lampFilter){
        if(!FIELD||active==null)return;
        int size=Math.min(side,Integer.getInteger("mcvulkanrt.fieldTraceSize",2048));
        if(size<=0||size>4096)throw new IllegalArgumentException("Invalid field trace extent");
        int start=(side-size)/2;
        var bytes=org.lwjgl.system.MemoryUtil.memAlloc(96+size*size*8);
        try(var output=java.nio.channels.FileChannel.open(active.resolve("01-field.bin"),
                java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)){
            bytes.put(uniforms.duplicate().flip()).putInt(start).putInt(start).putInt(size).putInt(draws);
            org.lwjgl.opengl.GL45C.glGetTextureSubImage(texture,0,start,start,0,size,size,2,
                    org.lwjgl.opengl.GL45C.GL_DEPTH_COMPONENT,org.lwjgl.opengl.GL45C.GL_FLOAT,bytes);
            bytes.rewind();
            while(bytes.hasRemaining())output.write(bytes);
            bytes.clear();
            org.lwjgl.opengl.GL45C.glGetTextureSubImage(filter,0,start,start,0,size,size,2,
                    org.lwjgl.opengl.GL45C.GL_RGBA,org.lwjgl.opengl.GL45C.GL_UNSIGNED_BYTE,bytes);
            writeField("01-sky-filter.bin",bytes.limit(size*size*8));
            writeField("01-grid.bin",ReceiverLightGrid.pack(local.lights(),local));
            int width=3*local.faceSize(),height=2*local.faceSize();
            var page=org.lwjgl.system.MemoryUtil.memAlloc(width*height*6+4);
            try(var stream=java.nio.channels.FileChannel.open(active.resolve("01-lamps.bin"),
                    java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)){
                for(var light:local.lights()){
                    int layer=local.slot(light);if(layer<0)continue;
                    page.clear().putInt(layer);
                    org.lwjgl.opengl.GL45C.glGetTextureSubImage(lampDepth,0,0,0,layer,width,height,1,
                            org.lwjgl.opengl.GL45C.GL_DEPTH_COMPONENT,org.lwjgl.opengl.GL45C.GL_UNSIGNED_SHORT,page);
                    page.position(4+width*height*2);
                    org.lwjgl.opengl.GL45C.glGetTextureSubImage(lampFilter,0,0,0,layer,width,height,1,
                            org.lwjgl.opengl.GL45C.GL_RGBA,org.lwjgl.opengl.GL45C.GL_UNSIGNED_BYTE,page);
                    page.rewind();while(page.hasRemaining())stream.write(page);
                }
            }finally{org.lwjgl.system.MemoryUtil.memFree(page);}
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        finally{org.lwjgl.system.MemoryUtil.memFree(bytes);}
    }
    private static void writeField(String file,java.nio.ByteBuffer data)throws java.io.IOException{
        try(var output=java.nio.channels.FileChannel.open(active.resolve(file),java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE,java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)){
            while(data.hasRemaining())output.write(data);
        }
    }
    static void directReplay(java.nio.ByteBuffer frame,GpuTexture refinement) {
        if(active==null || !(FIELD || PBR_DIAGNOSTICS && Boolean.getBoolean("mcvulkanrt.captureDirectReplay")))return;
        try(var output=java.nio.channels.FileChannel.open(active.resolve("01-optical-frame.bin"),
                java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            var bytes=frame.duplicate().rewind();
            while(bytes.hasRemaining())output.write(bytes);
        } catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        if(refinement!=null)DielectricProbe.writePlane(active,"01-refinement",refinement,false,0,0,
                refinement.getWidth(0),refinement.getHeight(0));
    }
    static void emitterCells(GpuTexture texture) {
        if(active==null || !PBR_DIAGNOSTICS)return;
        DielectricProbe.writePlane(active,"01-emitter-cells",texture,false,0,0,texture.getWidth(0),texture.getHeight(0));
    }
    static boolean opticalComparison() { return (GRASS || OPTICAL_COMPARISON) && active != null; }
    static void signal(String stage, GpuTexture texture) {
        if (active==null || texture==null)return;
        if(BANK_MOTION && !stage.startsWith("08b-") && !stage.startsWith("08c-"))return;
        if((SETTLED_CAPTURE||!LIGHTING_SERIES.isBlank()||GRASS||PBR_DIAGNOSTICS||FIELD&&!stage.equals("01a-direct-gain")) && REGION.length!=0){
            if(!stage.startsWith("01")&&!stage.startsWith("02"))return;
            var c=TerrainBridge.cameraFrame();
            boolean top=stage.matches("01[a-g]-.*");
            int[] r=map(REGION,c.width,c.height,texture.getWidth(0),texture.getHeight(0),top);
            if(PBR_DIAGNOSTICS && EVENT_ROWS>0 && stage.equals("01a-direct-gain")){
                if(EVENT_ROWS>r[1])throw new IllegalArgumentException("Trace storage overlaps lighting ROI");
                DielectricProbe.writePlane(active,"01-native-events",texture,false,0,0,texture.getWidth(0),EVENT_ROWS);
            }
            MCVulkanRTClient.LOG.info("WORLD_PLANE cameraSeq={} stage={} topFirst={} extent={}x{} readRect={}",c.sequence,stage,top,texture.getWidth(0),texture.getHeight(0),java.util.Arrays.toString(r));
            DielectricProbe.writePlane(active,stage,texture,false,r[0],r[1],r[2],r[3]);
        }else if(WATER){
            // RT planes start at the top; GL raster attachments start at the bottom. The packed
            // atlas is not spatial: the shader reports the decoded value for the actual lane.
            if(stage.startsWith("08c-"))return;
            var c=TerrainBridge.cameraFrame();
            if(stage.equals("02a-albedo-raw")){
                int x=Math.max(0,REGION[0]-64),right=Math.min(c.width,REGION[0]+REGION[2]+64);
                DielectricProbe.writePlane(active,"02-material-column",texture,false,x,0,right-x,c.height-REGION[1]);
            }
            boolean top=stage.startsWith("08b-")||stage.matches("01[a-g]-.*");
            int[] r=map(REGION,c.width,c.height,texture.getWidth(0),texture.getHeight(0),top);
            MCVulkanRTClient.LOG.info("WATER_PLANE cameraSeq={} stage={} topFirst={} extent={}x{} readRect={}",c.sequence,stage,top,texture.getWidth(0),texture.getHeight(0),java.util.Arrays.toString(r));
            DielectricProbe.writePlane(active,stage,texture,false,r[0],r[1],r[2],r[3]);
        }else if(REGION.length!=0){
            if(stage.equals("01a-direct-gain") || (!PHOTON_ONLY && (stage.startsWith("08b-") || stage.startsWith("08c-"))) || stage.startsWith("01-opaque-raster-grass-"))DielectricProbe.writePlane(active,stage,texture,false);
            else if(!PHOTON_ONLY && stage.equals("01g-receiver-identity")){
                var camera=TerrainBridge.cameraFrame();
                int[] r=map(REGION,camera.width,camera.height,texture.getWidth(0),texture.getHeight(0),true);
                DielectricProbe.writePlane(active,stage,texture,false,r[0],r[1],r[2],r[3]);
            }else if (stage.startsWith("01h-") || stage.startsWith("01i-") || stage.startsWith("01j-") || stage.startsWith("01k-") || stage.startsWith("01l-") || stage.startsWith("01m-") || stage.equals("02a-albedo-raw"))
                DielectricProbe.writePlane(active,stage,texture,false,REGION[0],glY(texture),REGION[2],REGION[3]);
        }else if(!PHOTON_ONLY || stage.equals("01a-direct-gain")) DielectricProbe.writePlane(active,stage,texture,false);
    }
}
