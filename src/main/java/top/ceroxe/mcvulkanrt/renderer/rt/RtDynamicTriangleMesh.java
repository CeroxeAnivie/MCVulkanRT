package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import top.ceroxe.mcvulkanrt.renderer.scene.RtTextureCatalog;
import top.ceroxe.mcvulkanrt.renderer.scene.VanillaQuadLighting;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Renderer-owned dynamic triangle payload for the RT scene.
 *
 * <p>This is intentionally not a Minecraft object wrapper. It is the first
 * MC-free geometry contract that lets entity/drop-like facts participate in the
 * same BLAS/TLAS/material-table path as terrain. The generated cube impostor is
 * a temporary model source; the ownership and lifetime contract is the important
 * piece that later real vanilla model extraction will reuse.</p>
 */
final class RtDynamicTriangleMesh {
    private static final int COMPONENTS_PER_VERTEX = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int INDICES_PER_FACE = 6;
    private static final int INTS_PER_FACE_RECORD = 12;

    private final long revision;
    private final float[] vertexPositions;
    private final int[] indices;
    private final RtSceneMaterialTable.SectionMaterial material;
    private final int primitiveCount;

    private RtDynamicTriangleMesh(
            long revision,
            float[] vertexPositions,
            int[] indices,
            RtSceneMaterialTable.SectionMaterial material,
            int primitiveCount
    ) {
        if (revision <= 0L) {
            throw new IllegalArgumentException("dynamic mesh revision must be positive");
        }
        this.revision = revision;
        this.vertexPositions = Objects.requireNonNull(vertexPositions, "vertexPositions").clone();
        this.indices = Objects.requireNonNull(indices, "indices").clone();
        this.material = Objects.requireNonNull(material, "material");
        if (this.vertexPositions.length == 0 || this.vertexPositions.length % COMPONENTS_PER_VERTEX != 0) {
            throw new IllegalArgumentException("dynamic vertex positions must contain XYZ triples");
        }
        if (this.indices.length == 0 || this.indices.length % 3 != 0) {
            throw new IllegalArgumentException("dynamic indices must contain triangle triples");
        }
        if (material.faceCount() * INDICES_PER_FACE != this.indices.length) {
            throw new IllegalArgumentException("dynamic material faces must match index buffer faces");
        }
        int vertexCount = this.vertexPositions.length / COMPONENTS_PER_VERTEX;
        for (int index : this.indices) {
            if (index < 0 || index >= vertexCount) {
                throw new IllegalArgumentException("dynamic triangle index outside vertex buffer: " + index);
            }
        }
        if (primitiveCount <= 0) {
            throw new IllegalArgumentException("dynamic mesh primitive count must be positive");
        }
        this.primitiveCount = primitiveCount;
    }

    static RtDynamicTriangleMesh fromScene(DynamicRenderScene scene) {
        Objects.requireNonNull(scene, "scene");
        if (scene.revision() <= 0L) {
            throw new IllegalArgumentException("dynamic scene geometry requires a positive revision");
        }
        int tlasPrimitiveCount = 0;
        for (DynamicRenderScene.DynamicPrimitive primitive : scene.primitives()) {
            if (primitive.usesTlasGeometry()) {
                tlasPrimitiveCount++;
            }
        }
        if (tlasPrimitiveCount == 0) {
            return null;
        }

        MeshBuilder builder = new MeshBuilder(scene.revision(), tlasPrimitiveCount);
        for (DynamicRenderScene.DynamicPrimitive primitive : scene.primitives()) {
            if (primitive.usesTlasGeometry()) {
                builder.addPrimitive(primitive);
            }
        }
        return builder.build();
    }

    long revision() {
        return revision;
    }

    float[] vertexPositions() {
        return vertexPositions.clone();
    }

    int[] indices() {
        return indices.clone();
    }

    RtSceneMaterialTable.SectionMaterial material() {
        return material;
    }

    int primitiveCount() {
        return primitiveCount;
    }

    int faceCount() {
        return material.faceCount();
    }

    int triangleCount() {
        return indices.length / 3;
    }

    long estimatedBytes() {
        return (long) vertexPositions.length * Float.BYTES
                + (long) indices.length * Integer.BYTES
                + (long) material.faceCount() * INTS_PER_FACE_RECORD * Integer.BYTES;
    }

    private static final class MeshBuilder {
        private final long revision;
        private final int primitiveCount;
        private final List<Float> vertices;
        private final List<Integer> indices;
        private final List<Integer> faceRecords;

        private MeshBuilder(long revision, int primitiveCount) {
            this.revision = revision;
            this.primitiveCount = primitiveCount;
            this.vertices = new ArrayList<>(primitiveCount * 6 * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX);
            this.indices = new ArrayList<>(primitiveCount * 6 * INDICES_PER_FACE);
            this.faceRecords = new ArrayList<>(primitiveCount * 6 * INTS_PER_FACE_RECORD);
        }

        private void addPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
            Objects.requireNonNull(primitive, "primitive");
            float halfExtent = Math.max(primitive.radius() * 0.5F, 0.025F);
            float centerX = finiteFloat(primitive.x(), "primitive.x");
            float centerY = finiteFloat(primitive.y(), "primitive.y");
            float centerZ = finiteFloat(primitive.z(), "primitive.z");
            int rgb24 = primitiveMapColor(primitive);
            int blockStateId = primitiveBlockStateId(primitive);
            int textureId = Math.max(0, primitive.textureKey());
            int lightEmission = Math.max(0, Math.min(15, (primitive.packedLight() >>> 20) & 0xF));

            addFace(
                    FaceDirection.NEGATIVE_X,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX - halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX - halfExtent, centerY - halfExtent, centerZ + halfExtent,
                    centerX - halfExtent, centerY + halfExtent, centerZ + halfExtent,
                    centerX - halfExtent, centerY + halfExtent, centerZ - halfExtent
            );
            addFace(
                    FaceDirection.POSITIVE_X,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX + halfExtent, centerY - halfExtent, centerZ + halfExtent,
                    centerX + halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ - halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ + halfExtent
            );
            addFace(
                    FaceDirection.NEGATIVE_Y,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX - halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX + halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX + halfExtent, centerY - halfExtent, centerZ + halfExtent,
                    centerX - halfExtent, centerY - halfExtent, centerZ + halfExtent
            );
            addFace(
                    FaceDirection.POSITIVE_Y,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX - halfExtent, centerY + halfExtent, centerZ + halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ + halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ - halfExtent,
                    centerX - halfExtent, centerY + halfExtent, centerZ - halfExtent
            );
            addFace(
                    FaceDirection.NEGATIVE_Z,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX + halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX - halfExtent, centerY - halfExtent, centerZ - halfExtent,
                    centerX - halfExtent, centerY + halfExtent, centerZ - halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ - halfExtent
            );
            addFace(
                    FaceDirection.POSITIVE_Z,
                    blockStateId,
                    rgb24,
                    textureId,
                    lightEmission,
                    centerX - halfExtent, centerY - halfExtent, centerZ + halfExtent,
                    centerX + halfExtent, centerY - halfExtent, centerZ + halfExtent,
                    centerX + halfExtent, centerY + halfExtent, centerZ + halfExtent,
                    centerX - halfExtent, centerY + halfExtent, centerZ + halfExtent
            );
        }

        private void addFace(
                FaceDirection direction,
                int blockStateId,
                int rgb24,
                int textureId,
                int lightEmission,
                float x0,
                float y0,
                float z0,
                float x1,
                float y1,
                float z1,
                float x2,
                float y2,
                float z2,
                float x3,
                float y3,
                float z3
        ) {
            int vertexBase = vertices.size() / COMPONENTS_PER_VERTEX;
            addVertex(x0, y0, z0);
            addVertex(x1, y1, z1);
            addVertex(x2, y2, z2);
            addVertex(x3, y3, z3);
            indices.add(vertexBase);
            indices.add(vertexBase + 1);
            indices.add(vertexBase + 2);
            indices.add(vertexBase);
            indices.add(vertexBase + 2);
            indices.add(vertexBase + 3);

            faceRecords.add(blockStateId);
            faceRecords.add(packFaceMetadata(0, direction.ordinal(), lightEmission, 1));
            faceRecords.add(rgb24 & 0x00FF_FFFF);
            faceRecords.add(packTextureInfo(textureId, false));
            faceRecords.add(RtTextureCatalog.packUv16(0.0F, 0.0F));
            faceRecords.add(RtTextureCatalog.packUv16(1.0F, 0.0F));
            faceRecords.add(RtTextureCatalog.packUv16(1.0F, 1.0F));
            faceRecords.add(RtTextureCatalog.packUv16(0.0F, 1.0F));
            int smoothLight = VanillaQuadLighting.SMOOTH_LIGHT_MAX;
            int vertexLighting = VanillaQuadLighting.packVertex(
                    smoothLight,
                    smoothLight,
                    VanillaQuadLighting.cardinalShade(direction)
            );
            faceRecords.add(vertexLighting);
            faceRecords.add(vertexLighting);
            faceRecords.add(vertexLighting);
            faceRecords.add(vertexLighting);
        }

        private void addVertex(float x, float y, float z) {
            vertices.add(x);
            vertices.add(y);
            vertices.add(z);
        }

        private RtDynamicTriangleMesh build() {
            float[] packedVertices = new float[vertices.size()];
            for (int index = 0; index < vertices.size(); index++) {
                packedVertices[index] = vertices.get(index);
            }
            int[] packedIndices = new int[indices.size()];
            for (int index = 0; index < indices.size(); index++) {
                packedIndices[index] = indices.get(index);
            }
            int[] packedFaceRecords = new int[faceRecords.size()];
            for (int index = 0; index < faceRecords.size(); index++) {
                packedFaceRecords[index] = faceRecords.get(index);
            }
            return new RtDynamicTriangleMesh(
                    revision,
                    packedVertices,
                    packedIndices,
                    new RtSceneMaterialTable.SectionMaterial(packedFaceRecords),
                    primitiveCount
            );
        }
    }

    private static int primitiveBlockStateId(DynamicRenderScene.DynamicPrimitive primitive) {
        long idFold = primitive.id() ^ (primitive.id() >>> 32);
        return 0x0100_0000
                | ((primitive.kind().ordinal() & 0xFF) << 16)
                | ((primitive.geometryKind().ordinal() & 0xFF) << 8)
                | ((int) idFold & 0xFF);
    }

    private static int primitiveMapColor(DynamicRenderScene.DynamicPrimitive primitive) {
        int materialKey = primitive.materialKey();
        if ((materialKey & 0xFF00_0000) != 0) {
            int red = materialKey & 0xFF;
            int green = (materialKey >>> 8) & 0xFF;
            int blue = (materialKey >>> 16) & 0xFF;
            return (red << 16) | (green << 8) | blue;
        }
        int value = (int) (primitive.id() * 0x9E37_79B9L)
                ^ primitive.kind().ordinal() * 0x632B_E59B
                ^ primitive.geometryKind().ordinal() * 0x8515_7AF5
                ^ primitive.textureKey() * 0x58F3_8DED
                ^ materialKey;
        int red = 96 + (value & 0x7F);
        int green = 96 + ((value >>> 8) & 0x7F);
        int blue = 96 + ((value >>> 16) & 0x7F);
        return (red << 16) | (green << 8) | blue;
    }

    private static int packFaceMetadata(int fluidAmount, int faceDirection, int lightEmission, int materialFlags) {
        return (fluidAmount & 0xFF)
                | ((faceDirection & 0xFF) << 8)
                | ((lightEmission & 0xFF) << 16)
                | ((materialFlags & 0xFF) << 24);
    }

    private static int packTextureInfo(int textureId, boolean tinted) {
        if (textureId < 0 || (textureId & 0x8000_0000) != 0) {
            throw new IllegalArgumentException("invalid dynamic texture id: " + textureId);
        }
        return textureId | (tinted ? 0x8000_0000 : 0);
    }

    private static float finiteFloat(double value, String name) {
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException(name + " must be finite float compatible");
        }
        return (float) value;
    }
}
