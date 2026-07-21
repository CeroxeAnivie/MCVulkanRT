package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Deterministic, first-difference comparison for renderer-neutral section traces. */
public final class SectionRenderTraceComparator {
    private SectionRenderTraceComparator() {
    }

    public static Result compare(SectionRenderTrace expected, SectionRenderTrace actual, Policy policy) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        Objects.requireNonNull(policy, "policy");
        if (!expected.key().equals(actual.key())) {
            return Result.difference("sectionKey", -1, expected.key().toString(), actual.key().toString());
        }
        if (expected.contentRevision() >= 0L && actual.contentRevision() >= 0L
                && expected.contentRevision() != actual.contentRevision()) {
            return Result.difference("contentRevision", -1,
                    Long.toString(expected.contentRevision()), Long.toString(actual.contentRevision()));
        }

        boolean compareOwnership = ownershipKnown(expected.quads()) && ownershipKnown(actual.quads());
        List<SectionRenderTrace.Quad> expectedQuads = sorted(expected.quads(), compareOwnership);
        List<SectionRenderTrace.Quad> actualQuads = sorted(actual.quads(), compareOwnership);
        if (expectedQuads.size() != actualQuads.size()) {
            return Result.difference("quadCount", -1,
                    Integer.toString(expectedQuads.size()), Integer.toString(actualQuads.size()));
        }
        for (int index = 0; index < expectedQuads.size(); index++) {
            SectionRenderTrace.Quad expectedQuad = expectedQuads.get(index);
            SectionRenderTrace.Quad actualQuad = actualQuads.get(index);
            Result difference = compareQuad(index, expectedQuad, actualQuad, policy);
            if (!difference.matches()) {
                return difference;
            }
        }
        return Result.match(expectedQuads.size());
    }

    private static Result compareQuad(
            int index,
            SectionRenderTrace.Quad expected,
        SectionRenderTrace.Quad actual,
            Policy policy
    ) {
        if (expected.sourceBlockIndex() != SectionRenderTrace.UNKNOWN
                && actual.sourceBlockIndex() != SectionRenderTrace.UNKNOWN) {
            Result ownership = compareScalar(
                    index, "sourceBlockIndex", expected.sourceBlockIndex(), actual.sourceBlockIndex()
            );
            if (!ownership.matches()) {
                return locate(ownership, expected, actual);
            }
        }
        if (expected.faceDirection() != SectionRenderTrace.UNKNOWN
                && actual.faceDirection() != SectionRenderTrace.UNKNOWN) {
            Result direction = compareScalar(
                    index, "faceDirection", expected.faceDirection(), actual.faceDirection()
            );
            if (!direction.matches()) {
                return locate(direction, expected, actual);
            }
        }
        Result result = compareArray(index, "position", expected.positions(), actual.positions());
        if (!result.matches()) {
            return locate(result, expected, actual);
        }
        if (policy.compareNormals()) {
            result = compareScalar(index, "normalOct16", expected.normalOct16(), actual.normalOct16());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
        }
        if (policy.compareUv0()) {
            result = compareKnownArray(index, "uv0", expected.uv0(), actual.uv0());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
        }
        if (policy.compareSemanticFacts()) {
            result = compareScalar(index, "tintIndex", expected.tintIndex(), actual.tintIndex());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareKnownArray(index, "shadeFactor", expected.shadeFactors(), actual.shadeFactors());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "mediumTypeId", expected.mediumTypeId(), actual.mediumTypeId());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "mediumAmount", expected.mediumAmount(), actual.mediumAmount());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "fluidFlowX", expected.fluidFlowX(), actual.fluidFlowX());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "fluidFlowZ", expected.fluidFlowZ(), actual.fluidFlowZ());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "fluidOverlay", expected.fluidOverlay(), actual.fluidOverlay());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareKnownArray(index, "fluidHeight", expected.fluidHeights(), actual.fluidHeights());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
        }
        if (policy.compareColors()) {
            result = compareKnownArray(index, "color", expected.colors(), actual.colors());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
        }
        if (policy.compareLightmaps()) {
            result = compareKnownArray(index, "lightmap", expected.lightmaps(), actual.lightmaps());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
        }
        if (policy.compareMaterialIdentity()) {
            result = compareScalar(index, "layer", expected.layer(), actual.layer());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "voxelTypeId", expected.voxelTypeId(), actual.voxelTypeId());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "textureId", expected.textureId(), actual.textureId());
            if (!result.matches()) {
                return locate(result, expected, actual);
            }
            result = compareScalar(index, "materialFlags", expected.materialFlags(), actual.materialFlags());
        }
        return result.matches() ? result : locate(result, expected, actual);
    }

    private static Result compareScalar(int quad, String field, int expected, int actual) {
        if (expected == SectionRenderTrace.UNKNOWN || actual == SectionRenderTrace.UNKNOWN || expected == actual) {
            return Result.match(0);
        }
        return Result.difference(field, quad, Integer.toString(expected), Integer.toString(actual));
    }

    private static Result compareArray(int quad, String field, int[] expected, int[] actual) {
        for (int index = 0; index < expected.length; index++) {
            if (expected[index] != actual[index]) {
                return Result.difference(field + "[" + index + "]", quad,
                        Integer.toString(expected[index]), Integer.toString(actual[index]));
            }
        }
        return Result.match(0);
    }

    /** Unknown is a capture-capability marker, not a semantic value to compare. */
    private static Result compareKnownArray(int quad, String field, int[] expected, int[] actual) {
        for (int index = 0; index < expected.length; index++) {
            if (expected[index] == SectionRenderTrace.UNKNOWN || actual[index] == SectionRenderTrace.UNKNOWN) {
                continue;
            }
            if (expected[index] != actual[index]) {
                return Result.difference(field + "[" + index + "]", quad,
                        Integer.toString(expected[index]), Integer.toString(actual[index]));
            }
        }
        return Result.match(0);
    }

    private static List<SectionRenderTrace.Quad> sorted(
            List<SectionRenderTrace.Quad> quads,
            boolean compareOwnership
    ) {
        List<SectionRenderTrace.Quad> sorted = new ArrayList<>(quads.size());
        for (SectionRenderTrace.Quad quad : quads) {
            sorted.add(canonicalVertexRotation(quad));
        }
        Comparator<SectionRenderTrace.Quad> comparator = Comparator
                .comparing(SectionRenderTrace.Quad::positions, SectionRenderTraceComparator::compareInts)
                .thenComparing(SectionRenderTrace.Quad::uv0, SectionRenderTraceComparator::compareInts)
                .thenComparingInt(SectionRenderTrace.Quad::layer)
                .thenComparingInt(SectionRenderTrace.Quad::voxelTypeId)
                .thenComparingInt(SectionRenderTrace.Quad::textureId);
        if (compareOwnership) {
            comparator = Comparator.comparingInt(SectionRenderTrace.Quad::sourceBlockIndex)
                    .thenComparingInt(SectionRenderTrace.Quad::faceDirection)
                    .thenComparing(comparator);
        }
        sorted.sort(comparator);
        return sorted;
    }

    /**
     * A quad has no semantic first corner. Vanilla baked models and the RT
     * generated-face path may choose different cyclic starts while preserving
     * the same winding and per-vertex attributes. Canonicalize only rotations;
     * reversing the order remains a real winding/normal failure.
     */
    private static SectionRenderTrace.Quad canonicalVertexRotation(SectionRenderTrace.Quad quad) {
        int[] positions = quad.positions();
        int bestRotation = 0;
        for (int candidate = 1; candidate < 4; candidate++) {
            if (compareRotated(positions, candidate, bestRotation, 3) < 0) {
                bestRotation = candidate;
            }
        }
        if (bestRotation == 0) {
            return quad;
        }
        return new SectionRenderTrace.Quad(
                quad.layer(), quad.voxelTypeId(), quad.textureId(), quad.materialFlags(),
                rotate(positions, bestRotation, 3), quad.normalOct16(),
                rotate(quad.uv0(), bestRotation, 2),
                rotate(quad.colors(), bestRotation, 1),
                rotate(quad.lightmaps(), bestRotation, 1),
                quad.sourceBlockIndex(), quad.faceDirection(), quad.tintIndex(),
                rotate(quad.shadeFactors(), bestRotation, 1),
                quad.mediumTypeId(), quad.mediumAmount(), quad.fluidFlowX(), quad.fluidFlowZ(),
                quad.fluidOverlay(), rotate(quad.fluidHeights(), bestRotation, 1)
        );
    }

    private static int compareRotated(int[] values, int leftRotation, int rightRotation, int stride) {
        for (int vertex = 0; vertex < 4; vertex++) {
            int leftVertex = (vertex + leftRotation) & 3;
            int rightVertex = (vertex + rightRotation) & 3;
            for (int component = 0; component < stride; component++) {
                int comparison = Integer.compare(
                        values[leftVertex * stride + component],
                        values[rightVertex * stride + component]
                );
                if (comparison != 0) {
                    return comparison;
                }
            }
        }
        return 0;
    }

    private static int[] rotate(int[] values, int rotation, int stride) {
        int[] rotated = new int[values.length];
        for (int vertex = 0; vertex < 4; vertex++) {
            int sourceVertex = (vertex + rotation) & 3;
            System.arraycopy(values, sourceVertex * stride, rotated, vertex * stride, stride);
        }
        return rotated;
    }

    private static boolean ownershipKnown(List<SectionRenderTrace.Quad> quads) {
        return quads.stream().allMatch(quad -> quad.sourceBlockIndex() != SectionRenderTrace.UNKNOWN);
    }

    private static Result locate(
            Result result,
            SectionRenderTrace.Quad expected,
            SectionRenderTrace.Quad actual
    ) {
        if (result.matches()) {
            return result;
        }
        SectionRenderTrace.Quad owner = expected.sourceBlockIndex() != SectionRenderTrace.UNKNOWN
                ? expected
                : actual;
        Difference difference = result.firstDifference();
        return new Result(
                false,
                result.comparedQuads(),
                new Difference(
                        difference.field(),
                        difference.quadIndex(),
                        difference.expected(),
                        difference.actual(),
                        owner.sourceBlockIndex(),
                        owner.faceDirection(),
                        vertexIndex(difference.field())
                )
        );
    }

    private static int vertexIndex(String field) {
        int open = field.indexOf('[');
        int close = field.indexOf(']', open + 1);
        if (open < 0 || close < 0) {
            return SectionRenderTrace.UNKNOWN;
        }
        try {
            int component = Integer.parseInt(field.substring(open + 1, close));
            if (field.startsWith("position")) {
                return component / 3;
            }
            if (field.startsWith("uv0")) {
                return component / 2;
            }
            if (field.startsWith("color") || field.startsWith("lightmap")
                    || field.startsWith("shadeFactor") || field.startsWith("fluidHeight")) {
                return component;
            }
        } catch (NumberFormatException ignored) {
            return SectionRenderTrace.UNKNOWN;
        }
        return SectionRenderTrace.UNKNOWN;
    }

    private static int compareInts(int[] left, int[] right) {
        for (int index = 0; index < left.length; index++) {
            int comparison = Integer.compare(left[index], right[index]);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    public record Policy(
            boolean compareNormals,
            boolean compareUv0,
            boolean compareColors,
            boolean compareLightmaps,
            boolean compareMaterialIdentity,
            boolean compareSemanticFacts
    ) {
        public static Policy geometryOnly() {
            return new Policy(true, false, false, false, false, false);
        }

        public static Policy full() {
            return new Policy(true, true, true, true, true, true);
        }
    }

    public record Result(boolean matches, int comparedQuads, Difference firstDifference) {
        private static Result match(int comparedQuads) {
            return new Result(true, comparedQuads, null);
        }

        private static Result difference(String field, int quadIndex, String expected, String actual) {
            return new Result(false, Math.max(0, quadIndex), new Difference(
                    field, quadIndex, expected, actual,
                    SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN, SectionRenderTrace.UNKNOWN
            ));
        }
    }

    public record Difference(
            String field,
            int quadIndex,
            String expected,
            String actual,
            int sourceBlockIndex,
            int faceDirection,
            int vertexIndex
    ) {
        public int blockX() {
            return sourceBlockIndex == SectionRenderTrace.UNKNOWN
                    ? SectionRenderTrace.UNKNOWN
                    : sourceBlockIndex & 15;
        }

        public int blockY() {
            return sourceBlockIndex == SectionRenderTrace.UNKNOWN
                    ? SectionRenderTrace.UNKNOWN
                    : sourceBlockIndex >>> 8;
        }

        public int blockZ() {
            return sourceBlockIndex == SectionRenderTrace.UNKNOWN
                    ? SectionRenderTrace.UNKNOWN
                    : sourceBlockIndex >>> 4 & 15;
        }
    }
}
