package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;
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

    private final PositionedModelResolver modelResolver;
    private final PositionedFaceTextureResolver faceTextureResolver;
    private final FluidTextureResolver fluidTextureResolver;

    public SectionMeshBuilder() {
        this(
                (PositionedModelResolver) RtTextureCatalog::resolveModelQuads,
                (PositionedFaceTextureResolver) RtTextureCatalog::resolveFaceTexture,
                RtTextureCatalog::resolveFluidTexture
        );
    }

    SectionMeshBuilder(
            IntFunction<RtTextureCatalog.ModelQuads> modelResolver,
            FaceTextureResolver faceTextureResolver
    ) {
        this(modelResolver, faceTextureResolver, (blockStateId, direction, ignoredFluidAmount, ignoredFlowingSurface, ignoredOverlaySide) ->
                faceTextureResolver.resolve(blockStateId, direction));
    }

    SectionMeshBuilder(
            IntFunction<RtTextureCatalog.ModelQuads> modelResolver,
            FaceTextureResolver faceTextureResolver,
            FluidTextureResolver fluidTextureResolver
    ) {
        this(
                (blockStateId, ignoredX, ignoredY, ignoredZ) ->
                        Objects.requireNonNull(modelResolver, "modelResolver").apply(blockStateId),
                (blockStateId, direction, ignoredX, ignoredY, ignoredZ) ->
                        Objects.requireNonNull(faceTextureResolver, "faceTextureResolver")
                                .resolve(blockStateId, direction),
                fluidTextureResolver
        );
    }

    private SectionMeshBuilder(
            PositionedModelResolver modelResolver,
            PositionedFaceTextureResolver faceTextureResolver,
            FluidTextureResolver fluidTextureResolver
    ) {
        this.modelResolver = Objects.requireNonNull(modelResolver, "modelResolver");
        this.faceTextureResolver = Objects.requireNonNull(faceTextureResolver, "faceTextureResolver");
        this.fluidTextureResolver = Objects.requireNonNull(fluidTextureResolver, "fluidTextureResolver");
    }

    public SectionTriangleMesh build(SectionGeometrySnapshot geometry) {
        Objects.requireNonNull(geometry, "geometry");

        List<SectionFace> faces = geometry.faces();
        List<QuadEmission> emissions = collectQuadEmissions(geometry);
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
        byte[] faceRenderLayers = new byte[faceCount];
        short[] faceSourceBlockIndices = new short[faceCount];
        int[] faceTintIndices = new int[faceCount];
        int[] faceFluidTypeIds = new int[faceCount];
        short[] faceFluidFlowX = new short[faceCount];
        short[] faceFluidFlowZ = new short[faceCount];
        byte[] faceFluidOverlayFlags = new byte[faceCount];
        short[] faceFluidHeight0 = new short[faceCount];
        short[] faceFluidHeight1 = new short[faceCount];
        short[] faceFluidHeight2 = new short[faceCount];
        short[] faceFluidHeight3 = new short[faceCount];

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
            int tintColor = tintColorForTexture(face, texture);
            boolean applyTint = texture.tinted() && tintColor != SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
            faceMapColors[faceIndex] = applyTint
                    ? SectionVoxelSnapshot.replaceMapColorRgb(face.mapColor(), tintColor)
                    : face.mapColor();
            faceVertexLighting0[faceIndex] = faceVertexLighting(face.vertexLighting0(), emission.direction(), texture);
            faceVertexLighting1[faceIndex] = faceVertexLighting(face.vertexLighting1(), emission.direction(), texture);
            faceVertexLighting2[faceIndex] = faceVertexLighting(face.vertexLighting2(), emission.direction(), texture);
            faceVertexLighting3[faceIndex] = faceVertexLighting(face.vertexLighting3(), emission.direction(), texture);
            faceLightEmissions[faceIndex] = (byte) face.lightEmission();
            faceMaterialFlags[faceIndex] = (byte) face.materialFlags();
            faceTextureIds[faceIndex] = texture.textureId();
            RtTextureCatalog.FaceTexture uvTexture = fluidUvTexture(face, texture);
            faceUv0[faceIndex] = uvTexture.uv0();
            faceUv1[faceIndex] = uvTexture.uv1();
            faceUv2[faceIndex] = uvTexture.uv2();
            faceUv3[faceIndex] = uvTexture.uv3();
            faceTintFlags[faceIndex] = (byte) (applyTint ? 1 : 0);
            faceAlphaCutoutFlags[faceIndex] = (byte) (texture.alphaCutout() ? 1 : 0);
            faceRenderLayers[faceIndex] = (byte) texture.renderLayer();
            faceSourceBlockIndices[faceIndex] = (short) SectionVoxelSnapshot.localBlockIndex(
                    face.x(), face.y(), face.z()
            );
            faceTintIndices[faceIndex] = texture.tinted()
                    ? texture.tintIndex()
                    : SectionTriangleMesh.NO_TINT_INDEX;
            boolean fluid = (face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0
                    && face.fluidAmount() > 0;
            faceFluidTypeIds[faceIndex] = fluid
                    ? face.fluidTypeId()
                    : SectionTriangleMesh.UNKNOWN_FLUID_TYPE_ID;
            faceFluidFlowX[faceIndex] = fluid
                    ? (short) face.fluidFlowX()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
            faceFluidFlowZ[faceIndex] = fluid
                    ? (short) face.fluidFlowZ()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
            faceFluidOverlayFlags[faceIndex] = fluid
                    ? (byte) (face.fluidOverlay() ? 1 : 0)
                    : SectionTriangleMesh.UNKNOWN_FLUID_OVERLAY;
            faceFluidHeight0[faceIndex] = fluid
                    ? (short) face.fluidHeight0()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
            faceFluidHeight1[faceIndex] = fluid
                    ? (short) face.fluidHeight1()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
            faceFluidHeight2[faceIndex] = fluid
                    ? (short) face.fluidHeight2()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
            faceFluidHeight3[faceIndex] = fluid
                    ? (short) face.fluidHeight3()
                    : SectionTriangleMesh.UNKNOWN_FLUID_SEMANTIC;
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
                faceAlphaCutoutFlags,
                faceRenderLayers,
                faceSourceBlockIndices,
                faceTintIndices,
                faceFluidTypeIds,
                faceFluidFlowX,
                faceFluidFlowZ,
                faceFluidOverlayFlags,
                faceFluidHeight0,
                faceFluidHeight1,
                faceFluidHeight2,
                faceFluidHeight3
        );
    }

    private List<QuadEmission> collectQuadEmissions(SectionGeometrySnapshot geometry) {
        SectionKey sectionKey = geometry.key();
        List<SectionFace> faces = geometry.faces();
        SectionModelFacts modelFacts = geometry.modelFacts();
        List<QuadEmission> emissions = new ArrayList<>(faces.size());
        Map<Long, RtTextureCatalog.FaceTexture> fluidTextureCache = new HashMap<>();
        Map<Integer, RtTextureCatalog.ModelQuads> modelCache = modelFacts.complete()
                ? Map.of()
                : new HashMap<>();
        Map<Integer, BakedModelEmission> bakedModelBlocks = new LinkedHashMap<>();
        int previousBlockIndex = -1;
        RtTextureCatalog.ModelQuads previousModel = null;

        for (SectionFace face : faces) {
            if ((face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0 && face.fluidAmount() > 0) {
                boolean flowingSurface = isFlowingFluidSurface(face);
                RtTextureCatalog.FaceTexture texture = fluidTextureCache.computeIfAbsent(
                        textureCacheKey(face.blockStateId(), face.direction(), face.fluidAmount(), flowingSurface, face.fluidOverlay()),
                        ignored -> fluidTextureResolver.resolve(
                                face.blockStateId(),
                                face.direction(),
                                face.fluidAmount(),
                                flowingSurface,
                                face.fluidOverlay()
                        )
                );
                emissions.add(QuadEmission.generated(face, liquidTexture(face, texture)));
                continue;
            }

            int blockIndex = SectionVoxelSnapshot.localBlockIndex(face.x(), face.y(), face.z());
            int worldX = (sectionKey.x() << 4) + face.x();
            int worldY = (sectionKey.y() << 4) + face.y();
            int worldZ = (sectionKey.z() << 4) + face.z();
            RtTextureCatalog.ModelQuads model;
            if (blockIndex == previousBlockIndex) {
                model = previousModel;
            } else {
                model = modelFacts.complete()
                        ? Objects.requireNonNull(
                                modelFacts.modelAt(blockIndex),
                                "complete section model facts must cover every block face source"
                        )
                        : modelCache.computeIfAbsent(
                                blockIndex,
                                ignored -> modelResolver.resolve(face.blockStateId(), worldX, worldY, worldZ)
                        );
                previousBlockIndex = blockIndex;
                previousModel = model;
            }
            if (model.usesBakedGeometry()) {
                bakedModelBlocks
                        .computeIfAbsent(blockIndex, ignored -> new BakedModelEmission(model))
                        .addFace(face);
                continue;
            }

            RtTextureCatalog.FaceTexture texture = generatedFaceTexture(
                    model,
                    face,
                    worldX,
                    worldY,
                    worldZ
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

    private RtTextureCatalog.FaceTexture generatedFaceTexture(
            RtTextureCatalog.ModelQuads model,
            SectionFace face,
            int worldX,
            int worldY,
            int worldZ
    ) {
        for (RtTextureCatalog.ModelQuad quad : model.quads()) {
            if (quad.directionalCull() && quad.direction() == face.direction()) {
                return quad.texture();
            }
        }
        for (RtTextureCatalog.ModelQuad quad : model.quads()) {
            if (!quad.directionalCull() && quad.direction() == face.direction()) {
                return quad.texture();
            }
        }
        return faceTextureResolver.resolve(
                face.blockStateId(),
                face.direction(),
                worldX,
                worldY,
                worldZ
        );
    }

    private static long textureCacheKey(int blockStateId, FaceDirection direction, int fluidAmount) {
        return ((long) blockStateId << 32) ^ ((long) (fluidAmount & 0xFF) << 8) ^ direction.ordinal();
    }

    private static long textureCacheKey(
            int blockStateId,
            FaceDirection direction,
            int fluidAmount,
            boolean flowingSurface,
            boolean overlaySide
    ) {
        return textureCacheKey(blockStateId, direction, fluidAmount)
                ^ (flowingSurface ? 0x8000_0000_0000_0000L : 0L)
                ^ (overlaySide ? 0x4000_0000_0000_0000L : 0L);
    }

    private static boolean isFlowingFluidSurface(SectionFace face) {
        return face.direction() != FaceDirection.NEGATIVE_Y
                && (face.direction() != FaceDirection.POSITIVE_Y
                || face.fluidFlowX() != 0
                || face.fluidFlowZ() != 0);
    }

    private static RtTextureCatalog.FaceTexture liquidTexture(
            SectionFace face,
            RtTextureCatalog.FaceTexture texture
    ) {
        /*
         * Minecraft's FluidRenderer is not the normal cube-model path: water-like
         * fluids commonly get their color from world tint/map-color data while the
         * atlas sprite supplies animated surface detail. If the block model lookup
         * falls back to an untinted particle sprite, the RT path shows the raw gray
         * sprite and can look like gravel. Keep emissive fluids such as lava on
         * their authored texture color, but tint non-emissive fluid surfaces with
         * the captured Minecraft material color.
         */
        int mapRgb = SectionVoxelSnapshot.mapColorRgb(face.mapColor());
        if (texture.tinted() || mapRgb == SectionVoxelSnapshot.NO_MAP_COLOR || face.lightEmission() > 0) {
            return texture;
        }
        return new RtTextureCatalog.FaceTexture(
                texture.textureId(),
                texture.uv0(),
                texture.uv1(),
                texture.uv2(),
                texture.uv3(),
                true,
                0,
                texture.alphaCutout(),
                texture.shade()
        );
    }

    private static int tintColorForTexture(SectionFace face, RtTextureCatalog.FaceTexture texture) {
        if (!texture.tinted()) {
            return SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        }
        if ((face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0 && face.fluidAmount() > 0) {
            int fluidTint = SectionVoxelSnapshot.mapColorRgb(face.mapColor());
            return fluidTint == SectionVoxelSnapshot.NO_MAP_COLOR
                    ? SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR
                    : fluidTint;
        }
        return switch (texture.tintIndex()) {
            case 0 -> face.blockTintLayer0Color();
            case 1 -> face.blockTintLayer1Color();
            case 2 -> face.blockTintLayer2Color();
            case 3 -> face.blockTintLayer3Color();
            default -> SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        };
    }

    private static RtTextureCatalog.FaceTexture fluidUvTexture(
            SectionFace face,
            RtTextureCatalog.FaceTexture texture
    ) {
        if ((face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) == 0
                || face.fluidAmount() <= 0) {
            return texture;
        }
        if (face.direction() == FaceDirection.POSITIVE_Y) {
            return fluidTopUvTexture(face, texture);
        }
        if (face.direction() != FaceDirection.NEGATIVE_Y) {
            return fluidSideUvTexture(face, texture);
        }
        return texture;
    }

    private static RtTextureCatalog.FaceTexture fluidTopUvTexture(
            SectionFace face,
            RtTextureCatalog.FaceTexture texture
    ) {
        if (face.fluidFlowX() == 0 && face.fluidFlowZ() == 0) {
            return new RtTextureCatalog.FaceTexture(
                    texture.textureId(),
                    RtTextureCatalog.packUv16(0.0F, 1.0F),
                    RtTextureCatalog.packUv16(1.0F, 1.0F),
                    RtTextureCatalog.packUv16(1.0F, 0.0F),
                    RtTextureCatalog.packUv16(0.0F, 0.0F),
                    texture.tinted(),
                    texture.tintIndex(),
                    texture.alphaCutout(),
                    texture.shade()
            );
        }
        /*
         * Vanilla FluidRenderer rotates the top flowing sprite from the fluid
         * vector instead of treating every liquid top as a still full-quad UV.
         * The RT mesh stores the resolved UVs per emitted face, so carrying the
         * same orientation here keeps the shader data-oriented and avoids adding
         * a frame-varying branch to closest-hit.
         */
        float flowX = face.fluidFlowX() / (float) Byte.MAX_VALUE;
        float flowZ = face.fluidFlowZ() / (float) Byte.MAX_VALUE;
        float lengthSquared = flowX * flowX + flowZ * flowZ;
        if (!Float.isFinite(lengthSquared) || lengthSquared <= 1.0e-8F) {
            return texture;
        }
        float angle = (float) Math.atan2(flowZ, flowX) - ((float) Math.PI / 2.0F);
        float sin = (float) Math.sin(angle) * 0.25F;
        float cos = (float) Math.cos(angle) * 0.25F;
        int vanillaU00 = RtTextureCatalog.packUv16(0.5F - cos - sin, 0.5F - cos + sin);
        int vanillaU01 = RtTextureCatalog.packUv16(0.5F - cos + sin, 0.5F + cos + sin);
        int vanillaU10 = RtTextureCatalog.packUv16(0.5F + cos + sin, 0.5F + cos - sin);
        int vanillaU11 = RtTextureCatalog.packUv16(0.5F + cos - sin, 0.5F - cos - sin);
        return new RtTextureCatalog.FaceTexture(
                texture.textureId(),
                vanillaU01,
                vanillaU10,
                vanillaU11,
                vanillaU00,
                texture.tinted(),
                texture.tintIndex(),
                texture.alphaCutout(),
                texture.shade()
        );
    }

    private static RtTextureCatalog.FaceTexture fluidSideUvTexture(
            SectionFace face,
            RtTextureCatalog.FaceTexture texture
    ) {
        float v2 = (1.0F - fluidHeight(face.fluidHeight2())) * 0.5F;
        float v3 = (1.0F - fluidHeight(face.fluidHeight3())) * 0.5F;
        return new RtTextureCatalog.FaceTexture(
                texture.textureId(),
                RtTextureCatalog.packUv16(0.5F, 0.5F),
                RtTextureCatalog.packUv16(0.0F, 0.5F),
                RtTextureCatalog.packUv16(0.0F, v2),
                RtTextureCatalog.packUv16(0.5F, v3),
                texture.tinted(),
                texture.tintIndex(),
                texture.alphaCutout(),
                texture.shade()
        );
    }

    @FunctionalInterface
    interface FaceTextureResolver {
        RtTextureCatalog.FaceTexture resolve(int blockStateId, FaceDirection direction);
    }

    @FunctionalInterface
    private interface PositionedModelResolver {
        RtTextureCatalog.ModelQuads resolve(int blockStateId, int worldX, int worldY, int worldZ);
    }

    @FunctionalInterface
    private interface PositionedFaceTextureResolver {
        RtTextureCatalog.FaceTexture resolve(
                int blockStateId,
                FaceDirection direction,
                int worldX,
                int worldY,
                int worldZ
        );
    }

    @FunctionalInterface
    interface FluidTextureResolver {
        RtTextureCatalog.FaceTexture resolve(
                int blockStateId,
                FaceDirection direction,
                int fluidAmount,
                boolean flowingSurface,
                boolean overlaySide
        );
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
            SectionFace face = emission.sourceFace();
            if ((face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0 && face.fluidAmount() > 0) {
                writeFluidFaceVertices(face, positions, offset);
                return;
            }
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

    private static void writeFluidFaceVertices(SectionFace face, short[] positions, int offset) {
        int x0 = face.x();
        int y0 = face.y();
        int z0 = face.z();
        int x1 = x0 + 1;
        int z1 = z0 + 1;
        float yv0 = y0 + fluidHeight(face.fluidHeight0());
        float yv1 = y0 + fluidHeight(face.fluidHeight1());
        float yv2 = y0 + fluidHeight(face.fluidHeight2());
        float yv3 = y0 + fluidHeight(face.fluidHeight3());

        switch (face.direction()) {
            case NEGATIVE_X -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z1);
                writeVertex(positions, offset + 6, x0, yv2, z1);
                writeVertex(positions, offset + 9, x0, yv3, z0);
            }
            case POSITIVE_X -> {
                writeVertex(positions, offset, x1, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, yv2, z0);
                writeVertex(positions, offset + 9, x1, yv3, z1);
            }
            case NEGATIVE_Y -> {
                writeVertex(positions, offset, x0, y0, z0);
                writeVertex(positions, offset + 3, x1, y0, z0);
                writeVertex(positions, offset + 6, x1, y0, z1);
                writeVertex(positions, offset + 9, x0, y0, z1);
            }
            case POSITIVE_Y -> {
                writeVertex(positions, offset, x0, yv0, z1);
                writeVertex(positions, offset + 3, x1, yv1, z1);
                writeVertex(positions, offset + 6, x1, yv2, z0);
                writeVertex(positions, offset + 9, x0, yv3, z0);
            }
            case NEGATIVE_Z -> {
                writeVertex(positions, offset, x1, y0, z0);
                writeVertex(positions, offset + 3, x0, y0, z0);
                writeVertex(positions, offset + 6, x0, yv2, z0);
                writeVertex(positions, offset + 9, x1, yv3, z0);
            }
            case POSITIVE_Z -> {
                writeVertex(positions, offset, x0, y0, z1);
                writeVertex(positions, offset + 3, x1, y0, z1);
                writeVertex(positions, offset + 6, x1, yv2, z1);
                writeVertex(positions, offset + 9, x0, yv3, z1);
            }
        }
    }

    private static float fluidHeight(int packedHeight) {
        return Math.max(0.0F, Math.min(1.0F, packedHeight / (float) SectionFace.FLUID_HEIGHT_SCALE));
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
