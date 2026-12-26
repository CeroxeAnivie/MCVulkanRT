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
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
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
import static top.ceroxe.rt.renderer.api.NativeLightingPlan.Signal.*;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** GPU-first shadow-mask delivery and native-color composition, with scoped CPU fallback. */
public final class ShadowPresenter implements AutoCloseable {
    private static boolean omitSpecularForComparison;

    public static void omitSpecularForComparison(boolean omit) {
        omitSpecularForComparison = omit;
    }
    private static final boolean SPECULAR_DIAGNOSTIC=Boolean.getBoolean("mcvulkanrt.debugSpecularPlane")
            && !Boolean.getBoolean("mcvulkanrt.visibleAcceptance") && !Boolean.getBoolean("mcvulkanrt.visibleMotionDemo");
    public static final NativeLightingPlan.Encoding LIGHTING_ENCODING=top.ceroxe.mcvulkanrt.RenderSettings.COMPACT_LIGHTING.startedEnabled()
            ?NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8:NativeLightingPlan.Encoding.HDR_FLOAT16;
    private static final boolean FLOAT_GAIN=LIGHTING_ENCODING==NativeLightingPlan.Encoding.HDR_FLOAT16;
    public static final boolean SUPPORTS_RECEIVER=!SPECULAR_DIAGNOSTIC;
    public static final boolean SUPPORTS_OPTICAL_DIFFUSE=FLOAT_GAIN&&SUPPORTS_RECEIVER;
    private static final RenderPipeline[] PIPELINES=compositePipelines();
    private static final RenderPipeline[] INLINE_RECEIVER_PIPELINES=inlineReceiverPipelines();
    private static RenderPipeline[] compositePipelines(){
        var pipelines=new RenderPipeline[32];
        for(int key=0;key<pipelines.length;key++){
            boolean specular=(key&1)!=0,penumbra=(key&2)!=0,opticalDiffuse=(key&4)!=0;
            boolean mineralOnly=(key&8)!=0;
            boolean identity=(key&16)!=0;
            if(identity&&!opticalDiffuse)continue;
            if(mineralOnly && (opticalDiffuse || SPECULAR_DIAGNOSTIC)) continue;
            if(!opticalDiffuse||SUPPORTS_RECEIVER)
                pipelines[key]=compositePipeline(specular,penumbra,opticalDiffuse,mineralOnly,0,false,false,identity);
        }
        return pipelines;
    }
    private static RenderPipeline[] inlineReceiverPipelines(){
        var pipelines=new RenderPipeline[4];
        if(SUPPORTS_RECEIVER)for(int key=0;key<pipelines.length;key++)
            pipelines[key]=compositePipeline((key&1)!=0,(key&2)!=0,true,false,0,true,false,false);
        return pipelines;
    }
    private static final RenderPipeline[] COVERAGE_PIPELINES=new RenderPipeline[32];
    private static final RenderPipeline[] INLINE_COVERAGE_PIPELINES=new RenderPipeline[4];
    private static RenderPipeline coveragePipeline(int key,boolean inlineReceiver){
        var pipelines=inlineReceiver?INLINE_COVERAGE_PIPELINES:COVERAGE_PIPELINES;
        int index=inlineReceiver?key&3:key;
        var p=pipelines[index];
        if(p==null){
            boolean specular=(key&1)!=0,penumbra=(key&2)!=0,opticalDiffuse=(key&4)!=0;
            p=pipelines[index]=compositePipeline(specular,penumbra,opticalDiffuse,(key&8)!=0,0,inlineReceiver,true,(key&16)!=0);
        }
        return p;
    }
    private static RenderPipeline compositePipeline(boolean specular,boolean penumbra,boolean opticalDiffuse,boolean mineralOnly,int trace,boolean inlineReceiver,boolean layers,boolean identity){
        var bindings=BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("NativeSampler")
                .withSampler("DirectRefinementSampler")
                .withUniform("Fog", UniformType.UNIFORM_BUFFER).withUniform("OpticalFrame", UniformType.UNIFORM_BUFFER);
        if(specular)bindings.withSampler("SpecularSampler");
        if(penumbra)bindings.withSampler("PenumbraSampler");
        if(opticalDiffuse)bindings.withSampler("IndirectSampler")
                .withSampler(inlineReceiver?"ReceiverDistanceSampler":"ReceiverPlaneSampler");
        if(opticalDiffuse || layers)bindings.withSampler("ReceiverMotionSampler");
        if(opticalDiffuse || mineralOnly || layers)bindings.withSampler("ReceiverMaterialSampler");
        var pipeline=RenderPipeline.builder();
        if(identity){
            bindings.withSampler("ReceiverIdentitySampler");
            pipeline.withShaderDefine("RECEIVER_IDENTITY");
        }
        if(layers)pipeline.withShaderDefine("CUTOUT_LAYERS");
        if(trace!=0)pipeline.withShaderDefine("RECEIVER_TRACE",trace);
        if(mineralOnly)pipeline.withShaderDefine("MINERAL_RECEIVER");
        if(inlineReceiver)pipeline.withShaderDefine("INLINE_RECEIVER_PLANE");
        return pipeline
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt", "pipeline/terrain_shadow"+(specular?"_specular":"")
                    +(penumbra?"_penumbra":"")+(opticalDiffuse?"_optical_diffuse":"")+(mineralOnly?"_mineral":"")+(trace==0?"":"_trace"+trace)+(inlineReceiver?"_inline_receiver":"")
                    +(layers?"_layers":"")+(identity?"_identity":"")))
            .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt",layers?"core/cutout_tiles":"core/screenquad"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/terrain_shadow"))
            .withShaderDefine("DEBUG_SPECULAR",SPECULAR_DIAGNOSTIC?1:0)
            .withShaderDefine("FLOAT_GAIN",FLOAT_GAIN?1:0)
            .withShaderDefine("DIRECTIONAL_SPECULAR",specular?1:0).withBindGroupLayout(bindings.build())
            .withShaderDefine("SUN_PENUMBRA",penumbra?1:0)
            .withShaderDefine("OPTICAL_DIFFUSE",opticalDiffuse?1:0)
            .withColorTargetState(new ColorTargetState(Optional.empty(),
                    trace==0?GpuFormat.RGBA8_UNORM:ReceiverTrace.FORMAT, trace==0?ColorTargetState.WRITE_COLOR:ColorTargetState.WRITE_ALL))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    }
    /** Compile the steady-state GL programs while the benchmark's unmeasured warmup is active. */
    public static void precompileSteadyPipelines() {
        var device=RenderSystem.getDevice();
        for(var pipeline:PIPELINES)if(pipeline!=null)device.precompilePipeline(pipeline);
        for(var pipeline:INLINE_RECEIVER_PIPELINES)if(pipeline!=null)device.precompilePipeline(pipeline);
    }
    private GpuTexture mask,specular,penumbra,directRefinement,indirect,receiverDistance;
    private GpuTextureView maskView,specularView,penumbraView,dielectricView,dielectricRefinementView,
            directRefinementView,indirectView,receiverDistanceView,receiverIdentityView;
    private boolean specularValid,penumbraValid,directRefinementValid,indirectValid,receiverValid,identityValid;
    private final OpticalReceiverReconstruction opticalReconstruction=new OpticalReceiverReconstruction();
    private CameraFrame currentCamera;
    private long evidenceSequence,evidenceGeneration,evidenceRevision,evidenceAttributes;
    private static final boolean TRACE_DRAWS=Boolean.getBoolean("mcvulkanrt.traceLightingDraws");
    private int tracedDraws;

    /** Called for the exact RT/native-depth pair, after successful scene preparation. */
    public void frameCamera(CameraFrame camera){currentCamera=camera;}
    private GpuTexture nativeColor;
    private GpuTextureView nativeView;
    private LightingFrameCopy gpu;
    private Boolean reportedBarrier;
    private record TextureTarget(GpuTexture texture,GpuTextureView view) implements AutoCloseable {
        @Override public void close(){try{view.close();}finally{texture.close();}}
    }
    private static TextureTarget textureTarget(String name,GpuFormat format,int usage,int width,int height){
        var texture=RenderSystem.getDevice().createTexture(()->"MCVulkanRT "+name,usage,format,width,height,1,1);
        try{
            if(format==GpuFormat.RGBA32_UINT)LightingFrameCopy.configureIdentity(((GlTexture)texture).glId());
            return new TextureTarget(texture,RenderSystem.getDevice().createTextureView(texture));
        }
        catch(RuntimeException|Error failure){texture.close();throw failure;}
    }


    public void enableGpu() {
        if (gpu == null) gpu = new LightingFrameCopy(()->receiverIdentityView==null?0:((GlTexture)receiverIdentityView.texture()).glId());
    }
    public void retire() {if(gpu!=null)gpu.drainCompletions();}
    private void invalidateEvidence(){
        specularValid=penumbraValid=indirectValid=receiverValid=identityValid=directRefinementValid=false;
        LiquidMedia.clearDielectricRadiance(dielectricView);
    }
    public void prepareFrame(int width, int height) {
        invalidateEvidence();
        enableGpu();
        retire();
        // On creation and resize, allocate the GL targets while the native worker prepares
        // the same frame. Present still validates the actual lease and raster target.
        if(validExtent(width,height)&&!matches(maskView,width,height))stageMask(width,height);
    }

    static boolean matches(GpuTextureView view,int width,int height){
        return view!=null&&!view.isClosed()&&!view.texture().isClosed()
                &&view.getWidth(0)==width&&view.getHeight(0)==height;
    }
    private static boolean matchesRaster(CameraFrame camera){
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        return camera!=null && camera.width==target.width && camera.height==target.height
                && matches(target.getDepthTextureView(),camera.width,camera.height)
                && matches(target.getColorTextureView(),camera.width,camera.height)
                && target.getColorTexture().getFormat()==GpuFormat.RGBA8_UNORM;
    }

    public boolean present(LightingFrameLease lease) {
        boolean presented=false;
        try(lease) {
        invalidateEvidence();
        var frame = lease.frame();
        if(!matchesRaster(currentCamera))return false;
        if(frame.encoding()!=LIGHTING_ENCODING)
            throw new IllegalArgumentException("Lighting frame metadata differs from the composite pipeline");
        int received=LightingFrameCopy.validateLayout(frame);
        boolean copyIdentity=has(received,RECEIVER_IDENTITY);
        if(copyIdentity&&(!SUPPORTS_RECEIVER||frame.width()==currentCamera.width&&frame.height()==currentCamera.height))
            throw new IllegalArgumentException("Receiver identity requires a non-inline receiver grid");
        if(!prepareTargets(frame.width(),frame.height(),received))return false;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        boolean hasSpecular=has(received,DIRECTIONAL_SPECULAR);
        boolean hasPenumbra=has(received,SUN_SHADOW_PENUMBRA)||has(received,DIRECT_SHADOW_CONTOURS);
        boolean hasDielectric=has(received,DIELECTRIC_RADIANCE);
        boolean hasDirectRefinement=has(received,DIRECT_GAIN_REFINEMENT);
        boolean hasReceiverDistance=has(received,NORMAL_DISTANCE),hasIndirect=has(received,INDIRECT_DIFFUSE);
        boolean copyRefinement=has(received,DIELECTRIC_REFINEMENT);
        boolean copyReceiver=SUPPORTS_RECEIVER&&hasReceiverDistance;
        boolean copyIndirect=copyReceiver&&hasIndirect;
        if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("native-output-frame",
                "sequence",frame.sequence(),"generation",frame.generation(),"sceneRevision",frame.sceneRevision(),
                "attributeGeneration",frame.attributeGeneration(),"extent",frame.width()+"x"+frame.height(),
                "encoding",frame.encoding(),"clock",frame.clock(),"adapterLuid",Long.toUnsignedString(frame.adapterLuid()),
                "fenceHandle",Long.toUnsignedString(frame.fenceHandle()),"readyValue",frame.readyValue(),
                "completionValue",frame.completionValue(),"planes",frame.planes(),
                "hasIndirect",hasIndirect,"hasReceiverDistance",hasReceiverDistance,
                "copyIndirect",copyIndirect,"presentCameraSequence",currentCamera==null?"null":currentCamera.sequence,
                "presentExtent",frame.width()+"x"+frame.height());
        enableGpu();
        gpu.copy(lease,((GlTexture)mask).glId(),hasSpecular?((GlTexture)specular).glId():0,
                hasPenumbra?((GlTexture)penumbra).glId():0,hasDielectric?((GlTexture)dielectricView.texture()).glId():0,
                copyRefinement?((GlTexture)dielectricRefinementView.texture()).glId():0,
                copyIndirect?((GlTexture)indirect).glId():0,copyReceiver?((GlTexture)receiverDistance).glId():0,
                hasDirectRefinement?((GlTexture)directRefinement).glId():0);
        evidenceSequence=frame.sequence();evidenceGeneration=frame.generation();evidenceRevision=frame.sceneRevision();
        evidenceAttributes=frame.attributeGeneration();
        identityValid=copyIdentity;
        directRefinementValid=hasDirectRefinement;
        if(hasDielectric&&DielectricProbe.ENABLED)
            LiquidMedia.probeDielectricRadiance(frame.sequence(),frame.sceneRevision(),currentCamera,dielectricView,
                    copyRefinement?dielectricRefinementView:null);
        specularValid=hasSpecular;
        penumbraValid=hasPenumbra;
        indirectValid=copyIndirect;
        receiverValid=copyReceiver;
        if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.lighting("present", frame.width(), frame.height(), copyIndirect, hasReceiverDistance,
                false, false, currentCamera, (GlTexture)mask, copyIndirect?(GlTexture)indirect:null,
                copyReceiver?(GlTexture)receiverDistance:null);
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.externalCopy",started);
        var probe=LiquidMedia.activeProbe(currentCamera);
        var observed=probe==null?null:Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture();
        if(probe!=null)probe.image("01-before-rt-lighting",observed);
        presented=composite();
        if(probe!=null)probe.image("02-after-rt-lighting",observed);
        if(presented&&hasDielectric)LiquidMedia.publishDielectricRadiance(currentCamera,dielectricView,
                copyRefinement?dielectricRefinementView:null);
        return presented;
        }catch(RuntimeException|Error failure){presented=false;throw failure;}
        finally{if(!presented)invalidateEvidence();}
    }

    public boolean present(ByteBuffer rgba, int width, int height) {
        invalidateEvidence();
        if(FLOAT_GAIN)throw new IllegalArgumentException("Byte lighting input requires the compact gain pipeline");
        if(!matchesRaster(currentCamera)||!prepareTargets(width,height,1<<DIRECT_GAIN.ordinal()))return false;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba.remaining() != bytes) throw new IllegalArgumentException("Invalid RT frame size");
        evidenceSequence=evidenceGeneration=evidenceRevision=evidenceAttributes=0;
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var mapped = encoder.transientMemory().allocateStaging(bytes, 4, GpuBuffer.USAGE_COPY_SRC)) {
            mapped.data().put(rgba.duplicate());
            encoder.copyBufferToTexture(mapped.slice(), 0, 0, width, height, mask, 0, 0, width, height, 0, 0);
        }
        return composite();
    }

    private static boolean validExtent(int width,int height){
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        return width>0&&height>0&&width<=target.width&&height<=target.height;
    }
    private static boolean has(int bits,NativeLightingPlan.Signal signal){return (bits&(1<<signal.ordinal()))!=0;}
    private static final NativeLightingPlan.Signal[] SIGNALS=NativeLightingPlan.Signal.values();
    private TextureTarget[] targets=new TextureTarget[SIGNALS.length];
    private TextureTarget stagedMask;
    private static TextureTarget allocate(NativeLightingPlan.Signal signal,int width,int height){
        int usage=GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING;
        if(signal==DIELECTRIC_RADIANCE)usage|=GpuTexture.USAGE_COPY_SRC;
        var format=switch(signal){
            case DIRECT_GAIN -> FLOAT_GAIN?GpuFormat.RGBA16_FLOAT:GpuFormat.RGBA8_UNORM;
            case RECEIVER_IDENTITY -> GpuFormat.RGBA32_UINT;
            case DIRECTIONAL_SPECULAR,SUN_SHADOW_PENUMBRA,DIRECT_SHADOW_CONTOURS,INDIRECT_DIFFUSE -> GpuFormat.RGBA16_FLOAT;
            case DIELECTRIC_RADIANCE,DIELECTRIC_REFINEMENT,DIRECT_GAIN_REFINEMENT,NORMAL_DISTANCE -> GpuFormat.RGBA32_FLOAT;
            default -> throw new IllegalArgumentException("Unsupported lighting target: "+signal);
        };
        return textureTarget(signal.name(),format,usage,width,height);
    }
    private void stageMask(int width,int height){
        if(stagedMask!=null&&matches(stagedMask.view(),width,height))return;
        if(stagedMask!=null){stagedMask.close();stagedMask=null;}
        try{stagedMask=allocate(DIRECT_GAIN,width,height);}
        catch(RuntimeException failure){MCVulkanRTClient.LOG.debug("Lighting mask allocation deferred until delivery",failure);}
    }
    private GpuTextureView view(NativeLightingPlan.Signal signal){
        var target=targets[signal.ordinal()];return target==null?null:target.view();
    }
    private static GpuTexture texture(GpuTextureView view){return view==null?null:view.texture();}
    private void bindTargets(){
        maskView=view(DIRECT_GAIN);mask=texture(maskView);
        specularView=view(DIRECTIONAL_SPECULAR);specular=texture(specularView);
        penumbraView=view(SUN_SHADOW_PENUMBRA);penumbra=texture(penumbraView);
        dielectricView=view(DIELECTRIC_RADIANCE);dielectricRefinementView=view(DIELECTRIC_REFINEMENT);
        directRefinementView=view(DIRECT_GAIN_REFINEMENT);directRefinement=texture(directRefinementView);
        indirectView=view(INDIRECT_DIFFUSE);indirect=texture(indirectView);
        receiverDistanceView=view(NORMAL_DISTANCE);receiverDistance=texture(receiverDistanceView);
        receiverIdentityView=view(RECEIVER_IDENTITY);
    }
    private boolean prepareTargets(int width,int height,int required){
        if(!validExtent(width,height))return false;
        if(has(required,DIRECT_SHADOW_CONTOURS))required=(required&~(1<<DIRECT_SHADOW_CONTOURS.ordinal()))|(1<<SUN_SHADOW_PENUMBRA.ordinal());
        if(!SUPPORTS_RECEIVER)required&=~((1<<NORMAL_DISTANCE.ordinal())|(1<<INDIRECT_DIFFUSE.ordinal()));
        if(stagedMask!=null&&(!matches(stagedMask.view(),width,height)||matches(maskView,width,height))){
            stagedMask.close();stagedMask=null;
        }
        TextureTarget[] next=null;
        try{
            for(var signal:SIGNALS){
                int i=signal.ordinal();var existing=targets[i];
                boolean needed=has(required,signal);
                if(existing==null?!needed:matches(existing.view(),width,height))continue;
                if(next==null)next=targets.clone();
                if(signal==DIRECT_GAIN&&stagedMask!=null){next[i]=stagedMask;stagedMask=null;}
                else next[i]=needed?allocate(signal,width,height):null;
            }
        }catch(RuntimeException|Error failure){
            if(next!=null)closeReplaced(next,targets);
            if(failure instanceof Error error)throw error;
            MCVulkanRTClient.LOG.warn("Unable to allocate lighting planes at {}x{}; skipping frame",width,height,failure);
            return false;
        }
        if(next!=null){
            var previous=targets;targets=next;bindTargets();closeReplaced(previous,next);
        }
        return true;
    }
    private static void closeReplaced(TextureTarget[] old,TextureTarget[] current){
        for(int i=0;i<old.length;i++)if(old[i]!=null&&old[i]!=current[i])old[i].close();
    }

    static boolean needsCoarseReconstruction(int gridWidth,int gridHeight,int rasterWidth,int rasterHeight){
        // Only non-co-sited optical receivers require a separate plane.
        return gridWidth!=rasterWidth||gridHeight!=rasterHeight;
    }

    // At a co-sited 1x hit, evaluate the same receiver equation at the draw
    // instead of writing and rereading a full-resolution intermediate plane.
    private static final boolean INLINE_RECEIVER_PLANES=Boolean.parseBoolean(
            System.getProperty("mcvulkanrt.inlineReceiverPlanes","true"));

    static boolean canInlineReceiver(int gridWidth,int gridHeight,int rasterWidth,int rasterHeight,boolean enabled){
        return enabled && !needsCoarseReconstruction(gridWidth,gridHeight,rasterWidth,rasterHeight);
    }

    private boolean composite() {
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        LiquidMedia.camera(currentCamera);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        boolean useReceiver=receiverValid&&currentCamera.width==target.width&&currentCamera.height==target.height;
        boolean useIndirect=useReceiver&&indirectValid;
        // A bound sampler is required by the shared layout even when the uniform
        // disables all indirect fetches. Never bind a stale previous frame's GI.
        var receiverInput=useReceiver?(useIndirect?indirectView:receiverDistanceView):null;
        WorldFrameCapture.delivered(currentCamera,evidenceSequence,evidenceGeneration,evidenceRevision,evidenceAttributes,false);
        WorldFrameCapture.signal("01a-direct-gain",mask);
        if(WorldFrameCapture.tracesWaterPath() && useIndirect)WorldFrameCapture.signal("01e-indirect",indirect);
        if(penumbraValid)WorldFrameCapture.signal("01b-contour",penumbra);
        if(useReceiver)WorldFrameCapture.signal("01c-normal-distance",receiverDistance);
        if((useReceiver||CutoutLayers.pending(target.width,target.height))
                &&(!matches(TerrainDiffuseReceiver.current(),target.width,target.height)
                ||!matches(TerrainDiffuseReceiver.motion(),target.width,target.height)))
            return false;
        var probe=DielectricProbe.ENABLED?LiquidMedia.activeProbe(currentCamera):null;
        boolean stageImages=probe!=null&&probe.capturesImages();
        boolean inlineReceiver=useReceiver&&canInlineReceiver(mask.getWidth(0),mask.getHeight(0),
                target.getDepthTextureView().getWidth(0),target.getDepthTextureView().getHeight(0),INLINE_RECEIVER_PLANES);
        // Diagnostic passes can still inspect the materialized reference while the real
        // composite uses the candidate. Capture-free timing runs do not draw the reference.
        boolean captureReceiver=stageImages||WorldFrameCapture.requested()
                ||WorldFrameCapture.opticalComparison()||OpticalDiagnostics.ENABLED;
        boolean traceReceivers=(WorldFrameCapture.requested() || OpticalDiagnostics.ENABLED)
                && ReceiverTrace.ENABLED && useReceiver;
        // Diagnostic passes must all see the untouched native raster.
        boolean traceAfterComposite=traceReceivers || stageImages || WorldFrameCapture.opticalComparison();
        boolean barrier=!traceAfterComposite && canCompositeInPlace(target.getColorTexture());
        if(reportedBarrier==null||reportedBarrier!=barrier){MCVulkanRTClient.LOG.info("NATIVE_COMPOSITE_PATH: samePixelBarrier={}, fullColorCopy={}",barrier,!barrier);reportedBarrier=barrier;}
        if(!barrier&&!matches(nativeView,target.width,target.height)) {
            TextureTarget snapshot;
            try{snapshot=textureTarget("native color snapshot",GpuFormat.RGBA8_UNORM,
                    GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_TEXTURE_BINDING,target.width,target.height);}
            catch(RuntimeException failure){
                MCVulkanRTClient.LOG.warn("Unable to allocate native color snapshot; skipping lighting frame",failure);
                return false;
            }
            var previous=nativeView;
            nativeColor=snapshot.texture();nativeView=snapshot.view();
            if(previous!=null)new TextureTarget(previous.texture(),previous).close();
        }
        var cameraUniform = opticalReconstruction.cameraUniform(encoder,currentCamera,0,useIndirect,false,penumbraValid);
        if(WorldFrameCapture.requested())opticalReconstruction.captureDirectReplay(
                directRefinementValid&&currentCamera.width==target.width&&currentCamera.height==target.height?directRefinement:null);
        // Both opaque and fractional receivers can derive the same equation at
        // a co-sited hit. Only reconstruction and diagnostics need the image.
        if(useReceiver&&(!inlineReceiver||captureReceiver)){
            try{
                var depth=target.getDepthTextureView();
                var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                var planes=opticalReconstruction.reserve(receiverDistanceView,depth);
                boolean drawn=false;
                try{
                    try(var pass=encoder.createRenderPass(()->"MCVulkanRT optical receiver planes",planes.view,java.util.Optional.empty())){
                        pass.setPipeline(OpticalReceiverReconstruction.RECEIVER);
                        pass.setUniform("OpticalFrame",cameraUniform);
                        pass.bindTexture("ReceiverDistanceSampler",receiverDistanceView,sampler);
                        pass.bindTexture("ReceiverMotionSampler",TerrainDiffuseReceiver.motion(),sampler);
                        pass.bindTexture("DepthSampler",depth,sampler);
                        pass.draw(3,1,0,0);
                    }
                    drawn=true;
                }finally{opticalReconstruction.finish(planes,drawn);}
            }
            catch(com.mojang.blaze3d.GpuOutOfMemoryException failure){
                MCVulkanRTClient.LOG.warn("Unable to allocate receiver planes; skipping lighting frame",failure);
                return false;
            }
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
        if(traceAfterComposite)
            drawLighting(encoder,target,target.getColorTextureView(),input,useSpecular,receiverInput,cameraUniform,0,inlineReceiver);
        if(traceReceivers){
            if(identityValid)WorldFrameCapture.signal("01g-receiver-identity",receiverIdentityView.texture());
            WorldFrameCapture.signal("01m-receiver-displacement",TerrainDiffuseReceiver.motion().texture());
            if(useIndirect)WorldFrameCapture.signal("01e-indirect",indirect);
            if(useSpecular)WorldFrameCapture.signal("01f-specular",specular);
            try(var traceTexture=RenderSystem.getDevice().createTexture(()->"MCVulkanRT receiver trace",GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_COPY_SRC|GpuTexture.USAGE_COPY_DST,ReceiverTrace.FORMAT,target.width,target.height,1,1);
                var traceView=RenderSystem.getDevice().createTextureView(traceTexture)){
                for(int plane=1;plane<=ReceiverTrace.STAGES.length;plane++){
                    encoder.clearColorTexture(traceTexture,new Vector4f(-1));
                    drawLighting(encoder,target,traceView,input,useSpecular,receiverInput,cameraUniform,plane);
                    WorldFrameCapture.signal(ReceiverTrace.STAGES[plane-1],traceTexture);
                    if (OpticalDiagnostics.ENABLED)
                        OpticalDiagnostics.receiverTrace(ReceiverTrace.STAGES[plane-1],(GlTexture)traceTexture,currentCamera);
                }
                if((TerrainDiffuseReceiver.PBR_TRACE||WorldFrameCapture.NATIVE_EVIDENCE) && WorldFrameCapture.requested()){
                    for(int i=0;i<ReceiverTrace.EXTRA.length;i++){
                        encoder.clearColorTexture(traceTexture,new Vector4f(-1));
                        drawLighting(encoder,target,traceView,input,useSpecular,receiverInput,
                                opticalReconstruction.cameraUniform(encoder,currentCamera,i+1,useIndirect,false,penumbraValid),5);
                        WorldFrameCapture.signal("01p-"+ReceiverTrace.EXTRA[i],traceTexture);
                    }
                }
            }
            if(barrier)nativeColorBarrier();
        }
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
                drawLighting(encoder,target,comparisonView,input,false,null,cameraUniform,0);
                probe.image("lighting-gain-without-optical-plane",comparison);
                if(useIndirect){
                    try(var zero=RenderSystem.getDevice().createTexture(()->"MCVulkanRT lighting probe zero indirect",
                            GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST,
                            GpuFormat.RGBA16_FLOAT,indirect.getWidth(0),indirect.getHeight(0),1,1);
                        var zeroView=RenderSystem.getDevice().createTextureView(zero)){
                        encoder.clearColorTexture(zero,new Vector4f());
                        drawLighting(encoder,target,comparisonView,input,false,zeroView,cameraUniform,0);
                        probe.image("lighting-gain-only",comparison);
                        if(useSpecular){
                            drawLighting(encoder,target,comparisonView,input,true,zeroView,cameraUniform,0);
                            probe.image("lighting-gain-and-specular",comparison);
                        }
                    }
                    drawLighting(encoder,target,comparisonView,input,false,indirectView,cameraUniform,0);
                    probe.image("lighting-gain-and-indirect",comparison);
                }else if(useSpecular){
                    drawLighting(encoder,target,comparisonView,input,true,null,cameraUniform,0);
                    probe.image("lighting-gain-and-specular",comparison);
                }
            }
            // Debug draws may read the main color texture after the original barrier.
            if(barrier)nativeColorBarrier();
        }
        if(useIndirect && WorldFrameCapture.opticalComparison()) {
            var device=RenderSystem.getDevice();
            try(var comparison=device.createTexture(()->"MCVulkanRT same-frame indirect comparison",
                        GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_COPY_SRC,
                        GpuFormat.RGBA8_UNORM,target.width,target.height,1,1);
                var comparisonView=device.createTextureView(comparison);
                var zero=device.createTexture(()->"MCVulkanRT zero indirect for comparison",
                        GpuTexture.USAGE_TEXTURE_BINDING|GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_RENDER_ATTACHMENT,
                        GpuFormat.RGBA16_FLOAT,indirect.getWidth(0),indirect.getHeight(0),1,1);
                var zeroView=device.createTextureView(zero)) {
                // Preserve the untouched raster where the fullscreen shader discards sky.
                encoder.copyTextureToTexture(nativeColor,comparison,0,0,0,0,0,target.width,target.height);
                encoder.clearColorTexture(zero,new Vector4f(0,0,0,1));
                drawLighting(encoder,target,comparisonView,input,useSpecular,zeroView,cameraUniform,0);
                WorldFrameCapture.texture("02-rt-light-zero-indirect",comparison);
                if(WorldFrameCapture.grassFrame()){
                    if(penumbraValid){
                        penumbraValid=false;
                        try{drawLighting(encoder,target,comparisonView,input,useSpecular,indirectView,cameraUniform,0);}
                        finally{penumbraValid=true;}
                        WorldFrameCapture.texture("02-rt-light-no-contour",comparison);
                    }
                    if(useSpecular){
                        drawLighting(encoder,target,comparisonView,input,false,indirectView,cameraUniform,0);
                        WorldFrameCapture.texture("02-rt-light-no-specular",comparison);
                    }
                }else WorldFrameCapture.signal("01e-indirect",indirect);
            }
            if(barrier)nativeColorBarrier();
        }
        if(!traceAfterComposite)
            drawLighting(encoder,target,target.getColorTextureView(),input,useSpecular,receiverInput,cameraUniform,0,inlineReceiver);
        if(CutoutLayers.pending(target.width,target.height)){
            if(traceReceivers)WorldFrameCapture.texture("01q-before-layers",target.getColorTexture());
            nativeColorBarrier();
            drawLighting(encoder,target,target.getColorTextureView(),target.getColorTextureView(),useSpecular,
                    receiverInput,cameraUniform,0,inlineReceiver,true);
            if(traceReceivers){
                WorldFrameCapture.texture("01r-after-layers",target.getColorTexture());
                WorldFrameCapture.interfaceDepth("01s-owner-depth",target.getDepthTexture());
                WorldFrameCapture.signal("01t-owner-motion",TerrainDiffuseReceiver.motion().texture());
                WorldFrameCapture.signal("01u-owner-material",TerrainDiffuseReceiver.current().texture());
            }
        }
        if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.lighting("composite", target.width, target.height, useIndirect, useReceiver,
                false, false, currentCamera, (GlTexture)mask, useIndirect?(GlTexture)indirect:null,
                useReceiver?(GlTexture)receiverDistance:null);
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.compositeInclusive",started);}
    }

    // Loaded only for an explicitly requested diagnostic world-stage frame.
    private static final class ReceiverTrace {
        static final boolean ENABLED=TerrainDiffuseReceiver.PBR_TRACE || WorldFrameCapture.NATIVE_EVIDENCE || Boolean.getBoolean("mcvulkanrt.debugReceiverTrace") || OpticalDiagnostics.ENABLED;
        static final GpuFormat FORMAT=TerrainDiffuseReceiver.PBR_TRACE||WorldFrameCapture.NATIVE_EVIDENCE?GpuFormat.RGBA32_FLOAT:GpuFormat.RGBA16_FLOAT;
        static final String[] EXTRA={"grid","screen","gain-r","gain-g","gain-b","bilinear","match","weighted","edge","lighting","specular","indirect",
                "surface","support","identity","mapping","validity"};
        static final String[] STAGES={"01h-base-gain-weight","01i-final-gain-path","01j-four-taps","01k-support-ring","01l-anchor"};
        static final RenderPipeline[][] pipelines=new RenderPipeline[STAGES.length][8];
        static RenderPipeline pipeline(int plane,boolean spec,boolean pen,boolean identity){
            int k=(spec?1:0)|(pen?2:0)|(identity?4:0);
            var p=pipelines[plane-1][k];
            if(p==null)p=pipelines[plane-1][k]=compositePipeline(spec,pen,true,false,plane,false,false,identity);
            return p;
        }
    }
    private void drawLighting(CommandEncoder encoder, RenderTarget target, GpuTextureView output, GpuTextureView input,
            boolean useSpecular, GpuTextureView opticalDiffuse, GpuBufferSlice cameraUniform,int trace) {
        drawLighting(encoder,target,output,input,useSpecular,opticalDiffuse,cameraUniform,trace,false);
    }
    private void drawLighting(CommandEncoder encoder, RenderTarget target, GpuTextureView output, GpuTextureView input,
            boolean useSpecular,GpuTextureView opticalDiffuse,GpuBufferSlice cameraUniform,int trace,boolean inlineReceiver) {
        drawLighting(encoder,target,output,input,useSpecular,opticalDiffuse,cameraUniform,trace,inlineReceiver,false);
    }
    private void drawLighting(CommandEncoder encoder, RenderTarget target, GpuTextureView output, GpuTextureView input,
            boolean useSpecular,GpuTextureView opticalDiffuse,GpuBufferSlice cameraUniform,int trace,boolean inlineReceiver,boolean layers) {
        if(!layers&&trace==0&&OpticalDiagnostics.ENABLED){
            OpticalDiagnostics.receiverDrawBinding("composite",currentCamera,opticalDiffuse,target.width,target.height,false,useSpecular);
            if(opticalDiffuse!=null&&indirectValid){
                var rawIndirect=(GlTexture)indirect;
                OpticalDiagnostics.indirectChain("composite-bindings","cameraSeq",currentCamera==null?"missing":currentCamera.sequence,
                        "rawIndirectTextureId",rawIndirect.glId(),"boundIndirectTextureId",((GlTexture)opticalDiffuse.texture()).glId(),
                        "rawIndirectViewIdentity",System.identityHashCode(indirectView),"boundIndirectViewIdentity",System.identityHashCode(opticalDiffuse),
                        "receiverPlaneId",((GlTexture)opticalReconstruction.planes().texture()).glId(),
                        "receiverMaterialId",((GlTexture)TerrainDiffuseReceiver.current().texture()).glId(),
                        "receiverMotionId",((GlTexture)TerrainDiffuseReceiver.motion().texture()).glId(),
                        "receiverMaskId",((GlTexture)mask).glId(),
                        "fog",TerrainBridge.fog(),"ambient",RenderSystem.getShaderFog());
            }
        }
        var descriptor=RenderPassDescriptor.create(()->"MCVulkanRT native terrain lighting").withColorAttachment(output);
        try (var pass = encoder.createRenderPass(descriptor.withRenderArea(new RenderPass.RenderArea(0,0,output.getWidth(0),output.getHeight(0))))) {
            boolean mineralOnly=!SPECULAR_DIAGNOSTIC && opticalDiffuse==null && TerrainDiffuseReceiver.needsMineralReceiver()
                    && matches(TerrainDiffuseReceiver.current(),target.width,target.height);
            boolean identity=identityValid&&opticalDiffuse!=null&&!inlineReceiver;
            int signals=(useSpecular?1:0)|(penumbraValid?2:0);
            int key=signals|(opticalDiffuse!=null?4:0)|(mineralOnly?8:0)|(identity?16:0);
            var pipeline=layers?coveragePipeline(key,inlineReceiver)
                    :inlineReceiver?INLINE_RECEIVER_PIPELINES[signals]
                    :trace!=0?ReceiverTrace.pipeline(trace,useSpecular,penumbraValid,identity)
                    :PIPELINES[key];
            pass.setPipeline(pipeline);
            pass.setUniform("Fog", RenderSystem.getShaderFog());
            pass.setUniform("OpticalFrame", cameraUniform);
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler", maskView, sampler);
            pass.bindTexture("DepthSampler", target.getDepthTextureView(), sampler);
            pass.bindTexture("NativeSampler", input, sampler);
            // Full-size depth is a non-atlas sentinel (the shader checks the grid extent).
            boolean refined=directRefinementValid&&currentCamera!=null&&currentCamera.width==target.width&&currentCamera.height==target.height;
            pass.bindTexture("DirectRefinementSampler",refined?directRefinementView:target.getDepthTextureView(),sampler);
            if(useSpecular)pass.bindTexture("SpecularSampler",specularView,sampler);
            if(penumbraValid)pass.bindTexture("PenumbraSampler",penumbraView,sampler);
            if(identity)pass.bindTexture("ReceiverIdentitySampler",receiverIdentityView,sampler);
            if(opticalDiffuse!=null){
                pass.bindTexture("IndirectSampler",opticalDiffuse,sampler);
                if(inlineReceiver)pass.bindTexture("ReceiverDistanceSampler",receiverDistanceView,sampler);
                else pass.bindTexture("ReceiverPlaneSampler",opticalReconstruction.planes(),sampler);
            }
            if(layers || opticalDiffuse!=null)pass.bindTexture("ReceiverMotionSampler",TerrainDiffuseReceiver.motion(),sampler);
            if(layers || opticalDiffuse!=null || mineralOnly)pass.bindTexture("ReceiverMaterialSampler",TerrainDiffuseReceiver.current(),sampler);
            if(layers)CutoutLayers.draw(pass);else pass.draw(3, 1, 0, 0);
            if(trace==0 && (WorldFrameCapture.requested() || TRACE_DRAWS && tracedDraws<32)
                    && output.texture()==target.getColorTexture()){
                tracedDraws++;
                var defines=pipeline.getShaderDefines();
                var shader=top.ceroxe.mcvulkanrt.shaders.DisplayShaderLayout.resource("gl","terrain_shadow","fsh",defines.values(),defines.flags());
                MCVulkanRTClient.LOG.info("LIGHTING_DRAW camera={} native={} generation={} scene={} pipeline={} shader={} encoding={} grid={}x{} raster={}x{} layers={} inline={} identity={} indirect={} refinement={} gainTexture={} output={}",
                        currentCamera.sequence,evidenceSequence,evidenceGeneration,evidenceRevision,pipeline.getLocation(),shader,LIGHTING_ENCODING,
                        mask.getWidth(0),mask.getHeight(0),target.width,target.height,layers,inlineReceiver,identity,indirectValid,refined,
                        ((GlTexture)mask).glId(),((GlTexture)output.texture()).glId());
            }
        }
        if(layers)CutoutLayers.publishOwners(encoder,target.getDepthTextureView());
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
        invalidateEvidence();
        if (gpu != null) { gpu.close(); gpu = null; }
        if(stagedMask!=null){stagedMask.close();stagedMask=null;}
        opticalReconstruction.close();
        var previous=targets;targets=new TextureTarget[SIGNALS.length];bindTargets();
        closeReplaced(previous,targets);
        currentCamera=null;
        closeNative();
    }

    private void closeNative() {
        if (nativeView != null) { nativeView.close(); nativeView = null; }
        if (nativeColor != null) { nativeColor.close(); nativeColor = null; }
    }

}
