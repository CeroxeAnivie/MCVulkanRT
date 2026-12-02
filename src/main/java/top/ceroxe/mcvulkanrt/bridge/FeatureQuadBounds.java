package top.ceroxe.mcvulkanrt.bridge;

/** Bounds of nonempty, finite XYZ quads from the feature decoder. */
final class FeatureQuadBounds {
    private FeatureQuadBounds() {}

    static double[] measure(float[] positions) {
        double[] bounds = new double[6];
        for (int axis = 0; axis < 3; axis++) {
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            for (int i = axis; i < positions.length; i += 12) {
                int a = Float.floatToRawIntBits(positions[i]);
                int b = Float.floatToRawIntBits(positions[i + 3]);
                int c = Float.floatToRawIntBits(positions[i + 6]);
                int d = Float.floatToRawIntBits(positions[i + 9]);
                int first = flipNegative(a), opposite = flipNegative(c);
                min = Math.min(min, Math.min(first, opposite));
                max = Math.max(max, Math.max(first, opposite));
                // On an axis-aligned cuboid face both diagonals have the same coordinate
                // pair on this axis. Check the emitted bits since the pose can rotate it.
                if ((a == b && c == d) || (a == d && c == b)) continue;
                b = flipNegative(b);
                d = flipNegative(d);
                min = Math.min(min, Math.min(b, d));
                max = Math.max(max, Math.max(b, d));
            }
            bounds[axis] = Float.intBitsToFloat(flipNegative(min));
            bounds[axis + 3] = Float.intBitsToFloat(flipNegative(max));
        }
        return bounds;
    }

    // This reversible mapping sorts finite floats as signed ints, including -0 before +0.
    private static int flipNegative(int bits) {
        return bits ^ ((bits >> 31) & Integer.MAX_VALUE);
    }
}
