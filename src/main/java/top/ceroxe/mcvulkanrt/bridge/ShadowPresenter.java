package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.opengl.GlTexture;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererGpuDevice;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** GPU-first shadow-mask delivery and native-color composition, with scoped CPU fallback. */
public final class ShadowPresenter implements AutoCloseable {
    private static final boolean MOTION=!Boolean.getBoolean("mcvulkanrt.disableShadowMotion");
    private static final boolean RECONSTRUCTION=!Boolean.getBoolean("mcvulkanrt.disableShadowReconstruction");
    private static final RenderPipeline PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt", "pipeline/terrain_shadow"))
            .withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/terrain_shadow"))
            .withShaderDefine("SHADOW_RECONSTRUCTION",RECONSTRUCTION?1:0)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("NativeSampler").withSampler("ReconstructionSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),
                    GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private static final RenderPipeline RECONSTRUCTION_PIPELINE=RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt","pipeline/shadow_reconstruct"))
            .withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/shadow_reconstruct"))
            .withShaderDefine("SHADOW_MOTION",MOTION?1:0)
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("HistorySampler").withUniform("ShadowMotion",com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER).build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private GpuTexture mask;
    private GpuTextureView maskView;
    private GpuTexture reconstruction;
    private GpuTextureView reconstructionView;
    private boolean reconstructionDirty=true;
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
    private GpuFrameCopy gpu;
    private Boolean reportedBarrier;


    public RendererGpuDevice enableGpu() {
        if (Boolean.getBoolean("mcvulkanrt.cpuDelivery")) return null;
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (!(target.getColorTexture() instanceof GlTexture)) return null;
        try {
            if (!GpuFrameCopy.supported()) {
                MCVulkanRTClient.LOG.info("GPU delivery unavailable: GL external memory/semaphore/copy capabilities missing");
                return null;
            }
            byte[] uuid = GpuFrameCopy.deviceUuid();
            String identity = java.util.HexFormat.of().formatHex(uuid);
            // The Vulkan provider's device UUID must exactly match the current GL context.
            var device = Renderer.devices().stream().filter(d -> d.stableId().equals(identity)).findFirst().orElse(null);
            if (device == null) {
                MCVulkanRTClient.LOG.warn("GPU delivery unavailable: no renderer device matching GL UUID {}", identity);
                return null;
            }
            gpu = new GpuFrameCopy(uuid);
            return device;
        } catch (RuntimeException unavailable) {
            MCVulkanRTClient.LOG.warn("GPU delivery unavailable; using scoped CPU delivery", unavailable);
            return null;
        }
    }

    public boolean gpuDelivery() { return gpu != null; }
    public void retire() { if (gpu != null) gpu.retire(false); }
    public void prepareFrame(int width, int height) { if (gpu != null) gpu.prepare(width, height); }
    public boolean presentCached(int width, int height) {
        return mask != null && mask.getWidth(0) == width && mask.getHeight(0) == height
                && prepareMask(width, height) && composite();
    }

    public boolean present(GpuFrameLease lease) {
        var d = lease.descriptor();
        if (!prepareMask(d.width(), d.height())) { lease.close(); return false; }
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        gpu.copy(lease, ((GlTexture)mask).glId());
        reconstructionDirty=true;
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.externalCopy",started);
        return composite();
    }

    public boolean present(ByteBuffer rgba, int width, int height) {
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
        if (mask == null || mask.getWidth(0) != width || mask.getHeight(0) != height) {
            closeMask();
            mask = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT shadow mask",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            maskView = RenderSystem.getDevice().createTextureView(mask);
            if(RECONSTRUCTION) {
                reconstruction=RenderSystem.getDevice().createTexture(()->"MCVulkanRT coarse shadow reconstruction",
                        GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA16_FLOAT,width,height,1,1);
                reconstructionView=RenderSystem.getDevice().createTextureView(reconstruction);
                if(MOTION) {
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
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        if(RECONSTRUCTION && reconstructionDirty) {
            long reconstructionStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            writeMotion();
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(motionValid?"delivery.shadowMotionEnabled":"delivery.shadowMotionReset",1);
            if(MOTION) {
                var swap=reconstruction;reconstruction=history;history=swap;
                var swapView=reconstructionView;reconstructionView=historyView;historyView=swapView;
            }
            var motionUniform=encoder.transientMemory().uploadGpu(motionData,256,GpuBuffer.USAGE_UNIFORM);
            try(var pass=encoder.createRenderPass(()->"MCVulkanRT coarse shadow edge analysis",reconstructionView,Optional.empty())) {
                pass.setPipeline(RECONSTRUCTION_PIPELINE);
                var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                pass.bindTexture("InSampler",maskView,sampler);
                pass.bindTexture("DepthSampler",target.getDepthTextureView(),sampler);
                pass.bindTexture("HistorySampler",MOTION?historyView:maskView,sampler);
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
        try (var pass = encoder.createRenderPass(() -> "MCVulkanRT native terrain direct light", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(PIPELINE);
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler", maskView, sampler);
            pass.bindTexture("DepthSampler", target.getDepthTextureView(), sampler);
            pass.bindTexture("NativeSampler", barrier?target.getColorTextureView():nativeView, sampler);
            pass.bindTexture("ReconstructionSampler",RECONSTRUCTION?reconstructionView:maskView,sampler);
            pass.draw(3, 1, 0, 0);
        }
        return true;
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("delivery.compositeInclusive",started);}
    }
    private static boolean canCompositeInPlace(GpuTexture color){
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
        historyCamera=null;motionValid=false;historyNanos=0;
        if(historyView!=null){historyView.close();historyView=null;}
        if(history!=null){history.close();history=null;}
        if(reconstructionView!=null){reconstructionView.close();reconstructionView=null;}
        if(reconstruction!=null){reconstruction.close();reconstruction=null;}
        if (maskView != null) { maskView.close(); maskView = null; }
        if (mask != null) { mask.close(); mask = null; }
    }
}
