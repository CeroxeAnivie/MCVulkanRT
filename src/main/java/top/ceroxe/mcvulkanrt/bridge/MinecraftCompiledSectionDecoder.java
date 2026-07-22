package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import top.ceroxe.mcvulkanrt.bridge.material.MinecraftMaterialAssetRegistry;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionFacts;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionTracker;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Converts one complete vanilla compiler trace into the renderer's immutable section contract. */
public final class MinecraftCompiledSectionDecoder {
    private static final int VERTICES_PER_QUAD = 4;
    private static final int TRIANGLES_PER_QUAD = 2;
    private static final float FIXED_TO_FLOAT = 1.0F / SectionTriangleMesh.POSITION_SCALE;

    private final MinecraftMaterialAssetRegistry materials;

    public MinecraftCompiledSectionDecoder(MinecraftMaterialAssetRegistry materials) {
        this.materials = Objects.requireNonNull(materials, "materials");
    }

    /**
     * Decodes only canonical, fully attributed quads. Unknown texture or vertex semantics are a
     * hard rejection: substituting a missing texture here would make a broken producer appear to
     * be a valid scene generation and move the defect into shaders and presentation.
     */
    public CompiledSectionFacts decode(
            CompiledSectionTracker.Ticket ticket,
            SectionRenderTrace trace
    ) {
        CompiledSectionTracker.Ticket checkedTicket = Objects.requireNonNull(ticket, "ticket");
        SectionRenderTrace checkedTrace = Objects.requireNonNull(trace, "trace");
        if (checkedTrace.key().x() != checkedTicket.coordinate().x()
                || checkedTrace.key().y() != checkedTicket.coordinate().y()
                || checkedTrace.key().z() != checkedTicket.coordinate().z()) {
            throw new IllegalArgumentException("compiled trace does not match its section ticket");
        }

        int quadCount = checkedTrace.quads().size();
        int vertexCount = Math.multiplyExact(quadCount, VERTICES_PER_QUAD);
        int triangleCount = Math.multiplyExact(quadCount, TRIANGLES_PER_QUAD);
        float[] positions = new float[Math.multiplyExact(vertexCount, 3)];
        float[] normals = new float[positions.length];
        float[] textureCoordinates = new float[Math.multiplyExact(vertexCount, 2)];
        float[] lightmapCoordinates = new float[Math.multiplyExact(vertexCount, 2)];
        int[] vertexColors = new int[vertexCount];
        int[] indices = new int[Math.multiplyExact(triangleCount, 3)];
        long[] triangleMaterials = new long[triangleCount];
        Map<Long, TextureAsset> referencedTextures = new LinkedHashMap<>();
        Map<Long, MaterialAsset> referencedMaterials = new LinkedHashMap<>();

        for (int quadIndex = 0; quadIndex < quadCount; quadIndex++) {
            SectionRenderTrace.Quad quad = checkedTrace.quads().get(quadIndex);
            int[] fixedPositions = quad.positions();
            int[] uv16 = quad.uv0();
            int[] argbColors = quad.colors();
            int[] packedLightmaps = quad.lightmaps();
            requireKnown(quad.textureId(), "texture id", quadIndex);
            requireKnown(quad.normalOct16(), "normal", quadIndex);
            requireKnown(uv16, "texture coordinate", quadIndex);
            requireKnown(argbColors, "vertex color", quadIndex);
            requireKnown(packedLightmaps, "lightmap", quadIndex);

            MaterialAsset.BlendMode blendMode = blendMode(quad.layer(), quadIndex);
            MinecraftMaterialAssetRegistry.MaterialGeneration material = materials.resolve(
                    quad.textureId(), blendMode, 0, 0.0F, true
            );
            referencedTextures.put(material.texture().id(), material.texture());
            referencedMaterials.put(material.material().id(), material.material());

            int vertexBase = quadIndex * VERTICES_PER_QUAD;
            float[] normal = faceNormal(fixedPositions, quadIndex);
            for (int vertex = 0; vertex < VERTICES_PER_QUAD; vertex++) {
                int sourcePosition = vertex * 3;
                int destinationPosition = (vertexBase + vertex) * 3;
                positions[destinationPosition] = fixedPositions[sourcePosition] * FIXED_TO_FLOAT;
                positions[destinationPosition + 1] = fixedPositions[sourcePosition + 1] * FIXED_TO_FLOAT;
                positions[destinationPosition + 2] = fixedPositions[sourcePosition + 2] * FIXED_TO_FLOAT;
                normals[destinationPosition] = normal[0];
                normals[destinationPosition + 1] = normal[1];
                normals[destinationPosition + 2] = normal[2];

                int sourceUv = vertex * 2;
                int destinationUv = (vertexBase + vertex) * 2;
                textureCoordinates[destinationUv] = uv16[sourceUv] / 65535.0F;
                textureCoordinates[destinationUv + 1] = uv16[sourceUv + 1] / 65535.0F;
                int packedLightmap = packedLightmaps[vertex];
                // AO emits LightCoordsUtil.smoothPack values in [0, 240]. Keeping all eight
                // bits is required because Vanilla samples between adjacent 16x16 LUT texels.
                lightmapCoordinates[destinationUv] = (packedLightmap >>> 16 & 0xff) / 240.0F;
                lightmapCoordinates[destinationUv + 1] = (packedLightmap & 0xff) / 240.0F;
                vertexColors[vertexBase + vertex] = argbToRgba8(argbColors[vertex]);
            }

            int indexBase = quadIndex * 6;
            indices[indexBase] = vertexBase;
            indices[indexBase + 1] = vertexBase + 1;
            indices[indexBase + 2] = vertexBase + 2;
            indices[indexBase + 3] = vertexBase;
            indices[indexBase + 4] = vertexBase + 2;
            indices[indexBase + 5] = vertexBase + 3;
            int triangleBase = quadIndex * TRIANGLES_PER_QUAD;
            triangleMaterials[triangleBase] = material.material().id();
            triangleMaterials[triangleBase + 1] = material.material().id();
        }

        return new CompiledSectionFacts(
                checkedTicket.coordinate().x(),
                checkedTicket.coordinate().y(),
                checkedTicket.coordinate().z(),
                checkedTicket.generation(),
                positions,
                normals,
                new float[0],
                textureCoordinates,
                lightmapCoordinates,
                vertexColors,
                indices,
                triangleMaterials,
                List.copyOf(referencedTextures.values()),
                List.copyOf(referencedMaterials.values())
        );
    }

    private static MaterialAsset.BlendMode blendMode(int layer, int quadIndex) {
        ChunkSectionLayer[] layers = ChunkSectionLayer.values();
        if (layer < 0 || layer >= layers.length) {
            throw incomplete("render layer", quadIndex, layer);
        }
        return switch (layers[layer]) {
            case SOLID -> MaterialAsset.BlendMode.OPAQUE;
            case CUTOUT -> MaterialAsset.BlendMode.MASKED;
            case TRANSLUCENT -> MaterialAsset.BlendMode.TRANSLUCENT;
        };
    }

    private static float[] faceNormal(int[] positions, int quadIndex) {
        double ax = positions[3] - (double) positions[0];
        double ay = positions[4] - (double) positions[1];
        double az = positions[5] - (double) positions[2];
        double bx = positions[6] - (double) positions[0];
        double by = positions[7] - (double) positions[1];
        double bz = positions[8] - (double) positions[2];
        double nx = ay * bz - az * by;
        double ny = az * bx - ax * bz;
        double nz = ax * by - ay * bx;
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!Double.isFinite(length) || length <= 1.0e-12) {
            throw new IncompleteSectionException("compiled quad " + quadIndex + " is degenerate");
        }
        return new float[]{(float) (nx / length), (float) (ny / length), (float) (nz / length)};
    }

    private static void requireKnown(int value, String field, int quadIndex) {
        if (value == SectionRenderTrace.UNKNOWN) {
            throw incomplete(field, quadIndex, value);
        }
    }

    private static void requireKnown(int[] values, String field, int quadIndex) {
        for (int value : values) {
            requireKnown(value, field, quadIndex);
        }
    }

    private static IncompleteSectionException incomplete(String field, int quadIndex, int value) {
        return new IncompleteSectionException(
                "compiled quad " + quadIndex + " has incomplete " + field + ": " + value
        );
    }

    private static int argbToRgba8(int argb) {
        return (argb >>> 16 & 0xff)
                | (argb >>> 8 & 0xff) << 8
                | (argb & 0xff) << 16
                | (argb >>> 24 & 0xff) << 24;
    }

    /** Expected producer incompleteness; callers may reject this generation without killing MC. */
    public static final class IncompleteSectionException extends IllegalArgumentException {
        public IncompleteSectionException(String message) {
            super(message);
        }
    }
}
