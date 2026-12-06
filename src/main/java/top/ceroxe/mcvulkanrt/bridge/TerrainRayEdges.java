package top.ceroxe.mcvulkanrt.bridge;

/** Gives exact block-grid quad edges a small overlap in the RT mesh. */
public final class TerrainRayEdges {
    private static final float EDGE_OVERLAP = 1f / 2048;

    private TerrainRayEdges() {}

    static void overlapUnitFaces(float[] positions) {
        for (int start = 0; start < positions.length; start += 12) overlapUnitFace(positions, start);
    }

    /** Only a complete, flat unit square on the block grid is eligible. */
    public static void overlapUnitFace(float[] positions, int start) {
        int axis = positions[start] == positions[start + 6] ? 0
                : positions[start + 1] == positions[start + 7] ? 1 : 2;
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        float plane = positions[start + axis];
        float u0 = positions[start + u], u2 = positions[start + 6 + u];
        float v0 = positions[start + v], v2 = positions[start + 6 + v];
        if (!gridCoordinate(plane) || !gridCoordinate(u0) || !gridCoordinate(v0)
                || !gridCoordinate(u2) || !gridCoordinate(v2)
                || Math.abs(u2 - u0) != 1 || Math.abs(v2 - v0) != 1
                || positions[start + 3 + axis] != plane || positions[start + 6 + axis] != plane
                || positions[start + 9 + axis] != plane) return;
        float u1 = positions[start + 3 + u], u3 = positions[start + 9 + u];
        float v1 = positions[start + 3 + v], v3 = positions[start + 9 + v];
        if (!((u1 == u0 && v1 == v2 && u3 == u2 && v3 == v0)
                || (u1 == u2 && v1 == v0 && u3 == u0 && v3 == v2))) return;
        float midU = (u0 + u2) * .5f, midV = (v0 + v2) * .5f;
        for (int offset = start; offset < start + 12; offset += 3) {
            positions[offset + u] += Math.copySign(EDGE_OVERLAP, positions[offset + u] - midU);
            positions[offset + v] += Math.copySign(EDGE_OVERLAP, positions[offset + v] - midV);
        }
    }

    private static boolean gridCoordinate(float value) {
        return value >= 0 && value <= 16 && value == (int) value;
    }
}
