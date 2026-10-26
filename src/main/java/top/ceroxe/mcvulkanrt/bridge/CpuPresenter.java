package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.FilterMode;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** Upload one RT visibility mask, then multiply native terrain color without replacing the sky. */
public final class CpuPresenter implements AutoCloseable {
    private static final RenderPipeline PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt", "pipeline/terrain_shadow"))
            .withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/terrain_shadow"))
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(
                    BlendFactor.ZERO, BlendFactor.SRC_COLOR, BlendFactor.ZERO, BlendFactor.ONE)),
                    GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private GpuTexture mask;
    private GpuTextureView maskView;

    public boolean present(ByteBuffer rgba, int width, int height) {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var texture = target.getColorTexture();
        if (texture == null || texture.isClosed() || texture.getFormat() != GpuFormat.RGBA8_UNORM
                || texture.getWidth(0) != width || texture.getHeight(0) != height || target.getDepthTextureView() == null) return false;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba.remaining() != bytes) throw new IllegalArgumentException("Invalid RT frame size");
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        if (mask == null || mask.getWidth(0) != width || mask.getHeight(0) != height) {
            close();
            mask = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT shadow mask",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            maskView = RenderSystem.getDevice().createTextureView(mask);
        }
        try (var mapped = encoder.transientMemory().allocateStaging(bytes, 4, GpuBuffer.USAGE_COPY_SRC)) {
            mapped.data().put(rgba.duplicate());
            encoder.copyBufferToTexture(mapped.slice(), 0, 0, width, height, mask, 0, 0, width, height, 0, 0);
        }
        try (var pass = encoder.createRenderPass(() -> "MCVulkanRT native terrain shadows", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(PIPELINE);
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler", maskView, sampler);
            pass.bindTexture("DepthSampler", target.getDepthTextureView(), sampler);
            pass.draw(3, 1, 0, 0);
        }
        return true;
    }

    @Override public void close() {
        if (maskView != null) { maskView.close(); maskView = null; }
        if (mask != null) { mask.close(); mask = null; }
    }
}
