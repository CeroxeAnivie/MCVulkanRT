package top.ceroxe.mcvulkanrt.terrain;

/** Back-facing spans of a sequential quad mesh, in its original vertex order. */
public final class TerrainFaceRanges {
    private static final int AXIS_DIRECTIONS = 6;
    private static final int VERTICES_PER_QUAD = 4;
    private static final int COORDINATES_PER_QUAD = 3 * VERTICES_PER_QUAD;
    private static final int MIN_SPLIT_QUADS = 32;
    private static final double PLANE_MARGIN = 1.0 / 256.0;

    private final int quads;
    private final Run prefix;
    private final Run suffix;
    private final Run[] interior;

    private TerrainFaceRanges(int quads, Run prefix, Run suffix, Run[] interior) {
        this.quads = quads;
        this.prefix = prefix;
        this.suffix = suffix;
        this.interior = interior;
    }

    public static TerrainFaceRanges capture(float[] positions) {
        int quads = positions.length / COORDINATES_PER_QUAD;
        if (quads == 0) return null;
        Run prefix = null;
        Run suffix = null;
        Run[] interior = null;
        int start = 0;
        int direction = direction(positions, 0);
        float plane = plane(positions, 0, direction);
        for (int quad = 1; quad <= quads; quad++) {
            int next = quad == quads ? -2 : direction(positions, quad);
            if (direction == next) {
                if (direction >= 0) {
                    float candidate = plane(positions, quad, direction);
                    plane = direction % 2 == 0 ? Math.min(plane, candidate) : Math.max(plane, candidate);
                }
                continue;
            }
            if (direction >= 0) {
                if (start == 0) prefix = new Run(start, quad, direction, plane);
                else if (quad == quads) suffix = new Run(start, quad, direction, plane);
                else if (quad - start >= MIN_SPLIT_QUADS) {
                    if (interior == null) interior = new Run[AXIS_DIRECTIONS];
                    Run previous = interior[direction];
                    if (previous == null || quad - start > previous.length()) {
                        interior[direction] = new Run(start, quad, direction, plane);
                    }
                }
            }
            start = quad;
            direction = next;
            plane = plane(positions, quad, direction);
        }
        return prefix == null && suffix == null && interior == null ? null
                : new TerrainFaceRanges(quads, prefix, suffix, interior);
    }

    /** Fill up to two ranges. Splitting a draw is reserved for larger savings. */
    public boolean select(double x, double y, double z, Selection result) {
        int first = prefix != null && prefix.backFacing(x, y, z) ? prefix.end : 0;
        int end = suffix != null && suffix.backFacing(x, y, z) ? suffix.start : quads;
        Run gap = null;
        if (interior != null) {
            int minimum = Math.max(MIN_SPLIT_QUADS, (end - first) / 8);
            for (Run run : interior) {
                if (run != null && run.length() >= minimum && run.backFacing(x, y, z)
                        && (gap == null || run.length() > gap.length())) gap = run;
            }
        }
        if (first == 0 && end == quads && gap == null) return false;
        result.first = first;
        result.firstCount = (gap == null ? end : gap.start) - first;
        result.second = gap == null ? 0 : gap.end;
        result.secondCount = gap == null ? 0 : end - gap.end;
        return true;
    }

    private static float plane(float[] positions, int quad, int direction) {
        return direction < 0 ? 0 : positions[quad * COORDINATES_PER_QUAD + direction / 2];
    }

    private static int direction(float[] positions, int quad) {
        int start = quad * COORDINATES_PER_QUAD;
        for (int axis = 0; axis < 3; axis++) {
            int a = start + axis;
            float plane = positions[a];
            if (!Float.isFinite(plane) || plane != positions[a + 3] || plane != positions[a + 6] || plane != positions[a + 9]) continue;
            int u = start + (axis + 1) % 3;
            int v = start + (axis + 2) % 3;
            double first = signedArea(positions, u, v, 0, 3, 6);
            double second = signedArea(positions, u, v, 6, 9, 0);
            // Both triangles must have the same nonzero winding. Keep warped, degenerate and two-sided quads.
            if (Double.isFinite(first) && Double.isFinite(second)) {
                if (first > 0 && second > 0) return 2 * axis;
                if (first < 0 && second < 0) return 2 * axis + 1;
            }
        }
        return -1;
    }

    private static double signedArea(float[] p, int u, int v, int a, int b, int c) {
        return ((double) p[u + b] - p[u + a]) * ((double) p[v + c] - p[v + a])
                - ((double) p[v + b] - p[v + a]) * ((double) p[u + c] - p[u + a]);
    }

    private record Run(int start, int end, int direction, float plane) {
        int length() { return end - start; }

        boolean backFacing(double x, double y, double z) {
            double eye = switch (direction / 2) {
                case 0 -> x;
                case 1 -> y;
                default -> z;
            };
            return direction % 2 == 0 ? eye < plane - PLANE_MARGIN : eye > plane + PLANE_MARGIN;
        }
    }

    /** Render-thread scratch in quad units. Values are valid when select returns true. */
    public static final class Selection {
        public int first, firstCount, second, secondCount;
    }
}
