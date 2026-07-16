package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Arrays;
import java.util.Objects;

/**
 * Renderer-owned samples outside one 16x16x16 section.
 *
 * <p>Minecraft freezes a complete 3x3x3 {@code RenderSectionRegion} before it
 * compiles the center section. Keeping only the center payload discards that
 * coherent generation and makes every later neighbor admission rebuild all
 * 4096 center voxels. This snapshot retains only the coordinates the RT mesher
 * can actually read: one layer for topology/fluid decisions and two layers for
 * vanilla AO lighting. It therefore preserves vanilla's source-generation
 * boundary without retaining 26 complete section copies.</p>
 */
public final class SectionBoundarySnapshot {
    private static final int CENTER_MIN = 0;
    private static final int CENTER_MAX = SectionVoxelSnapshot.SECTION_SIZE - 1;
    private static final int GEOMETRY_MIN = -1;
    private static final int GEOMETRY_MAX = SectionVoxelSnapshot.SECTION_SIZE;
    private static final int LIGHT_MIN = -2;
    private static final int LIGHT_MAX = SectionVoxelSnapshot.SECTION_SIZE + 1;
    private static final int[] GEOMETRY_INDICES = createShellIndices(GEOMETRY_MIN, GEOMETRY_MAX);
    private static final int[] LIGHT_INDICES = createLightIndices();
    private static final int GEOMETRY_SAMPLE_COUNT = shellSampleCount(GEOMETRY_INDICES);
    private static final int LIGHT_SAMPLE_COUNT = shellSampleCount(LIGHT_INDICES);

    private final int[] blockStateIds;
    private final int[] fluidBlockStateIds;
    private final int[] fluidTypeIds;
    private final byte[] fluidAmounts;
    private final byte[] geometryMaterialFlags;
    private final int[] packedMapColors;
    private final byte[] lightEmissions;
    private final byte[] lightMaterialFlags;
    private final byte[] shadeBrightnesses;

    public SectionBoundarySnapshot(
            int[] blockStateIds,
            int[] fluidBlockStateIds,
            int[] fluidTypeIds,
            byte[] fluidAmounts,
            byte[] geometryMaterialFlags,
            int[] packedMapColors,
            byte[] lightEmissions,
            byte[] lightMaterialFlags,
            byte[] shadeBrightnesses
    ) {
        this.blockStateIds = compressedCopy(blockStateIds, GEOMETRY_SAMPLE_COUNT, "blockStateIds");
        this.fluidBlockStateIds = compressedCopy(
                fluidBlockStateIds, GEOMETRY_SAMPLE_COUNT, "fluidBlockStateIds"
        );
        this.fluidTypeIds = compressedCopy(fluidTypeIds, GEOMETRY_SAMPLE_COUNT, "fluidTypeIds");
        this.fluidAmounts = compressedCopy(fluidAmounts, GEOMETRY_SAMPLE_COUNT, "fluidAmounts");
        this.geometryMaterialFlags = compressedCopy(
                geometryMaterialFlags, GEOMETRY_SAMPLE_COUNT, "geometryMaterialFlags"
        );
        this.packedMapColors = compressedCopy(packedMapColors, LIGHT_SAMPLE_COUNT, "packedMapColors");
        this.lightEmissions = compressedCopy(lightEmissions, LIGHT_SAMPLE_COUNT, "lightEmissions");
        this.lightMaterialFlags = compressedCopy(
                lightMaterialFlags, LIGHT_SAMPLE_COUNT, "lightMaterialFlags"
        );
        this.shadeBrightnesses = compressedCopy(
                shadeBrightnesses, LIGHT_SAMPLE_COUNT, "shadeBrightnesses"
        );
    }

    public static int geometrySampleCount() {
        return GEOMETRY_SAMPLE_COUNT;
    }

    public static int lightSampleCount() {
        return LIGHT_SAMPLE_COUNT;
    }

    public static boolean containsGeometryCoordinate(int x, int y, int z) {
        return shellIndexOrMissing(x, y, z, GEOMETRY_MIN, GEOMETRY_MAX, GEOMETRY_INDICES) >= 0;
    }

    public static boolean containsLightCoordinate(int x, int y, int z) {
        return shellIndexOrMissing(x, y, z, LIGHT_MIN, LIGHT_MAX, LIGHT_INDICES) >= 0;
    }

    public static int geometrySampleIndex(int x, int y, int z) {
        return requiredShellIndex(x, y, z, GEOMETRY_MIN, GEOMETRY_MAX, GEOMETRY_INDICES, "geometry");
    }

    public static int lightSampleIndex(int x, int y, int z) {
        return requiredShellIndex(x, y, z, LIGHT_MIN, LIGHT_MAX, LIGHT_INDICES, "light");
    }

    public int blockStateIdAt(int x, int y, int z) {
        return intValueAt(blockStateIds, geometrySampleIndex(x, y, z));
    }

    public int fluidBlockStateIdAt(int x, int y, int z) {
        return intValueAt(fluidBlockStateIds, geometrySampleIndex(x, y, z));
    }

    public int fluidTypeIdAt(int x, int y, int z) {
        return intValueAt(fluidTypeIds, geometrySampleIndex(x, y, z));
    }

    public int fluidAmountAt(int x, int y, int z) {
        return Byte.toUnsignedInt(byteValueAt(fluidAmounts, geometrySampleIndex(x, y, z)));
    }

    public int geometryMaterialFlagsAt(int x, int y, int z) {
        return Byte.toUnsignedInt(byteValueAt(geometryMaterialFlags, geometrySampleIndex(x, y, z)));
    }

    public int packedMapColorAt(int x, int y, int z) {
        return intValueAt(packedMapColors, lightSampleIndex(x, y, z));
    }

    public int lightEmissionAt(int x, int y, int z) {
        return Byte.toUnsignedInt(byteValueAt(lightEmissions, lightSampleIndex(x, y, z)));
    }

    public int lightMaterialFlagsAt(int x, int y, int z) {
        return Byte.toUnsignedInt(byteValueAt(lightMaterialFlags, lightSampleIndex(x, y, z)));
    }

    public int shadeBrightnessAt(int x, int y, int z) {
        return Byte.toUnsignedInt(byteValueAt(shadeBrightnesses, lightSampleIndex(x, y, z)));
    }

    public boolean hasSameContent(SectionBoundarySnapshot other) {
        return other != null
                && logicalEquals(blockStateIds, other.blockStateIds, GEOMETRY_SAMPLE_COUNT)
                && logicalEquals(fluidBlockStateIds, other.fluidBlockStateIds, GEOMETRY_SAMPLE_COUNT)
                && logicalEquals(fluidTypeIds, other.fluidTypeIds, GEOMETRY_SAMPLE_COUNT)
                && logicalEquals(fluidAmounts, other.fluidAmounts, GEOMETRY_SAMPLE_COUNT)
                && logicalEquals(geometryMaterialFlags, other.geometryMaterialFlags, GEOMETRY_SAMPLE_COUNT)
                && logicalEquals(packedMapColors, other.packedMapColors, LIGHT_SAMPLE_COUNT)
                && logicalEquals(lightEmissions, other.lightEmissions, LIGHT_SAMPLE_COUNT)
                && logicalEquals(lightMaterialFlags, other.lightMaterialFlags, LIGHT_SAMPLE_COUNT)
                && logicalEquals(shadeBrightnesses, other.shadeBrightnesses, LIGHT_SAMPLE_COUNT);
    }

    public long estimatedRetainedBytes() {
        return Integer.BYTES * (long) (
                blockStateIds.length + fluidBlockStateIds.length + fluidTypeIds.length + packedMapColors.length
        ) + fluidAmounts.length
                + geometryMaterialFlags.length
                + lightEmissions.length
                + lightMaterialFlags.length
                + shadeBrightnesses.length;
    }

    private static int[] createShellIndices(int minimum, int maximum) {
        int dimension = maximum - minimum + 1;
        int[] indices = new int[dimension * dimension * dimension];
        Arrays.fill(indices, -1);
        int next = 0;
        for (int y = minimum; y <= maximum; y++) {
            for (int z = minimum; z <= maximum; z++) {
                for (int x = minimum; x <= maximum; x++) {
                    if (insideCenter(x, y, z)) {
                        continue;
                    }
                    indices[fullIndex(x, y, z, minimum, dimension)] = next++;
                }
            }
        }
        return indices;
    }

    private static int[] createLightIndices() {
        int dimension = LIGHT_MAX - LIGHT_MIN + 1;
        int[] indices = new int[dimension * dimension * dimension];
        Arrays.fill(indices, -1);
        int next = 0;
        for (int y = LIGHT_MIN; y <= LIGHT_MAX; y++) {
            for (int z = LIGHT_MIN; z <= LIGHT_MAX; z++) {
                for (int x = LIGHT_MIN; x <= LIGHT_MAX; x++) {
                    if (!isFirstShellCoordinate(x, y, z) && !isSecondAoCoordinate(x, y, z)) {
                        continue;
                    }
                    indices[fullIndex(x, y, z, LIGHT_MIN, dimension)] = next++;
                }
            }
        }
        return indices;
    }

    private static boolean isFirstShellCoordinate(int x, int y, int z) {
        return x >= GEOMETRY_MIN && x <= GEOMETRY_MAX
                && y >= GEOMETRY_MIN && y <= GEOMETRY_MAX
                && z >= GEOMETRY_MIN && z <= GEOMETRY_MAX
                && !insideCenter(x, y, z);
    }

    /**
     * AO's second-normal probe reaches exactly one +/-2 axis and at most one
     * tangent halo axis. Coordinates with two second-normal axes or two tangent
     * halo axes are never sampled by {@code VanillaQuadLighting}.
     */
    private static boolean isSecondAoCoordinate(int x, int y, int z) {
        int secondNormalAxes = secondNormalAxis(x) + secondNormalAxis(y) + secondNormalAxis(z);
        if (secondNormalAxes != 1) {
            return false;
        }
        if (!insideFirstExpandedAxis(x) || !insideFirstExpandedAxis(y) || !insideFirstExpandedAxis(z)) {
            return false;
        }
        int tangentHaloAxes = firstHaloAxis(x) + firstHaloAxis(y) + firstHaloAxis(z);
        return tangentHaloAxes <= 1;
    }

    private static int secondNormalAxis(int coordinate) {
        return coordinate == LIGHT_MIN || coordinate == LIGHT_MAX ? 1 : 0;
    }

    private static int firstHaloAxis(int coordinate) {
        return coordinate == GEOMETRY_MIN || coordinate == GEOMETRY_MAX ? 1 : 0;
    }

    private static boolean insideFirstExpandedAxis(int coordinate) {
        return secondNormalAxis(coordinate) != 0
                || coordinate >= GEOMETRY_MIN && coordinate <= GEOMETRY_MAX;
    }

    private static int shellSampleCount(int[] indices) {
        int maximum = -1;
        for (int index : indices) {
            maximum = Math.max(maximum, index);
        }
        return maximum + 1;
    }

    private static int requiredShellIndex(
            int x,
            int y,
            int z,
            int minimum,
            int maximum,
            int[] indices,
            String domain
    ) {
        int index = shellIndexOrMissing(x, y, z, minimum, maximum, indices);
        if (index < 0) {
            throw new IndexOutOfBoundsException(domain + " boundary coordinate unavailable: ("
                    + x + ", " + y + ", " + z + ')');
        }
        return index;
    }

    private static int shellIndexOrMissing(
            int x,
            int y,
            int z,
            int minimum,
            int maximum,
            int[] indices
    ) {
        if (x < minimum || x > maximum || y < minimum || y > maximum || z < minimum || z > maximum) {
            return -1;
        }
        int dimension = maximum - minimum + 1;
        return indices[fullIndex(x, y, z, minimum, dimension)];
    }

    private static int fullIndex(int x, int y, int z, int minimum, int dimension) {
        return ((y - minimum) * dimension + (z - minimum)) * dimension + (x - minimum);
    }

    private static boolean insideCenter(int x, int y, int z) {
        return x >= CENTER_MIN && x <= CENTER_MAX
                && y >= CENTER_MIN && y <= CENTER_MAX
                && z >= CENTER_MIN && z <= CENTER_MAX;
    }

    private static int[] compressedCopy(int[] source, int expectedLength, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must be " + expectedLength + ", got " + source.length);
        }
        int first = source[0];
        for (int index = 1; index < source.length; index++) {
            if (source[index] != first) {
                return Arrays.copyOf(source, source.length);
            }
        }
        return new int[]{first};
    }

    private static byte[] compressedCopy(byte[] source, int expectedLength, String name) {
        Objects.requireNonNull(source, name);
        if (source.length != expectedLength) {
            throw new IllegalArgumentException(name + " length must be " + expectedLength + ", got " + source.length);
        }
        byte first = source[0];
        for (int index = 1; index < source.length; index++) {
            if (source[index] != first) {
                return Arrays.copyOf(source, source.length);
            }
        }
        return new byte[]{first};
    }

    private static int intValueAt(int[] values, int index) {
        return values.length == 1 ? values[0] : values[index];
    }

    private static byte byteValueAt(byte[] values, int index) {
        return values.length == 1 ? values[0] : values[index];
    }

    private static boolean logicalEquals(int[] left, int[] right, int count) {
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < count; index++) {
            if (intValueAt(left, index) != intValueAt(right, index)) {
                return false;
            }
        }
        return true;
    }

    private static boolean logicalEquals(byte[] left, byte[] right, int count) {
        if (left.length == 1 && right.length == 1) {
            return left[0] == right[0];
        }
        for (int index = 0; index < count; index++) {
            if (byteValueAt(left, index) != byteValueAt(right, index)) {
                return false;
            }
        }
        return true;
    }
}
