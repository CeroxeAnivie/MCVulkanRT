package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.opengl.GlTexture;
import org.joml.Vector4f;
import top.ceroxe.rt.renderer.api.LightingFrameLease;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** GPU-first shadow-mask delivery and native-color composition, with scoped CPU fallback. */
public final class ShadowPresenter implements AutoCloseable {
    private static boolean omitSpecularForComparison;

    public static void omitSpecularForComparison(boolean omit) {
        omitSpecularForComparison = omit;
    }
    private static final boolean SPECULAR_DIAGNOSTIC=Boolean.getBoolean("mcvulkanrt.debugSpecularPlane")
            && !Boolean.getBoolean("mcvulkanrt.visibleAcceptance") && !Boolean.getBoolean("mcvulkanrt.visibleMotionDemo");
    public static final NativeLightingPlan.Encoding LIGHTING_ENCODING=Boolean.getBoolean("mcvulkanrt.compactLightingGain")
            ?NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8:NativeLightingPlan.Encoding.HDR_FLOAT16;
    private static final boolean FLOAT_GAIN=LIGHTING_ENCODING==NativeLightingPlan.Encoding.HDR_FLOAT16;
    public static final boolean SUPPORTS_OPTICAL_DIFFUSE=FLOAT_GAIN&&!SPECULAR_DIAGNOSTIC;
    private static final RenderPipeline[] PIPELINES=compositePipelines();
    private static RenderPipeline[] compositePipelines(){
        var pipelines=new RenderPipeline[32];
        for(int key=0;key<pipelines.length;key++){
            boolean specular=(key&1)!=0,penumbra=(key&2)!=0,opticalDiffuse=(key&4)!=0;
            boolean reconstruction=(key&8)!=0;
            boolean mineralOnly=(key&16)!=0;
            if(mineralOnly && (opticalDiffuse || SPECULAR_DIAGNOSTIC)) continue;
            if(!opticalDiffuse||(SUPPORTS_OPTICAL_DIFFUSE&&!reconstruction))
                pipelines[key]=compositePipeline(specular,penumbra,opticalDiffuse,reconstruction,mineralOnly);
        }
        return pipelines;
    }
    private static RenderPipeline compositePipeline(boolean specular,boolean penumbra,boolean opticalDiffuse,boolean reconstruction,boolean mineralOnly){
        var bindings=BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("NativeSampler")
                .withUniform("Fog", UniformType.UNIFORM_BUFFER).withUniform("OpticalFrame", UniformType.UNIFORM_BUFFER);
        if(reconstruction)bindings.withSampler("ReconstructionSampler");
        if(specular)bindings.withSampler("SpecularSampler");
        if(penumbra)bindings.withSampler("PenumbraSampler");
        if(opticalDiffuse)bindings.withSampler("IndirectSampler").withSampler("ReceiverPlaneSampler");
        if(opticalDiffuse || mineralOnly)bindings.withSampler("ReceiverMaterialSampler");
        var pipeline=RenderPipeline.builder();
        if(mineralOnly)pipeline.withShaderDefine("MINERAL_RECEIVER");
        return pipeline
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt", "pipeline/terrain_shadow"+(specular?"_specular":"")
                    +(penumbra?"_penumbra":"")+(opticalDiffuse?"_optical_diffuse":"")+(reconstruction?"_reconstructed":"")+(mineralOnly?"_mineral":"")))
            .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/screenquad"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/terrain_shadow"))
            .withShaderDefine("DEBUG_SPECULAR",SPECULAR_DIAGNOSTIC?1:0)
            .withShaderDefine("SHADOW_RECONSTRUCTION",reconstruction?1:0).withShaderDefine("FLOAT_GAIN",FLOAT_GAIN?1:0)
            .withShaderDefine("DIRECTIONAL_SPECULAR",specular?1:0).withBindGroupLayout(bindings.build())
            .withShaderDefine("SUN_PENUMBRA",penumbra?1:0)
            .withShaderDefine("OPTICAL_DIFFUSE",opticalDiffuse?1:0)
            .withColorTargetState(new ColorTargetState(Optional.empty(),
                    GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    }
    private static final RenderPipeline SPATIAL_PIPELINE=reconstructionPipeline(false);
    private static final RenderPipeline MOTION_PIPELINE=reconstructionPipeline(true);
    private static RenderPipeline reconstructionPipeline(boolean motion) {
        return RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt",motion?"pipeline/shadow_reconstruct_motion":"pipeline/shadow_reconstruct"))
            .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/screenquad"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/shadow_reconstruct"))
            .withShaderDefine("SHADOW_MOTION",motion?1:0).withShaderDefine("FLOAT_GAIN",FLOAT_GAIN?1:0)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("HistorySampler").withUniform("ShadowMotion",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER).build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    }
    private GpuTexture mask;
    private GpuTextureView maskView;
    private GpuTexture specular;
    private GpuTextureView specularView;
    private boolean specularValid;
    private GpuTexture penumbra;
    private GpuTextureView penumbraView;
    private boolean penumbraValid;
    private GpuTexture dielectric;
    private GpuTextureView dielectricView;
    private GpuTexture dielectricRefinement;
    private GpuTextureView dielectricRefinementView;
    private GpuTexture indirect,receiverDistance;
    private GpuTextureView indirectView,receiverDistanceView;
    private boolean indirectValid;
    private final OpticalReceiverReconstruction opticalReconstruction=new OpticalReceiverReconstruction();
    private GpuTexture reconstruction;
    private GpuTextureView reconstructionView;
    private boolean reconstructionDirty=true;
    private boolean useReconstruction,useMotion;
    private GpuTexture history;
    private GpuTextureView historyView;
    private CameraFrame currentCamera,historyCamera;
    private boolean motionValid;
    private long historyNanos;
    private final ByteBuffer motionData=ByteBuffer.allocateDirect(80).order(java.nio.ByteOrder.nativeOrder());

    /** Called for the exact RT/native-depth pair, after successful scene preparation. */
    public void frameCamera(CameraFrame camera,boolean compatible) {
        currentCamera=camera;
        motionValid=compatible && historyCamera!=null;
    }
    public void resetMotionHistory() { historyCamera=null;motionValid=false;historyNanos=0; }
    private void writeMotion() {
        var transform=new org.joml.Matrix4d();
        if(motionValid) transform=ShadowMotion.previousFromCurrent(currentCamera,historyCamera);
        motionData.clear();
        for(int c=0;c<4;c++)for(int r=0;r<4;r++)motionData.putFloat((float)transform.get(c,r));
        long now=System.nanoTime();
        float correction=historyNanos==0?.025f:(float)Math.clamp((now-historyNanos)*8e-9,.002,.15);
        motionData.putFloat(motionValid?1:0).putFloat(correction).putFloat(0).putFloat(0).flip();
        historyNanos=now;
    }
    private GpuTexture nativeColor;
    private GpuTextureView nativeView;
    private LightingFrameCopy gpu;
    private Boolean reportedBarrier;


    public void enableGpu() {
        if (gpu == null) gpu = new LightingFrameCopy();
    }
    public void retire() { }
    public void prepareFrame(int width, int height) {
        enableGpu();
        // On creation and resize, allocate the GL targets while the native worker prepares
        // the same frame. Present still validates the actual lease and raster target.
        prepareMask(width, height);
    }
    public boolean present(LightingFrameLease lease) {
        LiquidMedia.clearDielectricRadiance(dielectricView);
        try(lease) {
        var frame = lease.frame();
        if(frame.encoding()!=LIGHTING_ENCODING)throw new IllegalArgumentException("Lighting plane encoding differs from its composite pipeline");
        if (!prepareMask(frame.width(), frame.height())) return false;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        specularValid=penumbraValid=indirectValid=false;
        boolean hasSpecular=false,hasPenumbra=false,hasDielectric=false,hasRefinement=false;
        boolean hasIndirect=false,hasReceiverDistance=false;
        for(var plane:frame.planes()){
            hasSpecular|=plane.signal()==NativeLightingPlan.Signal.DIRECTIONAL_SPECULAR;
            hasPenumbra|=plane.signal()==NativeLightingPlan.Signal.SUN_SHADOW_PENUMBRA||plane.signal()==NativeLightingPlan.Signal.DIRECT_SHADOW_CONTOURS;
            hasDielectric|=plane.signal()==NativeLightingPlan.Signal.DIELECTRIC_RADIANCE;
            hasRefinement|=plane.signal()==NativeLightingPlan.Signal.DIELECTRIC_REFINEMENT;
            hasIndirect|=plane.signal()==NativeLightingPlan.Signal.INDIRECT_DIFFUSE;
            hasReceiverDistance|=plane.signal()==NativeLightingPlan.Signal.NORMAL_DISTANCE;
        }
        if(hasSpecular&&specular==null){
            specular=RenderSystem.getDevice().createTexture(()->"MCVulkanRT directional highlights",
                GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,frame.width(),frame.height(),1,1);
            specularView=RenderSystem.getDevice().createTextureView(specular);
        }
        if(hasPenumbra&&penumbra==null){
            penumbra=RenderSystem.getDevice().createTexture(()->"MCVulkanRT sun shadow width",
                GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,frame.width(),frame.height(),1,1);
            penumbraView=RenderSystem.getDevice().createTextureView(penumbra);
        }
        if(hasDielectric&&dielectric==null){
            dielectric=RenderSystem.getDevice().createTexture(()->"MCVulkanRT dielectric radiance",
                GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA32_FLOAT,frame.width(),frame.height(),1,1);
            dielectricView=RenderSystem.getDevice().createTextureView(dielectric);
        }
        boolean copyRefinement=hasDielectric&&hasRefinement&&currentCamera!=null
                &&(frame.width()!=currentCamera.width||frame.height()!=currentCamera.height);
        if(copyRefinement&&dielectricRefinement==null){
            var device=RenderSystem.getDevice();
            dielectricRefinement=device.createTexture(()->"MCVulkanRT dielectric refinement",
                GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA32_FLOAT,frame.width(),frame.height(),1,1);
            dielectricRefinementView=device.createTextureView(dielectricRefinement);
        }
        boolean copyIndirect=SUPPORTS_OPTICAL_DIFFUSE&&currentCamera!=null&&hasIndirect&&hasReceiverDistance;
        if(copyIndirect&&indirect==null){
            int usage=GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING;
            var device=RenderSystem.getDevice();
            indirect=device.createTexture(()->"MCVulkanRT optical diffuse",usage,GpuFormat.RGBA16_FLOAT,frame.width(),frame.height(),1,1);
            indirectView=device.createTextureView(indirect);
            receiverDistance=device.createTexture(()->"MCVulkanRT optical receiver distance",usage,GpuFormat.RGBA32_FLOAT,frame.width(),frame.height(),1,1);
            receiverDistanceView=device.createTextureView(receiverDistance);
        }
        gpu.copy(lease,((GlTexture)mask).glId(),hasSpecular?((GlTexture)specular).glId():0,
                hasPenumbra?((GlTexture)penumbra).glId():0,hasDielectric?((GlTexture)dielectric).glId():0,
                copyRefinement?((GlTexture)dielectricRefinement).glId():0,
                copyIndirect?((GlTexture)indirect).glId():0,copyIndirect?((GlTexture)receiverDistance).glId():0);
        if(hasDielectric&&DielectricProbe.ENABLED)
            LiquidMedia.probeDielectricRadiance(frame.sequence(),frame.sceneRevision(),currentCamera,dielectricView,
                    copyRefinement?dielectricRefinementView:null);
        specularValid=hasSpecular;
        penumbraValid=hasPenumbra;
        indirectValid=copyIndirect;
        reconstructionDirty=true;
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.externalCopy",started);
        var probe=LiquidMedia.activeProbe(currentCamera);
        var observed=probe==null?null:Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture();
        if(probe!=null)probe.image("01-before-rt-lighting",observed);
        boolean presented=composite();
        if(probe!=null)probe.image("02-after-rt-lighting",observed);
        if(presented&&hasDielectric)LiquidMedia.publishDielectricRadiance(currentCamera,dielectricView,
                copyRefinement?dielectricRefinementView:null);
        return presented;
        }
    }

    public boolean present(ByteBuffer rgba, int width, int height) {
        LiquidMedia.clearDielectricRadiance(dielectricView);
        specularValid=penumbraValid=indirectValid=false;
        if(FLOAT_GAIN)throw new IllegalArgumentException("Byte lighting input requires the compact gain pipeline");
        if (!prepareMask(width, height)) return false;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba.remaining() != bytes) throw new IllegalArgumentException("Invalid RT frame size");
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var mapped = encoder.transientMemory().allocateStaging(bytes, 4, GpuBuffer.USAGE_COPY_SRC)) {
            mapped.data().put(rgba.duplicate());
            encoder.copyBufferToTexture(mapped.slice(), 0, 0, width, height, mask, 0, 0, width, height, 0, 0);
        }
        reconstructionDirty=true;
        return composite();
    }

    private boolean prepareMask(int width, int height) {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var texture = target.getColorTexture();
        if (texture == null || texture.isClosed() || texture.getFormat() != GpuFormat.RGBA8_UNORM
                || width <= 0 || height <= 0 || width > texture.getWidth(0) || height > texture.getHeight(0)
                || target.getDepthTextureView() == null) return false;
        boolean reconstructionEnabled=top.ceroxe.mcvulkanrt.RenderSettings.SHADOW_RECONSTRUCTION.enabled();
        boolean motionEnabled=reconstructionEnabled&&top.ceroxe.mcvulkanrt.RenderSettings.SHADOW_MOTION.enabled();
        if (mask == null || mask.getWidth(0) != width || mask.getHeight(0) != height
                ||useReconstruction!=reconstructionEnabled||useMotion!=motionEnabled) {
            closeMask();
            useReconstruction=reconstructionEnabled;
            useMotion=motionEnabled;
            mask = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT shadow mask",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, FLOAT_GAIN?GpuFormat.RGBA16_FLOAT:GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            maskView = RenderSystem.getDevice().createTextureView(mask);
            if(useReconstruction) {
                reconstruction=RenderSystem.getDevice().createTexture(()->"MCVulkanRT coarse shadow reconstruction",
                        GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,width,height,1,1);
                reconstructionView=RenderSystem.getDevice().createTextureView(reconstruction);
                if(useMotion) {
                    history=RenderSystem.getDevice().createTexture(()->"MCVulkanRT previous shadow geometry",
                        GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,width,height,1,1);
                    historyView=RenderSystem.getDevice().createTextureView(history);
                }
            }
            reconstructionDirty=true;
        }
        return true;
    }

    private boolean composite() {
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        LiquidMedia.camera(currentCamera);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        boolean useIndirect=indirectValid&&currentCamera.width==target.width&&currentCamera.height==target.height;
        WorldFrameCapture.signal("01a-direct-gain",mask);
        if(penumbraValid)WorldFrameCapture.signal("01b-contour",penumbra);
        if(useIndirect)WorldFrameCapture.signal("01c-normal-distance",receiverDistance);
        if(useIndirect&&TerrainDiffuseReceiver.current()==null)
            throw new IllegalStateException("Optical irradiance frame lacks a full-resolution raster receiver");
        var probe=DielectricProbe.ENABLED?LiquidMedia.activeProbe(currentCamera):null;
        boolean stageImages=probe!=null&&probe.capturesImages();
        if(useIndirect&&!stageImages){historyCamera=null;historyNanos=0;}
        if(useReconstruction && reconstructionDirty && (!useIndirect||stageImages)) {
            long reconstructionStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            writeMotion();
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(motionValid?"delivery.shadowMotionEnabled":"delivery.shadowMotionReset",1);
            if(useMotion) {
                var swap=reconstruction;reconstruction=history;history=swap;
                var swapView=reconstructionView;reconstructionView=historyView;historyView=swapView;
            }
            var motionUniform=encoder.transientMemory().uploadGpu(motionData,256,GpuBuffer.USAGE_UNIFORM);
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT coarse shadow edge analysis",reconstructionView,Optional.empty())) {
                pass.setPipeline(useMotion?MOTION_PIPELINE:SPATIAL_PIPELINE);
                var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                pass.bindTexture("InSampler",maskView,sampler);
                pass.bindTexture("DepthSampler",target.getDepthTextureView(),sampler);
                pass.bindTexture("HistorySampler",useMotion?historyView:maskView,sampler);
                pass.setUniform("ShadowMotion",motionUniform);
                pass.draw(3,1,0,0);
            }
            reconstructionDirty=false;
            historyCamera=currentCamera;
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.shadowReconstruction",reconstructionStarted);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("delivery.reconstructedShadowPixels",(long)mask.getWidth(0)*mask.getHeight(0));
        }
        boolean barrier=canCompositeInPlace(target.getColorTexture());
        if(reportedBarrier==null||reportedBarrier!=barrier){MCVulkanRTClient.LOG.info("NATIVE_COMPOSITE_PATH: samePixelBarrier={}, fullColorCopy={}",barrier,!barrier);reportedBarrier=barrier;}
        if (!barrier&&(nativeColor == null || nativeColor.getWidth(0) != target.width || nativeColor.getHeight(0) != target.height)) {
            closeNative();
            nativeColor = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT native color snapshot",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
                    target.width, target.height, 1, 1);
            nativeView = RenderSystem.getDevice().createTextureView(nativeColor);
        }
        var cameraUniform = opticalReconstruction.cameraUniform(encoder, currentCamera);
        if(useIndirect){
            opticalReconstruction.prepare(encoder,cameraUniform,receiverDistanceView);
            WorldFrameCapture.signal("01d-receiver-plane",opticalReconstruction.planes().texture());
        }
        if(barrier){
            // The full-screen triangle reads NativeSampler ONLY at the pixel it writes.
            // ARB_texture_barrier permits exactly one same-texel read/write per invocation.
            nativeColorBarrier();
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("delivery.inPlaceComposites",1);
        }else{
            long copyStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            encoder.copyTextureToTexture(target.getColorTexture(), nativeColor, 0, 0, 0, 0, 0, target.width, target.height);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.nativeColorCopy",copyStarted);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("delivery.nativeColorCopiedBytes",4L*target.width*target.height);
        }
        boolean useSpecular=specularValid&&!omitSpecularForComparison;
        var input=barrier?target.getColorTextureView():nativeView;
        if(stageImages){
            probe.image("lighting-raw-gain",mask);
            probe.lightingPlane("lighting-raw-gain",mask,false);
            if(penumbraValid)probe.lightingPlane("lighting-directional-edges",penumbra,false);
            probe.lightingPlane("lighting-raster-depth",target.getDepthTexture(),true);
            if(useIndirect){
                probe.image("lighting-raw-indirect",indirect);
                probe.lightingPlane("lighting-raw-indirect",indirect,false);
                probe.lightingPlane("lighting-rt-receiver",opticalReconstruction.planes().texture(),false);
            }
            try(var comparison=RenderSystem.getDevice().createTexture(()->"MCVulkanRT lighting probe comparison",
                    GpuTexture.USAGE_RENDER_ATTACHMENT,GpuFormat.RGBA8_UNORM,target.width,target.height,1,1);
                var comparisonView=RenderSystem.getDevice().createTextureView(comparison)){
                drawLighting(encoder,target,comparisonView,input,false,null,cameraUniform);
                probe.image("lighting-gain-without-optical-plane",comparison);
                if(useIndirect){
                    try(var zero=RenderSystem.getDevice().createTexture(()->"MCVulkanRT lighting probe zero indirect",
                            GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST,
                            GpuFormat.RGBA16_FLOAT,indirect.getWidth(0),indirect.getHeight(0),1,1);
                        var zeroView=RenderSystem.getDevice().createTextureView(zero)){
                        encoder.clearColorTexture(zero,new Vector4f());
                        drawLighting(encoder,target,comparisonView,input,false,zeroView,cameraUniform);
                        probe.image("lighting-gain-only",comparison);
                        if(useSpecular){
                            drawLighting(encoder,target,comparisonView,input,true,zeroView,cameraUniform);
                            probe.image("lighting-gain-and-specular",comparison);
                        }
                    }
                    drawLighting(encoder,target,comparisonView,input,false,indirectView,cameraUniform);
                    probe.image("lighting-gain-and-indirect",comparison);
                }else if(useSpecular){
                    drawLighting(encoder,target,comparisonView,input,true,null,cameraUniform);
                    probe.image("lighting-gain-and-specular",comparison);
                }
            }
            // Debug draws may read the main color texture after the original barrier.
            if(barrier)nativeColorBarrier();
        }
        drawLighting(encoder,target,target.getColorTextureView(),input,useSpecular,useIndirect?indirectView:null,cameraUniform);
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.compositeInclusive",started);}
    }

    private void drawLighting(CommandEncoder encoder, RenderTarget target, GpuTextureView output, GpuTextureView input,
            boolean useSpecular, GpuTextureView opticalDiffuse, GpuBufferSlice cameraUniform) {
        try (var pass = encoder.createRenderPass(() -> "MCVulkanRT native terrain lighting", output, Optional.empty())) {
            boolean reconstruction=useReconstruction&&opticalDiffuse==null;
            boolean mineralOnly=!SPECULAR_DIAGNOSTIC && opticalDiffuse==null && TerrainDiffuseReceiver.needsMineralReceiver() && TerrainDiffuseReceiver.current()!=null;
            pass.setPipeline(PIPELINES[(useSpecular?1:0)|(penumbraValid?2:0)|(opticalDiffuse!=null?4:0)|(reconstruction?8:0)|(mineralOnly?16:0)]);
            pass.setUniform("Fog", RenderSystem.getShaderFog());
            pass.setUniform("OpticalFrame", cameraUniform);
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler", maskView, sampler);
            pass.bindTexture("DepthSampler", target.getDepthTextureView(), sampler);
            pass.bindTexture("NativeSampler", input, sampler);
            if(reconstruction)pass.bindTexture("ReconstructionSampler",reconstructionView,sampler);
            if(useSpecular)pass.bindTexture("SpecularSampler",specularView,sampler);
            if(penumbraValid)pass.bindTexture("PenumbraSampler",penumbraView,sampler);
            if(opticalDiffuse!=null){
                pass.bindTexture("IndirectSampler",opticalDiffuse,sampler);
                pass.bindTexture("ReceiverPlaneSampler",opticalReconstruction.planes(),sampler);
            }
            if(opticalDiffuse!=null || mineralOnly)pass.bindTexture("ReceiverMaterialSampler",TerrainDiffuseReceiver.current(),sampler);
            pass.draw(3, 1, 0, 0);
        }
    }
    static boolean canCompositeInPlace(GpuTexture color){
        if(!(color instanceof GlTexture)||Boolean.getBoolean("mcvulkanrt.forceNativeColorCopy"))return false;
        var caps=org.lwjgl.opengl.GL.getCapabilities();return caps.OpenGL45||caps.GL_ARB_texture_barrier;
    }
    public static void nativeColorBarrier(){
        if(org.lwjgl.opengl.GL.getCapabilities().OpenGL45)org.lwjgl.opengl.GL45.glTextureBarrier();
        else org.lwjgl.opengl.ARBTextureBarrier.glTextureBarrier();
    }

    @Override public void close() {
        if (gpu != null) { gpu.close(); gpu = null; }
        closeMask();
        closeNative();
    }

    private void closeNative() {
        if (nativeView != null) { nativeView.close(); nativeView = null; }
        if (nativeColor != null) { nativeColor.close(); nativeColor = null; }
    }

    private void closeMask() {
        specularValid=penumbraValid=indirectValid=false;
        opticalReconstruction.close();
        if(receiverDistanceView!=null){receiverDistanceView.close();receiverDistanceView=null;}
        if(receiverDistance!=null){receiverDistance.close();receiverDistance=null;}
        if(indirectView!=null){indirectView.close();indirectView=null;}
        if(indirect!=null){indirect.close();indirect=null;}
        LiquidMedia.clearDielectricRadiance(dielectricView);
        if(dielectricRefinementView!=null){dielectricRefinementView.close();dielectricRefinementView=null;}
        if(dielectricRefinement!=null){dielectricRefinement.close();dielectricRefinement=null;}
        if(dielectricView!=null){dielectricView.close();dielectricView=null;}
        if(dielectric!=null){dielectric.close();dielectric=null;}
        if(penumbraView!=null){penumbraView.close();penumbraView=null;}
        if(penumbra!=null){penumbra.close();penumbra=null;}
        if(specularView!=null){specularView.close();specularView=null;}
        if(specular!=null){specular.close();specular=null;}
        resetMotionHistory();
        if(historyView!=null){historyView.close();historyView=null;}
        if(history!=null){history.close();history=null;}
        if(reconstructionView!=null){reconstructionView.close();reconstructionView=null;}
        if(reconstruction!=null){reconstruction.close();reconstruction=null;}
        if (maskView != null) { maskView.close(); maskView = null; }
        if (mask != null) { mask.close(); mask = null; }
    }
}
