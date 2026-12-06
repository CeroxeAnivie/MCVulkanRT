package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.RenderSettings;

/** World-only lens resolve. Run after metering and before exposure, shutter integration and UI. */
public final class PhotoOptics {
    private static final String BLOCK = "PhotoOpticsFrame";
    private static final RenderPipeline PIPELINE = RenderPipeline.builder()
            .withLocation(id("pipeline/photo_optics")).withVertexShader(id("core/screenquad"))
            .withFragmentShader(id("core/photo_optics")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform(BLOCK, UniformType.UNIFORM_BUFFER)
                    .withSampler("InSampler").withSampler("DepthSampler").withSampler("NativeSampler").withSampler("SceneSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL)).build();
    private static final ByteBuffer frame = ByteBuffer.allocateDirect(PhotoOpticsLens.FRAME_BYTES).order(ByteOrder.nativeOrder());
    private static GpuTexture snapshot;
    private static GpuTextureView snapshotView;
    private static GpuTexture reflections;
    private static GpuTextureView reflectionsView;

    private PhotoOptics() { }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }

    /** meter may be null; otherwise texel (0,0).b is the effective f-number. Depth and the meter are read-only. */
    public static void draw(GpuTextureView meter, float fallbackFStop) {
        var lens = PhotoOpticsCamera.capturedLens();
        if (lens == PhotoOpticsLens.OFF) {
            close();
            return;
        }
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        var target = mc.gameRenderer.mainRenderTarget();
        var projection = camera.projectionMatrix;
        if (camera.isPanoramicMode || projection.m23() == 0 || target.getDepthTextureView() == null
                || target.getColorTexture().getFormat() != GpuFormat.RGBA8_UNORM) return;

        var device = RenderSystem.getDevice();
        if (snapshotView == null || snapshotView.getWidth(0) != target.width || snapshotView.getHeight(0) != target.height) {
            close();
            snapshot = device.createTexture(() -> "MCVulkanRT lens input", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, target.width, target.height, 1, 1);
            snapshotView = device.createTextureView(snapshot);
            reflections = device.createTexture(() -> "MCVulkanRT internal lens reflections",
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
                    Math.ceilDiv(target.width, 4), Math.ceilDiv(target.height, 4), 1, 1);
            reflectionsView = device.createTextureView(reflections);
        }
        var enc = device.createCommandEncoder();
        enc.copyTextureToTexture(target.getColorTexture(), snapshot, 0, 0, 0, 0, 0, target.width, target.height);
        for (int stage = 0; stage < 2; stage++) {
            boolean reflecting = stage == 0;
            var bytes = lens.writeFrame(frame, Math.abs(1 / projection.m00()), Math.abs(1 / projection.m11()),
                    Camera.PROJECTION_Z_NEAR, camera.depthFar, RenderSettings.PHOTO_FOCUS.value(), fallbackFStop,
                    meter != null, reflecting);
            var uniform = enc.transientMemory().uploadGpu(bytes, 256, GpuBuffer.USAGE_UNIFORM);
            var samplers = RenderSystem.getSamplerCache();
            var linear = samplers.getClampToEdge(FilterMode.LINEAR);
            var nearest = samplers.getClampToEdge(FilterMode.NEAREST);
            try (var pass = enc.createRenderPass(() -> reflecting ? "MCVulkanRT lens reflections" : "MCVulkanRT photographic lens",
                    reflecting ? reflectionsView : target.getColorTextureView(), Optional.empty())) {
                pass.setPipeline(PIPELINE);
                pass.setUniform(BLOCK, uniform);
                pass.bindTexture("InSampler", snapshotView, linear);
                pass.bindTexture("DepthSampler", target.getDepthTextureView(), nearest);
                pass.bindTexture("NativeSampler", meter != null ? meter : snapshotView, nearest);
                pass.bindTexture("SceneSampler", reflecting ? snapshotView : reflectionsView, linear);
                pass.draw(3, 1, 0, 0);
            }
        }
    }

    /** Releases the color snapshot on the render thread; safe after resize, disable or renderer shutdown. */
    public static void close() {
        if (reflectionsView != null) { reflectionsView.close(); reflectionsView = null; }
        if (reflections != null) { reflections.close(); reflections = null; }
        if (snapshotView != null) { snapshotView.close(); snapshotView = null; }
        if (snapshot != null) { snapshot.close(); snapshot = null; }
    }
}
