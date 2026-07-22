package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Immutable, renderer-neutral quad evidence for one compiled section revision.
 *
 * <p>This is deliberately a CPU-side diagnostic contract. It captures the
 * meaning of a quad before either raster upload or RT BLAS creation can erase
 * its provenance, while keeping all arrays deeply owned so an asynchronous
 * producer cannot mutate a comparator's input.</p>
 */
public record SectionRenderTrace(
        int formatVersion,
        Source source,
        SectionKey key,
        long contentRevision,
        List<Quad> quads
) {
    public static final int FORMAT_VERSION = 4;
    public static final int UNKNOWN = Integer.MIN_VALUE;

    public SectionRenderTrace {
        if (formatVersion != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported section trace format: " + formatVersion);
        }
        source = Objects.requireNonNull(source, "source");
        key = Objects.requireNonNull(key, "key");
        if (contentRevision < -1L) {
            throw new IllegalArgumentException("contentRevision must be at least -1");
        }
        quads = List.copyOf(Objects.requireNonNull(quads, "quads"));
    }

    public static SectionRenderTrace vanilla(SectionKey key, List<Quad> quads) {
        return new SectionRenderTrace(FORMAT_VERSION, Source.VANILLA_COMPILED, key, -1L, quads);
    }

    public static SectionRenderTrace rt(SectionTriangleMesh mesh, long contentRevision) {
        Objects.requireNonNull(mesh, "mesh");
        short[] positions = mesh.vertexPositions();
        int[] blockStates = mesh.faceVoxelStateIds();
        byte[] mediumAmounts = mesh.faceFluidAmounts();
        int[] textures = mesh.faceTextureIds();
        byte[] renderLayers = mesh.faceRenderLayers();
        byte[] directions = mesh.faceDirections();
        short[] sourceBlockIndices = mesh.faceSourceBlockIndices();
        byte[] tintFlags = mesh.faceTintFlags();
        int[] colors = mesh.faceMapColors();
        int[] light0 = mesh.faceVertexLighting0();
        int[] light1 = mesh.faceVertexLighting1();
        int[] light2 = mesh.faceVertexLighting2();
        int[] light3 = mesh.faceVertexLighting3();
        int[] uv0 = mesh.faceUv0();
        int[] uv1 = mesh.faceUv1();
        int[] uv2 = mesh.faceUv2();
        int[] uv3 = mesh.faceUv3();
        List<Quad> quads = new ArrayList<>(mesh.faceCount());
        for (int face = 0; face < mesh.faceCount(); face++) {
            int[] facePositions = new int[12];
            for (int component = 0; component < facePositions.length; component++) {
                facePositions[component] = positions[face * 12 + component];
            }
            int sourceBlockIndex = sourceBlockIndices[face] == SectionTriangleMesh.UNKNOWN_SOURCE_BLOCK_INDEX
                    ? UNKNOWN
                    : sourceBlockIndices[face];
            int[] fluidHeights = Byte.toUnsignedInt(mediumAmounts[face]) > 0
                    ? SectionTraceSemantics.fluidHeights(facePositions, sourceBlockIndex)
                    : SectionTraceSemantics.unknownValues(4);
            quads.add(new Quad(
                    Byte.toUnsignedInt(renderLayers[face]),
                    blockStates[face],
                    textures[face],
                    canonicalMaterialFlags(
                            Byte.toUnsignedInt(renderLayers[face]),
                            textures[face]
                    ),
                    facePositions,
                    SectionTraceNormal.fromFixedPositions(facePositions),
                    unpackUvs(uv0[face], uv1[face], uv2[face], uv3[face]),
                    canonicalVertexColors(
                            colors[face], tintFlags[face] != 0,
                            light0[face], light1[face], light2[face], light3[face]
                    ),
                    new int[]{
                            canonicalLightCoords(light0[face]),
                            canonicalLightCoords(light1[face]),
                            canonicalLightCoords(light2[face]),
                            canonicalLightCoords(light3[face])
                    },
                    sourceBlockIndex,
                    Byte.toUnsignedInt(directions[face]),
                    semantic(mesh.faceTintIndex(face), SectionTriangleMesh.UNKNOWN_TINT_INDEX),
                    new int[]{
                            PackedVoxelLighting.shadeByte(light0[face]),
                            PackedVoxelLighting.shadeByte(light1[face]),
                            PackedVoxelLighting.shadeByte(light2[face]),
                            PackedVoxelLighting.shadeByte(light3[face])
                    },
                    semantic(mesh.faceFluidTypeId(face), SectionTriangleMesh.UNKNOWN_FLUID_TYPE_ID),
                    Byte.toUnsignedInt(mediumAmounts[face]),
                    mesh.faceFluidFlowX(face),
                    mesh.faceFluidFlowZ(face),
                    semantic(mesh.faceFluidOverlay(face), SectionTriangleMesh.UNKNOWN_FLUID_OVERLAY),
                    fluidHeights
            ));
        }
        return new SectionRenderTrace(FORMAT_VERSION, Source.RT_PRE_UPLOAD, mesh.key(), contentRevision, quads);
    }

    private static int[] unsigned(byte[] values) {
        int[] result = new int[values.length];
        for (int index = 0; index < values.length; index++) {
            result[index] = Byte.toUnsignedInt(values[index]);
        }
        return result;
    }

    private static int semantic(int value, int unknownValue) {
        return value == unknownValue ? UNKNOWN : value;
    }

    private static int canonicalMaterialFlags(int renderLayer, int textureId) {
        int flags = renderLayer == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT ? 1 : 0;
        if (RtTextureCatalog.textureAnimated(textureId)) {
            flags |= 2;
        }
        return flags;
    }

    private static int[] unpackUvs(int uv0, int uv1, int uv2, int uv3) {
        return new int[]{
                uv0 & 0xFFFF, (uv0 >>> 16) & 0xFFFF,
                uv1 & 0xFFFF, (uv1 >>> 16) & 0xFFFF,
                uv2 & 0xFFFF, (uv2 >>> 16) & 0xFFFF,
                uv3 & 0xFFFF, (uv3 >>> 16) & 0xFFFF
        };
    }

    private static int[] repeat(int value) {
        return new int[]{value, value, value, value};
    }

    static int[] canonicalVertexColors(
            int packedMapColorAndLight,
            boolean tinted,
            int lighting0,
            int lighting1,
            int lighting2,
            int lighting3
    ) {
        int baseRgb = tinted
                ? SectionVoxelSnapshot.mapColorRgb(packedMapColorAndLight)
                : 0x00ff_ffff;
        return new int[]{
                shadeArgb(baseRgb, PackedVoxelLighting.shadeByte(lighting0)),
                shadeArgb(baseRgb, PackedVoxelLighting.shadeByte(lighting1)),
                shadeArgb(baseRgb, PackedVoxelLighting.shadeByte(lighting2)),
                shadeArgb(baseRgb, PackedVoxelLighting.shadeByte(lighting3))
        };
    }

    private static int shadeArgb(int rgb, int shadeByte) {
        int red = (rgb >>> 16 & 0xff) * shadeByte / 255;
        int green = (rgb >>> 8 & 0xff) * shadeByte / 255;
        int blue = (rgb & 0xff) * shadeByte / 255;
        return 0xff00_0000 | red << 16 | green << 8 | blue;
    }

    /** Converts the RT packed smooth-light/AO word into Vanilla UV2 light coordinates. */
    static int canonicalLightCoords(int packedVertexLighting) {
        int block = PackedVoxelLighting.smoothBlock(packedVertexLighting) & 0xFF;
        int sky = PackedVoxelLighting.smoothSky(packedVertexLighting) & 0xFF;
        return block | (sky << 16);
    }


    public enum Source {
        VANILLA_COMPILED,
        RT_PRE_UPLOAD
    }

    /** One clockwise quad in section-local fixed-point coordinates. */
    public record Quad(
            int layer,
            int voxelTypeId,
            int textureId,
            int materialFlags,
            int[] positions,
            int normalOct16,
            int[] uv0,
            int[] colors,
            int[] lightmaps,
            int sourceBlockIndex,
            int faceDirection,
            int tintIndex,
            int[] shadeFactors,
            int mediumTypeId,
            int mediumAmount,
            int fluidFlowX,
            int fluidFlowZ,
            int fluidOverlay,
            int[] fluidHeights
    ) {
        public Quad {
            positions = copy(positions, 12, "positions");
            uv0 = copy(uv0, 8, "uv0");
            colors = copy(colors, 4, "colors");
            lightmaps = copy(lightmaps, 4, "lightmaps");
            shadeFactors = copy(shadeFactors, 4, "shadeFactors");
            fluidHeights = copy(fluidHeights, 4, "fluidHeights");
            if (sourceBlockIndex != UNKNOWN
                    && (sourceBlockIndex < 0 || sourceBlockIndex >= SectionVoxelSnapshot.BLOCKS_PER_SECTION)) {
                throw new IllegalArgumentException("sourceBlockIndex must identify a local section block or UNKNOWN");
            }
            if (faceDirection != UNKNOWN
                    && (faceDirection < 0 || faceDirection >= FaceDirection.values().length)) {
                throw new IllegalArgumentException("faceDirection must identify a FaceDirection or UNKNOWN");
            }
            if (tintIndex != UNKNOWN && tintIndex < -1) {
                throw new IllegalArgumentException("tintIndex must be non-negative, NO_TINT, or UNKNOWN");
            }
            validateKnownRange(shadeFactors, 0, 255, "shadeFactors");
            if (mediumTypeId != UNKNOWN && mediumTypeId < 0) {
                throw new IllegalArgumentException("mediumTypeId must be non-negative or UNKNOWN");
            }
            validateKnownRange(mediumAmount, 0, 255, "mediumAmount");
            validateKnownRange(fluidFlowX, Byte.MIN_VALUE, Byte.MAX_VALUE, "fluidFlowX");
            validateKnownRange(fluidFlowZ, Byte.MIN_VALUE, Byte.MAX_VALUE, "fluidFlowZ");
            if (fluidOverlay != UNKNOWN && fluidOverlay != 0 && fluidOverlay != 1) {
                throw new IllegalArgumentException("fluidOverlay must be false, true, or UNKNOWN");
            }
            validateKnownRange(fluidHeights, 0, SectionFace.FLUID_HEIGHT_SCALE, "fluidHeights");
        }

        public Quad(
                int layer,
                int voxelTypeId,
                int textureId,
                int materialFlags,
                int[] positions,
                int normalOct16,
                int[] uv0,
                int[] colors,
                int[] lightmaps,
                int sourceBlockIndex,
                int faceDirection
        ) {
            this(
                    layer, voxelTypeId, textureId, materialFlags, positions, normalOct16,
                    uv0, colors, lightmaps, sourceBlockIndex, faceDirection,
                    UNKNOWN, unknown(4), UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, unknown(4)
            );
        }

        public Quad(
                int layer,
                int voxelTypeId,
                int textureId,
                int materialFlags,
                int[] positions,
                int normalOct16,
                int[] uv0,
                int[] colors,
                int[] lightmaps
        ) {
            this(
                    layer, voxelTypeId, textureId, materialFlags, positions, normalOct16,
                    uv0, colors, lightmaps, UNKNOWN, UNKNOWN
            );
        }

        public Quad(
                int layer,
                int voxelTypeId,
                int textureId,
                int materialFlags,
                int[] positions,
                int[] uv0,
                int[] colors,
                int[] lightmaps
        ) {
            this(layer, voxelTypeId, textureId, materialFlags, positions,
                    SectionTraceNormal.fromFixedPositions(positions), uv0, colors, lightmaps, UNKNOWN, UNKNOWN);
        }

        public int blockX() {
            return sourceBlockIndex == UNKNOWN ? UNKNOWN : sourceBlockIndex & 15;
        }

        public int blockY() {
            return sourceBlockIndex == UNKNOWN ? UNKNOWN : sourceBlockIndex >>> 8;
        }

        public int blockZ() {
            return sourceBlockIndex == UNKNOWN ? UNKNOWN : sourceBlockIndex >>> 4 & 15;
        }

        @Override
        public int[] positions() {
            return Arrays.copyOf(positions, positions.length);
        }

        @Override
        public int[] uv0() {
            return Arrays.copyOf(uv0, uv0.length);
        }

        @Override
        public int[] colors() {
            return Arrays.copyOf(colors, colors.length);
        }

        @Override
        public int[] lightmaps() {
            return Arrays.copyOf(lightmaps, lightmaps.length);
        }

        @Override
        public int[] shadeFactors() {
            return Arrays.copyOf(shadeFactors, shadeFactors.length);
        }

        @Override
        public int[] fluidHeights() {
            return Arrays.copyOf(fluidHeights, fluidHeights.length);
        }

        private static int[] unknown(int length) {
            int[] values = new int[length];
            Arrays.fill(values, UNKNOWN);
            return values;
        }

        private static void validateKnownRange(int[] values, int minimum, int maximum, String name) {
            for (int value : values) {
                validateKnownRange(value, minimum, maximum, name);
            }
        }

        private static void validateKnownRange(int value, int minimum, int maximum, String name) {
            if (value != UNKNOWN && (value < minimum || value > maximum)) {
                throw new IllegalArgumentException(name + " must be in [" + minimum + ", " + maximum
                        + "] or UNKNOWN: " + value);
            }
        }

        private static int[] copy(int[] values, int expectedLength, String name) {
            Objects.requireNonNull(values, name);
            if (values.length != expectedLength) {
                throw new IllegalArgumentException(name + " must contain " + expectedLength + " values");
            }
            return Arrays.copyOf(values, values.length);
        }
    }
}
