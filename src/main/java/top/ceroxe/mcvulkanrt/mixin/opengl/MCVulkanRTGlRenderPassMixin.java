package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.HashMap;
import java.util.Map;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.BorrowedRenderPassView;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlRenderPass", remap = false)
public abstract class MCVulkanRTGlRenderPassMixin implements BorrowedRenderPassView {
    @Shadow protected GlRenderPipeline pipeline;
    @Shadow @Final protected GpuBufferSlice[] vertexBuffers;
    @Shadow protected GpuBuffer indexBuffer;
    @Shadow protected IndexType indexType;
    @Shadow @Final protected HashMap<String, GpuBufferSlice> uniforms;
    @Shadow @Final protected HashMap<String, Object> samplers;
    @Shadow @Final protected int colorAttachmentCount;
    @Shadow @Final private boolean hasDepthTexture;

    @Shadow public abstract boolean isScissorEnabled();
    @Shadow public abstract int getScissorX();
    @Shadow public abstract int getScissorY();
    @Shadow public abstract int getScissorWidth();
    @Shadow public abstract int getScissorHeight();

    @Inject(method = "setPipeline", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$pipelineBound(RenderPipeline value, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().pipelineBound(this, value);
    }

    @Inject(method = "bindTexture", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$textureBound(String name, GpuTextureView textureView, GpuSampler sampler,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().textureBound(this, name, textureView, sampler);
    }

    @Inject(
            method = "setUniform(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBuffer;)V",
            at = @At("TAIL"),
            remap = false)
    private void mcvulkanrt$uniformBufferBound(String name, GpuBuffer value, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().uniformBufferBound(this, name, value);
    }

    @Inject(
            method = "setUniform(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V",
            at = @At("TAIL"),
            remap = false)
    private void mcvulkanrt$uniformSliceBound(String name, GpuBufferSlice value, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().uniformSliceBound(this, name, value);
    }

    @Inject(method = "setVertexBuffer", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$vertexBufferBound(int slot, GpuBufferSlice value, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().vertexBufferBound(this, slot, value);
    }

    @Inject(method = "setIndexBuffer", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$indexBufferBound(GpuBuffer value, IndexType type, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().indexBufferBound(this, value, type);
    }

    @Inject(method = {"enableScissor", "disableScissor"}, at = @At("TAIL"), remap = false)
    private void mcvulkanrt$scissorChanged(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().scissorChanged(this);
    }

    @Override
    public CompiledRenderPipeline mcvulkanrt$compiledPipeline() {
        return pipeline;
    }

    @Override
    public RenderPipeline mcvulkanrt$pipelineDescription() {
        return pipeline == null ? null : pipeline.info();
    }

    @Override
    public GpuBufferSlice[] mcvulkanrt$vertexBuffers() {
        return vertexBuffers;
    }

    @Override
    public GpuBuffer mcvulkanrt$indexBuffer() {
        return indexBuffer;
    }

    @Override
    public IndexType mcvulkanrt$indexType() {
        return indexType;
    }

    @Override
    public Map<String, GpuBufferSlice> mcvulkanrt$uniforms() {
        return uniforms;
    }

    @Override
    public Map<String, ?> mcvulkanrt$textureBindings() {
        return samplers;
    }

    @Override
    public boolean mcvulkanrt$hasDepthAttachment() {
        return hasDepthTexture;
    }

    @Override
    public int mcvulkanrt$colorAttachmentCount() {
        return colorAttachmentCount;
    }

    @Override
    public boolean mcvulkanrt$scissorEnabled() {
        return isScissorEnabled();
    }

    @Override
    public int mcvulkanrt$scissorX() {
        return getScissorX();
    }

    @Override
    public int mcvulkanrt$scissorY() {
        return getScissorY();
    }

    @Override
    public int mcvulkanrt$scissorWidth() {
        return getScissorWidth();
    }

    @Override
    public int mcvulkanrt$scissorHeight() {
        return getScissorHeight();
    }
}
