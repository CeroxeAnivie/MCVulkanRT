package top.ceroxe.mcvulkanrt.renderer.scene;

/** Canonical octahedral normal packing shared by vanilla and RT section traces. */
public final class SectionTraceNormal {
    private SectionTraceNormal() {
    }

    public static int fromFixedPositions(int[] positions) {
        if (positions == null || positions.length != 12) {
            throw new IllegalArgumentException("quad positions must contain four vertices");
        }
        float ax = positions[3] - positions[0];
        float ay = positions[4] - positions[1];
        float az = positions[5] - positions[2];
        float bx = positions[6] - positions[0];
        float by = positions[7] - positions[1];
        float bz = positions[8] - positions[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!Float.isFinite(length) || length <= 1.0e-8F) {
            return SectionRenderTrace.UNKNOWN;
        }
        nx /= length;
        ny /= length;
        nz /= length;
        float reciprocal = 1.0F / (Math.abs(nx) + Math.abs(ny) + Math.abs(nz));
        float ox = nx * reciprocal;
        float oy = ny * reciprocal;
        if (nz < 0.0F) {
            float previousX = ox;
            ox = (1.0F - Math.abs(oy)) * Math.signum(previousX);
            oy = (1.0F - Math.abs(previousX)) * Math.signum(oy);
        }
        int packedX = Math.round(Math.max(-1.0F, Math.min(1.0F, ox)) * 32767.0F) & 0xFFFF;
        int packedY = Math.round(Math.max(-1.0F, Math.min(1.0F, oy)) * 32767.0F) & 0xFFFF;
        return packedX | (packedY << 16);
    }
}
