package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4d;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/** Resolves traced dielectric interfaces and submerged opaque hits onto their native targets. */
final class DielectricComposite implements AutoCloseable {
    private static final int ALIGNMENT = 256;
    private static final int FRAME_BYTES = 208;
    private static final int SUBMERGED_FRAME_BYTES = 2 * 16 * Float.BYTES;
    private static final int SECTION_BYTES = 32;
    private static final Vector4f CLEAR = new Vector4f();
    // The host and optical meshes rasterize the same interface independently.
    // On reversed D32F depth, a small positive raster bias lets the optical draw
    // win that numerical tie without relaxing the test against foreground geometry.
    private static final float COPLANAR_DEPTH_BIAS_UNITS = 32.0f;
    private static final RenderPipeline LIQUID_INTERFACE = interfacePipeline(false), SOLID_INTERFACE = interfacePipeline(true);
    private static final RenderPipeline SUBMERGED = submerged(false), SUBMERGED_WITH_FALLBACK = submerged(true);

    private static RenderPipeline interfacePipeline(boolean solid) {
        var vertices = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGB32_FLOAT);
        if (!solid) vertices.addAttribute("WaterFace", GpuFormat.R32_UINT);
        var builder = RenderPipeline.builder()
            .withLocation(id(solid ? "pipeline/dielectric_solid" : "pipeline/dielectric_composite"))
            .withVertexShader(id("core/dielectric_composite")).withFragmentShader(id("core/dielectric_composite"))
            .withVertexBinding(0, vertices.build())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true, 0, COPLANAR_DEPTH_BIAS_UNITS))
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("DielectricFrame", UniformType.UNIFORM_BUFFER)
                    .withUniform("DielectricSection", UniformType.UNIFORM_BUFFER)
                    .withUniform("Globals", UniformType.UNIFORM_BUFFER).withUniform("Projection", UniformType.UNIFORM_BUFFER)
                    .withSampler("DielectricSampler").withSampler("DielectricRefinementSampler").build())
            .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
            .withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.R8_UNORM, ColorTargetState.WRITE_COLOR));
        if (solid) builder.withShaderDefine("SOLID_OPTICAL_FILTER");
        return builder.build();
    }

    private static RenderPipeline submerged(boolean fallback) {
        var multiply = new BlendFunction(BlendFactor.ZERO, BlendFactor.SRC_COLOR, BlendFactor.ZERO, BlendFactor.ONE);
        var builder = RenderPipeline.builder().withLocation(id(fallback ? "pipeline/dielectric_submerged_fallback" : "pipeline/dielectric_submerged"))
                .withVertexShader(id("core/screenquad")).withFragmentShader(id("core/dielectric_submerged"))
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withBindGroupLayout(BindGroupLayout.builder().withUniform("SubmergedFrame", UniformType.UNIFORM_BUFFER)
                        .withSampler("DielectricSampler").withSampler("DepthSampler").build())
                .withColorTargetState(new ColorTargetState(fallback ? Optional.empty() : Optional.of(multiply),
                        GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR));
        if (fallback) builder.withShaderDefine("LIQUID_FALLBACK", 1).withBindGroupLayout(LiquidMedia.FRAME)
                .withBindGroupLayout(BindGroupLayout.builder().withSampler("NativeSampler").withSampler("OpticalDepthSampler")
                        .withSampler("LightSampler").build());
        return builder.build();
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }

    private static final class Section {
        int x, y, z;
        List<OpticalMediumMesh> media;
    }

    private static final class Mesh implements AutoCloseable {
        final GpuBuffer positions, indices;
        final int indexCount;
        final RenderPipeline pipeline;
        long lastUsed;

        Mesh(OpticalMediumMesh source) {
            boolean water = source.hasRasterFaces();
            pipeline = water ? LIQUID_INTERFACE : SOLID_INTERFACE;
            var vertices = source.positionView();
            var elements = source.interfaceIndexView();
            indexCount = elements.remaining();
            var device = RenderSystem.getDevice();
            int vertexBytes = water ? source.rasterVertexCount() * 4 * Integer.BYTES : vertices.remaining() * Float.BYTES;
            var upload = MemoryUtil.memAlloc(Math.max(vertexBytes, indexCount * Integer.BYTES));
            try {
                if (water) {
                    for (int i = 0; i < source.rasterVertexCount(); i++) {
                        upload.putFloat(vertices.get()).putFloat(vertices.get()).putFloat(vertices.get());
                        upload.putInt(source.rasterFace(i));
                    }
                    upload.flip();
                } else {
                    upload.asFloatBuffer().put(vertices);
                    upload.limit(vertexBytes);
                }
                positions = device.createBuffer(() -> "Dielectric interface positions", GpuBuffer.USAGE_VERTEX,
                        upload);
                try {
                    upload.clear().asIntBuffer().put(elements);
                    indices = device.createBuffer(() -> "Dielectric interface indices", GpuBuffer.USAGE_INDEX,
                            upload.limit(indexCount * Integer.BYTES));
                } catch (RuntimeException | Error failure) {
                    positions.close();
                    throw failure;
                }
            } finally {
                MemoryUtil.memFree(upload);
            }
        }

        @Override public void close() { positions.close(); indices.close(); }
    }

    private final ArrayList<Section> visible = new ArrayList<>();
    private final IdentityHashMap<OpticalMediumMesh, Mesh> meshes = new IdentityHashMap<>();
    private final ByteBuffer frameData = ByteBuffer.allocateDirect(FRAME_BYTES).order(ByteOrder.nativeOrder());
    private final ByteBuffer submergedFrameData = ByteBuffer.allocateDirect(SUBMERGED_FRAME_BYTES).order(ByteOrder.nativeOrder());
    private ByteBuffer offsets = ByteBuffer.allocateDirect(16 * ALIGNMENT).order(ByteOrder.nativeOrder());
    private GpuTexture mask;
    private GpuTextureView maskView;
    private int selected;
    private long lastDraw;

    void beginSelection() {
        for (int i = 0; i < selected; i++) visible.get(i).media = null;
        selected = 0;
    }

    void select(List<OpticalMediumMesh> media, int x, int y, int z) {
        boolean hasInterface = false;
        for (var source : media) {
            if (source.interfaceTriangleCount() != 0) { hasInterface = true; break; }
        }
        if (!hasInterface) return;
        if (selected == visible.size()) visible.add(new Section());
        var section = visible.get(selected++);
        section.media = media;
        section.x = x; section.y = y; section.z = z;
    }

    boolean drawSubmerged(RenderTarget target, CameraFrame camera, GpuTextureView radiance, GpuBufferSlice liquidFrame,
            GpuTextureView opaqueColor, GpuTextureView opticalDepth, DielectricProbe probe) {
        var depth = target.getDepthTextureView();
        if (depth == null || target.getColorTexture().getFormat() != GpuFormat.RGBA8_UNORM
                || target.width != camera.width || target.height != camera.height) return false;
        var projection = new Matrix4d().m22(-1).m32(1).mul(matrix(camera.projection()));
        submergedFrameData.clear();
        putMatrix(submergedFrameData, projection);
        putMatrix(submergedFrameData, projection.invert());
        submergedFrameData.flip();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var frameUniform = encoder.transientMemory().uploadGpu(submergedFrameData, ALIGNMENT, GpuBuffer.USAGE_UNIFORM);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        boolean fallback = liquidFrame != null;
        if (probe != null && probe.matches(camera)) probe.submerged(target, false, fallback);
        // Do not attach depth to this pass: it is sampled from the same opaque target, never written.
        try (var pass = encoder.createRenderPass(() -> "MCVulkanRT submerged opaque absorption", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(fallback ? SUBMERGED_WITH_FALLBACK : SUBMERGED);
            pass.setUniform("SubmergedFrame", frameUniform);
            pass.bindTexture("DielectricSampler", radiance, sampler);
            pass.bindTexture("DepthSampler", depth, sampler);
            if (fallback) {
                pass.setUniform("LiquidFrame", liquidFrame);
                pass.bindTexture("NativeSampler", opaqueColor, sampler);
                pass.bindTexture("OpticalDepthSampler", opticalDepth, sampler);
                pass.bindTexture("LightSampler", Minecraft.getInstance().gameRenderer.levelLightmap(), sampler);
            }
            pass.draw(3, 1, 0, 0);
        }
        if (probe != null && probe.matches(camera)) probe.submerged(target, true, fallback);
        return true;
    }

    GpuTextureView draw(RenderTarget target, CameraFrame camera, Matrix4fc terrainView,
            GpuTextureView radiance, GpuTextureView refinement, long frame) {
        if (selected == 0 || camera == null || radiance == null || target == null
                || target.getDepthTextureView() == null || target.getColorTexture().getFormat() != GpuFormat.RGBA8_UNORM
                || target.width != camera.width || target.height != camera.height) return null;
        lastDraw = frame;
        if (mask != null && (mask.getWidth(0) != target.width || mask.getHeight(0) != target.height)) closeMask();
        var device = RenderSystem.getDevice();
        if (mask == null) {
            mask = device.createTexture(() -> "Resolved dielectric coverage", GpuTexture.USAGE_RENDER_ATTACHMENT
                    | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.R8_UNORM, target.width, target.height, 1, 1);
            maskView = device.createTextureView(mask);
        }
        var cameraWorld = matrix(camera.cameraToWorld());
        var projection = new Matrix4d().m22(-1).m32(1).mul(matrix(camera.projection()));
        frameData.clear();
        putMatrix(frameData, new Matrix4d(terrainView));
        putMatrix(frameData, new Matrix4d(projection).invert());
        putMatrix(frameData, new Matrix4d(cameraWorld).invert().m30(0).m31(0).m32(0));
        frameData.putFloat(target.width).putFloat(target.height).putFloat(refinement != null ? 1 : 0).putFloat(0).flip();
        int bytes = Math.multiplyExact(selected, ALIGNMENT);
        if (offsets.capacity() < bytes)
            offsets = ByteBuffer.allocateDirect(Integer.highestOneBit(bytes - 1) << 1).order(ByteOrder.nativeOrder());
        offsets.clear();
        for (int i = 0; i < selected; i++) {
            var section = visible.get(i);
            offsets.position(i * ALIGNMENT);
            offsets.putFloat((float)(section.x - cameraWorld.m30())).putFloat((float)(section.y - cameraWorld.m31()))
                    .putFloat((float)(section.z - cameraWorld.m32())).putFloat(0);
            offsets.putInt(section.x).putInt(section.y).putInt(section.z).putInt(0);
        }
        offsets.limit((selected - 1) * ALIGNMENT + SECTION_BYTES).position(0);
        for (int i = 0; i < selected; i++) {
            for (var source : visible.get(i).media) {
                if (source.interfaceTriangleCount() != 0) meshes.computeIfAbsent(source, Mesh::new).lastUsed = frame;
            }
        }
        var encoder = device.createCommandEncoder();
        // GL configures the MRT draw buffers on the first draw, after attachment clears.
        encoder.clearColorTexture(mask, CLEAR);
        var frameUniform = encoder.transientMemory().uploadGpu(frameData, ALIGNMENT, GpuBuffer.USAGE_UNIFORM);
        var sectionUniforms = encoder.transientMemory().uploadGpu(offsets, ALIGNMENT, GpuBuffer.USAGE_UNIFORM);
        var colorView = target.getColorTextureView();
        var attachments = RenderPassDescriptor.create(() -> "MCVulkanRT dielectric terrain composite")
                .withColorAttachment(colorView).withColorAttachment(maskView)
                .withDepthAttachment(target.getDepthTextureView())
                .withRenderArea(new RenderPass.RenderArea(0, 0, colorView.getWidth(0), colorView.getHeight(0)));
        try (var pass = encoder.createRenderPass(attachments)) {
            pass.setUniform("DielectricFrame", frameUniform);
            pass.setUniform("Globals", RenderSystem.getGlobalSettingsUniform());
            pass.setUniform("Projection", RenderSystem.getProjectionMatrixBuffer());
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("DielectricSampler", radiance, sampler);
            pass.bindTexture("DielectricRefinementSampler", refinement != null ? refinement : radiance, sampler);
            RenderPipeline boundPipeline = null;
            for (int i = 0; i < selected; i++) {
                pass.setUniform("DielectricSection", sectionUniforms.slice((long)i * ALIGNMENT, SECTION_BYTES));
                for (var source : visible.get(i).media) {
                    var mesh = meshes.get(source);
                    if (mesh == null) continue;
                    if (boundPipeline != mesh.pipeline) {
                        pass.setPipeline(mesh.pipeline);
                        boundPipeline = mesh.pipeline;
                    }
                    pass.setVertexBuffer(0, mesh.positions.slice());
                    pass.setIndexBuffer(mesh.indices, IndexType.INT);
                    pass.drawIndexed(mesh.indexCount, 1, 0, 0, 0);
                }
            }
        }
        return maskView;
    }

    void expire(long frame) {
        var it = meshes.values().iterator();
        while (it.hasNext()) {
            var mesh = it.next();
            if (frame - mesh.lastUsed > 180) { mesh.close(); it.remove(); }
        }
        if (mask != null && frame - lastDraw > 180) closeMask();
    }

    private static Matrix4d matrix(double[] rows) {
        var result = new Matrix4d();
        for (int r = 0; r < 4; r++) for (int c = 0; c < 4; c++) result.set(c, r, rows[r * 4 + c]);
        return result;
    }

    private static void putMatrix(ByteBuffer buffer, Matrix4d matrix) {
        for (int c = 0; c < 4; c++) for (int r = 0; r < 4; r++) buffer.putFloat((float)matrix.get(c, r));
    }

    private void closeMask() {
        if (maskView != null) { maskView.close(); maskView = null; }
        if (mask != null) { mask.close(); mask = null; }
    }

    @Override public void close() {
        beginSelection();
        visible.clear();
        for (var mesh : meshes.values()) mesh.close();
        meshes.clear();
        closeMask();
    }
}
