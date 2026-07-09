package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;

public final class SectionMeshBuilder {
    private static final int COMPONENTS_PER_VERTEX = 3;
    private static final int VERTICES_PER_FACE = 4;
    private static final int INDICES_PER_FACE = 6;

    private final IntFunction<RtTextureCatalog.ModelQuads> modelResolver;
    private final FaceTextureResolver faceTextureResolver;

    public SectionMeshBuilder() {
        this(RtTextureCatalog::resolveModelQuads, RtTextureCatalog::resolveFaceTexture);
    }

    SectionMeshBuilder(
            IntFunction<RtTextureCatalog.ModelQuads> modelResolver,
            FaceTextureResolver faceTextureResolver
    ) {
        this.modelResolver = Objects.requireNonNull(modelResolver, "modelResolver");
        this.faceTextureResolver = Objects.requireNonNull(faceTextureResolver, "faceTextureResolver");
    }

    public SectionTriangleMesh build(SectionGeometrySnapshot geometry) {
        Objects.requireNonNull(geometry, "geometry");

        List<SectionFace> faces = geometry.faces();
        List<QuadEmission> emissions = collectQuadEmissions(faces);
        int faceCount = emissions.size();
        short[] positions = new short[faceCount * VERTICES_PER_FACE * COMPONENTS_PER_VERTEX];
        int[] indices = new int[faceCount * INDICES_PER_FACE];
        int[] faceBlockStateIds = new int[faceCount];
        byte[] faceFluidAmounts = new byte[faceCount];
        byte[] faceDirections = new byte[faceCount];
        int[] faceMapColors = new int[faceCount];
        int[] faceVertexLighting0 = new int[faceCount];
        int[] faceVertexLighting1 = new int[faceCount];
        int[] faceVertexLighting2 = new int[faceCount];
        int[] faceVertexLighting3 = new int[faceCount];
        byte[] faceLightEmissions = new byte[faceCount];
        byte[] faceMaterialFlags = new byte[faceCount];
        int[] faceTextureIds = new int[faceCount];
        int[] faceUv0 = new int[faceCount];
        int[] faceUv1 = new int[faceCount];
        int[] faceUv2 = new int[faceCount];
        int[] faceUv3 = new int[faceCount];
        byte[] faceTintFlags = new byte[faceCount];
        byte[] faceAlphaCutoutFlags = new byte[faceCount];

        for (int faceIndex = 0; faceIndex < emissions.size(); faceIndex++) {
            QuadEmission emission = emissions.get(faceIndex);
            SectionFace face = emission.sourceFace();
            RtTextureCatalog.FaceTexture texture = emission.texture();
            int vertexBase = faceIndex * VERTICES_PER_FACE;
            int positionBase = vertexBase * COMPONENTS_PER_VERTEX;
            writeEmissionVertices(emission, positions, positionBase);

            int indexBase = faceIndex * INDICES_PER_FACE;
            indices[indexBase] = vertexBase;
            indices[indexBase + 1] = vertexBase + 1;
            indices[indexBase + 2] = vertexBase + 2;
            indices[indexBase + 3] = vertexBase;
            indices[indexBase + 4] = vertexBase + 2;
            indices[indexBase + 5] = vertexBase + 3;

            faceBlockStateIds[faceIndex] = face.blockStateId();
            faceFluidAmounts[faceIndex] = (byte) face.fluidAmount();
            faceDirections[faceIndex] = (byte) emission.direction().ordinal();
            faceMapColors[faceIndex] = face.mapColor();
            faceVertexLighting0[faceIndex] = faceVertexLighting(face.vertexLighting0(), emission.direction(), texture);
            faceVertexLighting1[faceIndex] = faceVertexLighting(face.vertexLighting1(), emission.direction(), texture);
            faceVertexLighting2[faceIndex] = faceVertexLighting(face.vertexLighting2(), emission.direction(), texture);
            faceVertexLighting3[faceIndex] = faceVertexLighting(face.vertexLighting3(), emission.direction(), texture);
            faceLightEmissions[faceIndex] = (byte) face.lightEmission();
            faceMaterialFlags[faceIndex] = (byte) face.materialFlags();
            faceTextureIds[faceIndex] = texture.textureId();
            faceUv0[faceIndex] = texture.uv0();
            faceUv1[faceIndex] = texture.uv1();
            faceUv2[faceIndex] = texture.uv2();
            faceUv3[faceIndex] = texture.uv3();
            faceTintFlags[faceIndex] = (byte) (texture.tinted() ? 1 : 0);
            faceAlphaCutoutFlags[faceIndex] = (byte) (texture.alphaCutout() ? 1 : 0);
        }

        return new SectionTriangleMesh(
                geometry.key(),
                positions,
                indices,
                faceBlockStateIds,
                faceFluidAmounts,
                faceDirections,
                faceMapColors,
                faceVertexLighting0,
                faceVertexLighting1,
                faceVertexLighting2,
                faceVertexLighting3,
                faceLightEmissions,
                faceMaterialFlags,
                faceTextureIds,
                faceUv0,
                faceUv1,
                faceUv2,
                faceUv3,
                faceTintFlags,
                faceAlphaCutoutFlags
        );
    }

    private List<QuadEmission> collectQuadEmissions(List<SectionFace> faces) {
        List<QuadEmission> emissions = new ArrayList<>(faces.size());
        Map<Long, RtTextureCatalog.FaceTexture> textureCache = new HashMap<>();
        Map<Integer, RtTextureCatalog.ModelQuads> modelCache = new HashMap<>();
        Map<Integer, BakedModelEmission> bakedModelBlocks = new LinkedHashMap<>();

        for (SectionFace face : faces) {
            if ((face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0 && face.fluidAmount() > 0) {
                RtTextureCatalog.FaceTexture texture = textureCache.computeIfAbsent(
                        textureCacheKey(face.blockStateId(), face.direction()),
                        ignored -> faceTextureResolver.resolve(face.blockStateId(), face.direction())
                );
                emissions.add(QuadEmission.generated(face, texture));
                continue;
            }

            RtTextureCatalog.ModelQuads model = modelCache.computeIfAbsent(
                    face.blockStateId(),
                    blockStateId -> modelResolver.apply(blockStateId)
            );
            if (model.usesBakedGeometry()) {
                int blockIndex = SectionVoxelSnapshot.localBlockIndex(face.x(), face.y(), face.z());
                bakedModelBlocks
                        .computeIfAbsent(blockIndex, ignored -> new BakedModelEmission(model))
                        .addFace(face);
                continue;
            }

            RtTextureCatalog.FaceTexture texture = textureCache.computeIfAbsent(
                    textureCacheKey(face.blockStateId(), face.direction()),
                    ignored -> faceTextureResolver.resolve(face.blockStateId(), face.direction())
            );
            emissions.add(QuadEmission.generated(face, texture));
        }
        for (BakedModelEmission bakedModelBlock : bakedModelBlocks.values()) {
            for (RtTextureCatalog.ModelQuad quad : bakedModelBlock.model().quads()) {
                SectionFace sourceFace = bakedModelBlock.sourceFaceFor(quad);
                if (sourceFace != null) {
                    emissions.add(QuadEmission.model(sourceFace, quad));
                }
            }
        }
        return emissions;
    }

    private static long textureCacheKey(int blockStateId, FaceDirection direction) {
        return ((long) blockStateId << 32) ^ direction.ordinal();
    }

    @FunctionalInterface
    interface FaceTextureResolver {
        RtTextureCatalog.FaceTexture resolve(int blockStateId, FaceDirection direction);
    }

    private static int faceVertexLighting(
            int packedVertexLighting,
            FaceDirection direction,
            RtTextureCatalog.FaceTexture texture
    ) {
        return texture.shade()
                ? packedVertexLighting
                : VanillaQuadLighting.removeCardinalShade(packedVertexLighting, direction);
    }

    private static void writeEmissionVertices(QuadEmission emission, short[] positions, int offset) {
        RtTextureCatalog.ModelQuad modelQuad = emission.modelQuad();
        if (modelQuad == null) {
            writeFaceVertices(emission.sourceFace(), positions, offset);
            return;
        }

        float[] localPositions = modelQuad.positions();
        SectionFace face = emission.sourceFace();
        for (int vertex = 0; vertex < VERTICES_PER_FACE; vertex++) {
            int localOffset = vertex * COMPONENTS_PER_VERTEX;
            writeVertex(
                    positions,
                    offset + localOffset,
                    face.x() + localPositions[localOffset],
                    face.y() + localPositions[localOffset + 1],
                    face.z() + localPositions[localOffset + 2]
            );
        }
    }

    private static void writeFaceVertices(SectionFace face, short[] positions, int offset) {
        int x0 = face.x();
        int y0 = face.y();
        int z0 = face.z();
        int x1 = x0 + 1;
        int y1 = y0 + 1;
        int z1 = z0 + 1;

        switch (face.direction()) {
            case NEGATIVE_X -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z1);
                writeVertex(positions, offset + 6, x0, y1, z1);
                writeVertex(positions, offset + 9, x0, y1, z0);
            }
            case POSITIVE_X -> {
                writeVertex(positions, offset, x1, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, y1, z0);
                writeVertex(positions, offset + 9, x1, y1, z1);
            }
            case NEGATIVE_Y -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, y0, z1);
                writeVertex(positions, offset + 9, x0, y0, z1);
            }
            case POSITIVE_Y -> {
                writeVertex(positions, offset, x0, y1, z1);
                writeVertex(positions, offset + 3, x1, y1, z1);
                writeVertex(positions, offset + 6, x1, y1, z0);
                writeVertex(positions, offset + 9, x0, y1, z0);
            }
            case NEGATIVE_Z -> {
                writeVertex(positions, offset, x1, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z0);
                writeVertex(positions, offset + 6, x0, y1, z0);
                writeVertex(positions, offset + 9, x1, y1, z0);
            }
            case POSITIVE_Z -> {
                writeVertex(positions, offset, x0, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z1);
                writeVertex(positions, offset + 6, x1, y1, z1);
                writeVertex(positions, offset + 9, x0, y1, z1);
            }
        }
    }

    private static void writeVertex(short[] positions, int offset, int x, int y, int z) {
        writeVertex(positions, offset, (float) x, (float) y, (float) z);
    }

    private static void writeVertex(short[] positions, int offset, float x, float y, float z) {
        positions[offset] = packPosition(x);
        positions[offset + 1] = packPosition(y);
        positions[offset + 2] = packPosition(z);
    }

    private static short packPosition(float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("mesh vertex position must be finite");
        }
        int fixed = Math.round(value * SectionTriangleMesh.POSITION_SCALE);
        if (fixed < Short.MIN_VALUE || fixed > Short.MAX_VALUE) {
            throw new IllegalArgumentException("mesh vertex position exceeds fixed-point range: " + value);
        }
        return (short) fixed;
    }

    private record QuadEmission(
            SectionFace sourceFace,
            FaceDirection direction,
            RtTextureCatalog.FaceTexture texture,
            RtTextureCatalog.ModelQuad modelQuad
    ) {
        private QuadEmission {
            sourceFace = Objects.requireNonNull(sourceFace, "sourceFace");
            direction = Objects.requireNonNull(direction, "direction");
            texture = Objects.requireNonNull(texture, "texture");
        }

        private static QuadEmission generated(SectionFace face, RtTextureCatalog.FaceTexture texture) {
            return new QuadEmission(face, face.direction(), texture, null);
        }

        private static QuadEmission model(SectionFace face, RtTextureCatalog.ModelQuad quad) {
            Objects.requireNonNull(quad, "quad");
            return new QuadEmission(face, quad.direction(), quad.texture(), quad);
        }
    }

    private static final class BakedModelEmission {
        private final RtTextureCatalog.ModelQuads model;
        private final SectionFace[] facesByDirection = new SectionFace[FaceDirection.values().length];
        private SectionFace firstFace;

        private BakedModelEmission(RtTextureCatalog.ModelQuads model) {
            this.model = Objects.requireNonNull(model, "model");
        }

        private RtTextureCatalog.ModelQuads model() {
            return model;
        }

        private void addFace(SectionFace face) {
            Objects.requireNonNull(face, "face");
            if (firstFace == null) {
                firstFace = face;
            }
            facesByDirection[face.direction().ordinal()] = face;
        }

        private SectionFace sourceFaceFor(RtTextureCatalog.ModelQuad quad) {
            Objects.requireNonNull(quad, "quad");
            SectionFace directionalFace = facesByDirection[quad.direction().ordinal()];
            if (quad.directionalCull()) {
                return directionalFace != null && directionalFace.faceVisible() ? directionalFace : null;
            }
            return directionalFace != null ? directionalFace : firstFace;
        }
    }
}
