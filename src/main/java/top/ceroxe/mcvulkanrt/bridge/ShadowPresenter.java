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
    private static final RenderPipeline PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("mcvulkanrt", "pipeline/terrain_shadow"))
            .withVertexShader("core/screenquad")
            .withFragmentShader(Identifier.fromNamespaceAndPath("mcvulkanrt", "core/terrain_shadow"))
            .withBindGroupLayout(BindGroupLayout.builder().withSampler("InSampler").withSampler("DepthSampler").withSampler("NativeSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),
                    GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build();
    private GpuTexture mask;
    private GpuTextureView maskView;
    private GpuTexture nativeColor;
    private GpuTextureView nativeView;
    private GpuFrameCopy gpu;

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
            // Match the current GL context without publishing its hardware identifier.
            String identity = java.util.HexFormat.of().formatHex(uuid);
            var device = Renderer.devices().stream().filter(d -> d.stableId().equals(identity)).findFirst().orElse(null);
            if (device == null) {
                MCVulkanRTClient.LOG.warn("GPU delivery unavailable: no renderer device matches the current GL adapter");
                return null;
            }
            MCVulkanRTClient.LOG.info("GPU external-image delivery: {}", device.name());
            gpu = new GpuFrameCopy(uuid);
            return device;
        } catch (RuntimeException unavailable) {
            MCVulkanRTClient.LOG.warn("GPU delivery unavailable; using scoped CPU delivery", unavailable);
            return null;
        }
    }

    public boolean gpuDelivery() { return gpu != null; }
    public void retire() {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.RETIRE)) { if (gpu != null) gpu.retire(false);
        }
    }
    public void prepareFrame(int width, int height) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.PRESENT_PREPARE)) { if (gpu != null) gpu.prepare(width, height);
        }
    }
    public boolean presentCached(int width, int height) {
        return cachedAvailable(width,height) && composite();
    }
    public boolean cachedAvailable(int width,int height) {
        return mask != null && mask.getWidth(0)==width && mask.getHeight(0)==height && prepareMask(width,height);
    }

    public boolean present(GpuFrameLease lease) {
        var d = lease.descriptor();
        if (!prepareMask(d.width(), d.height())) { lease.close(); return false; }
        gpu.copy(lease, ((GlTexture)mask).glId());
        return composite();
    }

    public boolean present(ByteBuffer rgba, int width, int height) {
        try(var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.CPU_UPLOAD)) {
        if (!prepareMask(width, height)) return false;
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba.remaining() != bytes) throw new IllegalArgumentException("Invalid RT frame size");
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var mapped = encoder.transientMemory().allocateStaging(bytes, 4, GpuBuffer.USAGE_COPY_SRC)) {
            mapped.data().put(rgba.duplicate());
            encoder.copyBufferToTexture(mapped.slice(), 0, 0, width, height, mask, 0, 0, width, height, 0, 0);
        }
        return composite();

        }
    }

    private boolean prepareMask(int width, int height) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.MASK_PREPARE)) {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var texture = target.getColorTexture();
        if (texture == null || texture.isClosed() || texture.getFormat() != GpuFormat.RGBA8_UNORM
                || width <= 0 || height <= 0 || width > texture.getWidth(0)*4 || height > texture.getHeight(0)
                || target.getDepthTextureView() == null) return false;
        if (mask == null || mask.getWidth(0) != width || mask.getHeight(0) != height) {
            closeMask();
            mask = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT shadow mask",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
            maskView = RenderSystem.getDevice().createTextureView(mask);
        }
        return true;

        }
    }

    private boolean composite() {
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        if (nativeColor == null || nativeColor.getWidth(0) != target.width || nativeColor.getHeight(0) != target.height) {
            closeNative();
            nativeColor = RenderSystem.getDevice().createTexture(() -> "MCVulkanRT native color snapshot",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
                    target.width, target.height, 1, 1);
            nativeView = RenderSystem.getDevice().createTextureView(nativeColor);
        }
        try(var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.NATIVE_COPY);var gpuDiagnostic=top.ceroxe.mcvulkanrt.diagnostics.GlCosts.begin(3)) {
            encoder.copyTextureToTexture(target.getColorTexture(), nativeColor, 0, 0, 0, 0, 0, target.width, target.height);
        }
        try (var diagnostic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.COMPOSITE_DRAW);var gpuDiagnostic=top.ceroxe.mcvulkanrt.diagnostics.GlCosts.begin(4);var pass = encoder.createRenderPass(() -> "MCVulkanRT native terrain direct light", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(PIPELINE);
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("InSampler", maskView, sampler);
            pass.bindTexture("DepthSampler", target.getDepthTextureView(), sampler);
            pass.bindTexture("NativeSampler", nativeView, sampler);
            pass.draw(3, 1, 0, 0);
        }
        return true;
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
        if (maskView != null) { maskView.close(); maskView = null; }
        if (mask != null) { mask.close(); mask = null; }
    }
}
