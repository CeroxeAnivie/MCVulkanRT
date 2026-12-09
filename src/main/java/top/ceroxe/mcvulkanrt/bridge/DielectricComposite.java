package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;

import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;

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

/** Resolves traced dielectric interfaces onto their native targets. */
final class DielectricComposite implements AutoCloseable {
    private static final int ALIGNMENT = 256;
    private static final int FRAME_BYTES = 208;
    private static final int SECTION_BYTES = 32;
    private static final Vector4f CLEAR = new Vector4f();
    // The host and optical meshes rasterize the same interface independently.
    // On reversed D32F depth, a small positive raster bias lets the optical draw
    // win that numerical tie without relaxing the test against foreground geometry.
    private static final float COPLANAR_DEPTH_BIAS_UNITS = 32.0f;
    private static final float VANILLA_WATER_TOP_OFFSET = -.001f;
    private enum LightReturn { TRACED, FILTER, WINDOW, WATER }
    private static final RenderPipeline WINDOW_INTERFACE=interfacePipeline(LightReturn.WINDOW);
    private static final RenderPipeline SOLID_INTERFACE=interfacePipeline(LightReturn.TRACED), COLOURED_INTERFACE=interfacePipeline(LightReturn.FILTER), WATER_INTERFACE=interfacePipeline(LightReturn.WATER);

    private static RenderPipeline interfacePipeline(LightReturn mode) {
        boolean window=mode==LightReturn.WINDOW, coloured=mode==LightReturn.FILTER||window, water=mode==LightReturn.WATER;
        var vertices = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGB32_FLOAT);
        var bindings=BindGroupLayout.builder().withUniform("DielectricFrame",UniformType.UNIFORM_BUFFER)
                .withUniform("DielectricSection",UniformType.UNIFORM_BUFFER).withUniform("Fog",UniformType.UNIFORM_BUFFER)
                .withUniform("Globals",UniformType.UNIFORM_BUFFER).withUniform("Projection",UniformType.UNIFORM_BUFFER)
                .withSampler("DielectricSampler").withSampler("DielectricRefinementSampler");
        if(coloured)bindings.withUniform("BounceFrame",UniformType.UNIFORM_BUFFER).withUniform("FilterMaterial",UniformType.UNIFORM_BUFFER).withSampler("HistorySampler").withSampler("SceneSampler").withSampler("ReceiverMaterialSampler");
        if(water)bindings.withUniform("FilterMaterial",UniformType.UNIFORM_BUFFER).withUniform("BounceFrame",UniformType.UNIFORM_BUFFER).withSampler("InSampler").withSampler("ReceiverMaterialSampler").withSampler("SceneSampler");
        if(window)bindings.withSampler("BackdropColor").withSampler("BackdropDepth");
        var builder = RenderPipeline.builder()
            .withLocation(id(water?"pipeline/dielectric_water_light":window?"pipeline/dielectric_window":coloured?"pipeline/dielectric_colour":"pipeline/dielectric_solid"))
            .withVertexShader(id("core/dielectric_composite")).withFragmentShader(id("core/dielectric_composite"))
            .withVertexBinding(0, vertices.build())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true, 0, COPLANAR_DEPTH_BIAS_UNITS))
            .withBindGroupLayout(bindings.build())
            .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_ALL))
            .withColorTargetState(1, new ColorTargetState(Optional.empty(), GpuFormat.R8_UNORM, ColorTargetState.WRITE_COLOR));
        if(coloured)builder.withShaderDefine("LOCAL_FILTER");
        if(window)builder.withShaderDefine("PLANAR_WINDOW");
        if(water)builder.withShaderDefine("TRANSMITTED_FILL");
        return builder.build();
    }

    private static Identifier id(String path) { return Identifier.fromNamespaceAndPath("mcvulkanrt", path); }

    private static final class Section {
        int x, y, z, waterSlot, waterTopVertices;
        List<OpticalMediumMesh> media;
    }

    private final class Mesh implements AutoCloseable {
        final GpuBuffer positions, indices;
        final int indexCount;
        final boolean stained;
        GpuBufferSlice filter;

        long lastUsed;

        Mesh(OpticalMediumMesh source) {
            indexCount = source.rasterIndexCount();
            stained=source.profileId().startsWith("stained_glass:") && !source.hasWaterSurfaceRange();
            var device = RenderSystem.getDevice();
            int vertexBytes = source.rasterVertexCount() * 3 * Float.BYTES;
            var upload = MemoryUtil.memAlloc(Math.max(vertexBytes, indexCount * Integer.BYTES));
            try {
                source.writeRasterPositions(upload.asFloatBuffer());
                upload.limit(vertexBytes);
                positions = device.createBuffer(() -> "Dielectric interface positions", GpuBuffer.USAGE_VERTEX,
                        upload);
                try {
                    source.writeRasterIndices(upload.clear().asIntBuffer());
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
    private final java.util.Map<top.ceroxe.rt.renderer.api.Medium,GpuBuffer> filters=new java.util.HashMap<>();
    private final ByteBuffer filterData=ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
    private GpuBuffer makeFilter(top.ceroxe.rt.renderer.api.Medium medium){
        var a=medium.absorption();filterData.clear();filterData.putFloat((float)Math.exp(-a.red())).putFloat((float)Math.exp(-a.green())).putFloat((float)Math.exp(-a.blue())).putFloat(medium.indexOfRefraction()).flip();
        return RenderSystem.getDevice().createBuffer(()->"MCVulkanRT optical filter pigment",GpuBuffer.USAGE_UNIFORM,filterData);
    }
    private final ByteBuffer frameData = ByteBuffer.allocateDirect(FRAME_BYTES).order(ByteOrder.nativeOrder());
    private ByteBuffer offsets = ByteBuffer.allocateDirect(16 * ALIGNMENT).order(ByteOrder.nativeOrder());
    private GpuTexture mask;
    private GpuTextureView maskView;
    private int selected;
    private long lastDraw;

    void beginSelection() {
        for (int i = 0; i < selected; i++) visible.get(i).media = null;
        selected = 0;
    }

    int selectedSections() { return selected; }
    boolean nearFilter(CameraFrame eye){
        for(int i=0;i<selected;i++){
            var s=visible.get(i);
            if(Math.abs(s.x+8-eye.x())>16 || Math.abs(s.y+8-eye.y())>16 || Math.abs(s.z+8-eye.z())>16)continue;
            for(var m:s.media)if(m.rasterIndexCount()!=0 && m.profileId().startsWith("stained_glass:"))return true;
        }
        return false;
    }
    int selectedMeshes() {
        int count = 0;
        for (int i = 0; i < selected; i++) for (var source : visible.get(i).media)
            if (source.rasterIndexCount() != 0) count++;
        return count;
    }

    void select(List<OpticalMediumMesh> media, int x, int y, int z) {
        boolean hasInterface = false;
        for (var source : media) {
            if (source.rasterIndexCount() != 0) { hasInterface = true; break; }
        }
        if (!hasInterface) return;
        if (selected == visible.size()) visible.add(new Section());
        var section = visible.get(selected++);
        section.media = media;
        section.x = x; section.y = y; section.z = z;
    }

    GpuTextureView draw(RenderTarget target, CameraFrame camera, Matrix4fc terrainView,
            GpuTextureView radiance, GpuTextureView refinement, long frame, GpuTextureView backdrop, GpuTextureView backdropDepth) {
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
        var backing=TerrainDiffuseReceiver.current();
        frameData.putFloat(target.width).putFloat(target.height).putFloat(refinement != null ? 1 : 0)
                .putFloat(WorldAtmosphere.airView()?(backing!=null?2:1):0).flip();
        int slots = selected;
        for (int i = 0; i < selected; i++) {
            var section = visible.get(i);
            section.waterSlot = -1;
            for (var source : section.media) {
                if (source.hasWaterSurfaceRange() && source.rasterIndexCount() != 0) {
                    section.waterSlot = slots++;
                    section.waterTopVertices = source.waterTopVertices();
                    break;
                }
            }
        }
        int bytes = Math.multiplyExact(slots, ALIGNMENT);
        if (offsets.capacity() < bytes)
            offsets = ByteBuffer.allocateDirect(Integer.highestOneBit(bytes - 1) << 1).order(ByteOrder.nativeOrder());
        offsets.clear();
        for (int i = 0; i < selected; i++) {
            var section = visible.get(i);
            writeSection(i, section, cameraWorld, 0);
            if (section.waterSlot >= 0) writeSection(section.waterSlot, section, cameraWorld, VANILLA_WATER_TOP_OFFSET);
        }
        offsets.limit((slots - 1) * ALIGNMENT + SECTION_BYTES).position(0);
        for (int i = 0; i < selected; i++) {
            for (var source : visible.get(i).media) {
                if(source.rasterIndexCount()==0)continue;
                var mesh=meshes.computeIfAbsent(source,Mesh::new);mesh.lastUsed=frame;
                if((mesh.stained || source.hasWaterSurfaceRange()) && mesh.filter==null)mesh.filter=filters.computeIfAbsent(source.medium(),this::makeFilter).slice();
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
            pass.setUniform("Fog", RenderSystem.getShaderFog());
            pass.setUniform("Globals", RenderSystem.getGlobalSettingsUniform());
            pass.setUniform("Projection", RenderSystem.getProjectionMatrixBuffer());
            var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.bindTexture("DielectricSampler", radiance, sampler);
            if(backdrop!=null){pass.bindTexture("BackdropColor",backdrop,sampler);pass.bindTexture("BackdropDepth",backdropDepth,sampler);}
            pass.bindTexture("DielectricRefinementSampler", refinement != null ? refinement : radiance, sampler);
            var local=WorldAtmosphere.localLightFrame();
            var fill=WorldAtmosphere.incidentLight();
            if(fill!=null)pass.bindTexture("InSampler",fill,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            if(local!=null){
                pass.setUniform("BounceFrame",local);
                pass.bindTexture("HistorySampler",WorldBounceField.view(),sampler);
                pass.bindTexture("ReceiverMaterialSampler",backing!=null?backing:radiance,sampler);
                pass.bindTexture("SceneSampler",SectionIrradiance.view(),RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            }
            RenderPipeline bound=null;
            GpuBufferSlice filter=null;
            for (int i = 0; i < selected; i++) {
                var section = visible.get(i);
                int boundSlot = -1;
                for (var source : section.media) {
                    var mesh = meshes.get(source);
                    if (mesh == null) continue;
                    var pipeline=fill!=null && backing!=null && source.hasWaterSurfaceRange()?WATER_INTERFACE:local!=null && mesh.stained?(backdrop!=null?WINDOW_INTERFACE:COLOURED_INTERFACE):SOLID_INTERFACE;
                    if(bound!=pipeline){pass.setPipeline(pipeline);bound=pipeline;}
                    if(pipeline!=SOLID_INTERFACE && mesh.filter!=filter){filter=mesh.filter;pass.setUniform("FilterMaterial",filter);}
                    int slot = source.hasWaterSurfaceRange() ? section.waterSlot : i;
                    if (boundSlot != slot) {
                        pass.setUniform("DielectricSection", sectionUniforms.slice((long) slot * ALIGNMENT, SECTION_BYTES));
                        boundSlot = slot;
                    }
                    pass.setVertexBuffer(0, mesh.positions.slice());
                    pass.setIndexBuffer(mesh.indices, IndexType.INT);
                    pass.drawIndexed(mesh.indexCount, 1, 0, 0, 0);
                }
            }
        }
        return maskView;
    }

    private void writeSection(int slot, Section section, Matrix4d cameraWorld, float renderOffset) {
        offsets.position(slot * ALIGNMENT);
        offsets.putFloat((float) (section.x - cameraWorld.m30())).putFloat((float) (section.y - cameraWorld.m31()))
                .putFloat((float) (section.z - cameraWorld.m32())).putFloat(renderOffset);
        offsets.putInt(section.x).putInt(section.y).putInt(section.z).putInt(renderOffset==0?0:section.waterTopVertices);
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
        filters.values().forEach(GpuBuffer::close);filters.clear();
        closeMask();
    }
}
