package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms.ChunkSectionInfo;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

/** Render-thread selection of the current frame's original resource-pack models. */
public final class OpticalFallbackDraw {
    private static final ArrayList<Section> selected = new ArrayList<>();
    private static GpuTextureView atlas;
    private static GpuSampler sampler;
    private static final int OPAQUE = 1, TRANSLUCENT = 2;
    private static int available, drawn;

    private record Section(OpticalFallbackMesh mesh, int x, int y, int z, float visibility) {}
    private record Staged(int section, OpticalFallbackMesh.Draw source, GpuBufferSlice vertices, GpuBufferSlice indices) {}
    private static Matrix4fc terrainView;
    private static Vec3 camera;

    private OpticalFallbackDraw() {}

    public static void begin(Matrix4fc view, Vec3 cameraPosition) {
        end();
        terrainView = view;
        camera = cameraPosition;
    }

    public static void end() {
        selected.clear();
        available = drawn = 0;
        terrainView = null;
        camera = null;
        atlas = null;
        sampler = null;
    }

    public static void select(OpticalFallbackMesh mesh, int x, int y, int z, float visibility) {
        if (mesh.isEmpty()) return;
        if (mesh.layer(ChunkSectionLayer.SOLID) != null || mesh.layer(ChunkSectionLayer.CUTOUT) != null) available |= OPAQUE;
        if (mesh.layer(ChunkSectionLayer.TRANSLUCENT) != null) available |= TRANSLUCENT;
        selected.add(new Section(mesh, x, y, z, visibility));
    }

    public static boolean hasModels() { return available != 0; }

    public static void bindAtlas(GpuTextureView view, GpuSampler chunkSampler) {
        atlas = view;
        sampler = chunkSampler;
    }

    public static void drawOpaque() { draw(ChunkSectionLayerGroup.OPAQUE, OPAQUE); }
    public static void drawTranslucent() { draw(ChunkSectionLayerGroup.TRANSLUCENT, TRANSLUCENT); }

    private static void draw(ChunkSectionLayerGroup group, int bit) {
        if ((available & ~drawn & bit) == 0 || atlas == null) return;
        var info = new ChunkSectionInfo[selected.size()];
        int atlasWidth = atlas.getWidth(0), atlasHeight = atlas.getHeight(0);
        for (int index = 0; index < info.length; index++) {
            var section = selected.get(index);
            info[index] = new ChunkSectionInfo(terrainView, section.x, section.y, section.z,
                    section.visibility, atlasWidth, atlasHeight);
        }
        var sectionUniforms = RenderSystem.getDynamicUniforms().writeChunkSections(info);
        var target = group.outputTarget();
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        // Lazy transient upload: healthy optical frames never allocate fallback GPU storage.
        var layers = group.layers();
        var batches = new ArrayList<ArrayList<Staged>>(layers.length);
        boolean updateAnimations = VisibleBlockAnimations.enabled();
        int maxSequential = 0;
        for (var layer : layers) {
            var batch = new ArrayList<Staged>();
            batches.add(batch);
            for (int index = 0; index < info.length; index++) {
                int section = bit == TRANSLUCENT ? info.length - 1 - index : index;
                var selectedSection = selected.get(section);
                var source = selectedSection.mesh.layer(layer);
                if (source == null) continue;
                if (updateAnimations) VisibleBlockAnimations.mark(source.animations());
                var vertices = encoder.transientMemory().allocateGpuMapped(source.vertices().length, 4, GpuBuffer.USAGE_VERTEX);
                var vertexSlice = vertices.slice();
                try (vertices) { vertices.data().put(source.vertices()); }
                GpuBufferSlice indexSlice = null;
                int indexBytes = source.indexBytes();
                if (indexBytes == 0) maxSequential = Math.max(maxSequential, source.count());
                else {
                    var indices = encoder.transientMemory().allocateGpuMapped(indexBytes, 4, GpuBuffer.USAGE_INDEX);
                    indexSlice = indices.slice();
                    // This mesh is separate from the chunk index buffer that Minecraft re-sorts on camera movement.
                    try (indices) {
                        source.writeIndices(indices.data(), (float)(camera.x - selectedSection.x),
                                (float)(camera.y - selectedSection.y), (float)(camera.z - selectedSection.z));
                    }
                }
                batch.add(new Staged(section, source, vertexSlice, indexSlice));
            }
        }
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        var defaultIndices = maxSequential == 0 ? null : sequential.getBuffer(maxSequential);
        var defaultType = maxSequential == 0 ? null : sequential.type();
        if (updateAnimations) VisibleBlockAnimations.flush();
        try (var pass = encoder.createRenderPass(() -> "Optical model fallback", target.getColorTextureView(),
                Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.bindTexture("Sampler0", atlas, sampler);
            pass.bindTexture("Sampler2", Minecraft.getInstance().gameRenderer.lightmap(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            for (int i = 0; i < layers.length; i++) {
                var batch = batches.get(i);
                if (batch.isEmpty()) continue;
                pass.setPipeline(layers[i].pipeline());
                for (var entry : batch) {
                    pass.setUniform("ChunkSection", sectionUniforms[entry.section]);
                    pass.setVertexBuffer(0, entry.vertices);
                    var indices = entry.indices;
                    var type = indices == null ? defaultType : entry.source.type();
                    pass.setIndexBuffer(indices == null ? defaultIndices : indices.buffer(), type);
                    pass.drawIndexed(entry.source.count(), 1, indices == null ? 0 : Math.toIntExact(indices.offset() / type.bytes), 0, 0);
                }
            }
        }
        drawn |= bit;
    }
}
