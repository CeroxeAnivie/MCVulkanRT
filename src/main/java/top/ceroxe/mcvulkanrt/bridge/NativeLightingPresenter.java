package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.*;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.diagnostics.GlCosts;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import top.ceroxe.rt.renderer.api.*;

/** Owns MC textures/pipeline; the external packet is returned immediately after its GPU copies. */
public final class NativeLightingPresenter implements AutoCloseable {
    private static final RenderPipeline PIPELINE=RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt","pipeline/native_lighting"))
            .withVertexShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/direct_lighting_vertex"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt","core/direct_lighting"))
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler")
                    .withSampler("NativeSampler").withSampler("DepthSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA8_UNORM,ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private LightingFrameCopy external;
    private GpuTexture gain,nativeColor;
    private GpuTextureView gainView,nativeView;

    public void initialize() {
        if(external!=null)return;
        if(!(Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture() instanceof GlTexture))
            throw new UnsupportedOperationException("RTXPT native lighting currently requires Minecraft's OpenGL backend");
        external=new LightingFrameCopy();
    }
    public boolean prepare(int width,int height,CameraFrame camera) {
        try(var scope=RenderCosts.begin(RenderCosts.Stage.PRESENT_PREPARE)) {
            var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
            var color=target.getColorTexture();
            if(color==null || color.isClosed() || color.getFormat()!=GpuFormat.RGBA8_UNORM
                    || target.getDepthTextureView()==null || target.width!=camera.width || target.height!=camera.height) return false;
            if(gain==null || gain.getWidth(0)!=width || gain.getHeight(0)!=height) {
                closeSignals();
                gain=texture("RT direct gain",GpuFormat.RGBA8_UNORM,width,height);gainView=view(gain);
            }
            if(nativeColor==null || nativeColor.getWidth(0)!=camera.width || nativeColor.getHeight(0)!=camera.height) {
                closeNative();nativeColor=texture("native color snapshot",GpuFormat.RGBA8_UNORM,camera.width,camera.height);nativeView=view(nativeColor);
            }
            return true;
        }
    }
    private static GpuTexture texture(String label,GpuFormat format,int width,int height) {
        return RenderSystem.getDevice().createTexture(()->"MCVulkanRT "+label,
                GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,format,width,height,1,1);
    }
    private static GpuTextureView view(GpuTexture texture) {return RenderSystem.getDevice().createTextureView(texture);}
    /** Takes ownership even on failure; native base color is sampled at its original pixel extent. */
    public boolean present(LightingFrameLease lease) {
        if(external==null || gain==null) {lease.close();return false;}
        external.copy(lease,((GlTexture)gain).glId());
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var encoder=RenderSystem.getDevice().createCommandEncoder();
        try(var scope=RenderCosts.begin(RenderCosts.Stage.NATIVE_COPY);var gpu=GlCosts.begin(3)) {
            encoder.copyTextureToTexture(target.getColorTexture(),nativeColor,0,0,0,0,0,target.width,target.height);
        }
        try(var scope=RenderCosts.begin(RenderCosts.Stage.COMPOSITE_DRAW);var gpu=GlCosts.begin(4);
            var pass=encoder.createRenderPass(()->"MCVulkanRT native lighting composite",target.getColorTextureView(),Optional.empty())) {
            pass.setPipeline(PIPELINE);
            var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler",gainView,sampler);
            pass.bindTexture("NativeSampler",nativeView,sampler);pass.bindTexture("DepthSampler",target.getDepthTextureView(),sampler);
            pass.draw(3,1,0,0);
        }
        return true;
    }
    @Override public void close() {
        if(external!=null) {external.close();external=null;}
        closeSignals();closeNative();
    }
    private void closeSignals() {
        if(gainView!=null){gainView.close();gainView=null;}
        if(gain!=null){gain.close();gain=null;}
    }
    private void closeNative() {
        if(nativeView!=null){nativeView.close();nativeView=null;}
        if(nativeColor!=null){nativeColor.close();nativeColor=null;}
    }
}
