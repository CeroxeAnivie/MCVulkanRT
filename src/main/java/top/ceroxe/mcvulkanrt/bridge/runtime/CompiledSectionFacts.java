package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.util.Arrays;
import java.util.Objects;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

/**
 * Renderer-neutral result of one Minecraft section compilation.
 *
 * <p>This type is intentionally smaller than Minecraft's {@code MeshData} and contains no host
 * object, palette, block state, sprite, or Vulkan handle. A cancelled/failed compiler task must
 * never construct it. Empty geometry is valid and is handled as an explicit removal by the
 * conversion layer.</p>
 */
public record CompiledSectionFacts(
        int sectionX,
        int sectionY,
        int sectionZ,
        long sourceGeneration,
        float[] positions,
        float[] normals,
        float[] tangents,
        float[] textureCoordinates,
        float[] lightmapCoordinates,
        int[] vertexColorsRgba8,
        int[] indices,
        long[] triangleMaterialIds,
        List<TextureAsset> textures,
        List<MaterialAsset> materials
) {
    public CompiledSectionFacts {
        if (sourceGeneration <= 0L) {
            throw new IllegalArgumentException("sourceGeneration must be positive");
        }
        positions = copy(positions, "positions");
        normals = copy(normals, "normals");
        tangents = copy(tangents, "tangents");
        textureCoordinates = copy(textureCoordinates, "textureCoordinates");
        lightmapCoordinates = copy(lightmapCoordinates, "lightmapCoordinates");
        vertexColorsRgba8 = copy(vertexColorsRgba8, "vertexColorsRgba8");
        indices = copy(indices, "indices");
        triangleMaterialIds = copy(triangleMaterialIds, "triangleMaterialIds");
        textures = List.copyOf(Objects.requireNonNull(textures, "textures"));
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        if (positions.length % 3 != 0) {
            throw new IllegalArgumentException("positions must contain xyz triples");
        }
        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException("indices must contain triangle triples");
        }
        if (triangleMaterialIds.length != indices.length / 3) {
            throw new IllegalArgumentException("one material id is required per triangle");
        }
        if ((positions.length == 0) != (indices.length == 0)) {
            throw new IllegalArgumentException("section geometry must be entirely empty or contain vertices and triangles");
        }
        int vertexCount = positions.length / 3;
        if (positions.length != 0 && normals.length != positions.length) {
            throw new IllegalArgumentException("complete geometry requires xyz normals per vertex");
        }
        if (tangents.length != 0 && tangents.length != vertexCount * 4) {
            throw new IllegalArgumentException("tangents must be empty or contain xyzw per vertex");
        }
        if (positions.length != 0 && textureCoordinates.length != vertexCount * 2) {
            throw new IllegalArgumentException("complete geometry requires uv coordinates per vertex");
        }
        if (positions.length != 0 && lightmapCoordinates.length != vertexCount * 2) {
            throw new IllegalArgumentException("complete geometry requires lightmap coordinates per vertex");
        }
        if (positions.length != 0 && vertexColorsRgba8.length != vertexCount) {
            throw new IllegalArgumentException("complete geometry requires one color per vertex");
        }
        for (float position : positions) {
            if (!Float.isFinite(position)) {
                throw new IllegalArgumentException("positions must be finite");
            }
        }
        requireFinite(normals, "normals");
        requireFinite(tangents, "tangents");
        requireFinite(textureCoordinates, "textureCoordinates");
        requireFinite(lightmapCoordinates, "lightmapCoordinates");
        for (int index : indices) {
            if (index < 0 || index >= vertexCount) {
                throw new IllegalArgumentException("triangle index outside vertex range: " + index);
            }
        }
        for (long materialId : triangleMaterialIds) {
            if (materialId < 0L) {
                throw new IllegalArgumentException("triangle material ids must not be negative");
            }
        }
        Map<Long, TextureAsset> textureById = new HashMap<>();
        for (TextureAsset texture : textures) {
            TextureAsset checked = Objects.requireNonNull(texture, "textures element");
            if (textureById.put(checked.id(), checked) != null) {
                throw new IllegalArgumentException("duplicate section texture id: " + checked.id());
            }
        }
        Map<Long, MaterialAsset> materialById = new HashMap<>();
        for (MaterialAsset material : materials) {
            MaterialAsset checked = Objects.requireNonNull(material, "materials element");
            if (materialById.put(checked.id(), checked) != null) {
                throw new IllegalArgumentException("duplicate section material id: " + checked.id());
            }
            requireTexture(checked.baseColorTextureId(), textureById, "base color");
            requireTexture(checked.normalTextureId(), textureById, "normal");
            requireTexture(checked.metallicRoughnessTextureId(), textureById, "metallic/roughness");
            requireTexture(checked.emissiveTextureId(), textureById, "emissive");
        }
        for (long materialId : triangleMaterialIds) {
            if (!materialById.containsKey(materialId)) {
                throw new IllegalArgumentException("missing material definition: " + materialId);
            }
        }
    }

    public boolean hasGeometry() {
        return positions.length != 0;
    }

    public int vertexCount() {
        return positions.length / 3;
    }

    public int triangleCount() {
        return indices.length / 3;
    }

    @Override
    public float[] positions() { return positions.clone(); }

    @Override
    public float[] normals() { return normals.clone(); }

    @Override
    public float[] tangents() { return tangents.clone(); }

    @Override
    public float[] textureCoordinates() { return textureCoordinates.clone(); }

    @Override
    public float[] lightmapCoordinates() { return lightmapCoordinates.clone(); }

    @Override
    public int[] vertexColorsRgba8() { return vertexColorsRgba8.clone(); }

    @Override
    public int[] indices() { return indices.clone(); }

    @Override
    public long[] triangleMaterialIds() { return triangleMaterialIds.clone(); }

    private static float[] copy(float[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }

    private static int[] copy(int[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }

    private static long[] copy(long[] value, String name) {
        return Arrays.copyOf(Objects.requireNonNull(value, name), value.length);
    }

    private static void requireFinite(float[] values, String name) {
        for (float value : values) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException(name + " must be finite");
            }
        }
    }

    private static void requireTexture(long id, Map<Long, TextureAsset> textures, String role) {
        if (id >= 0L && !textures.containsKey(id)) {
            throw new IllegalArgumentException("missing " + role + " texture definition: " + id);
        }
    }
}
