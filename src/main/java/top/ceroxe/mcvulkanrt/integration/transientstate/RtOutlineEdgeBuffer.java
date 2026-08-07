package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/** Camera-relative final line segments for block/debug outline phases. */
final class RtOutlineEdgeBuffer {
    private static final int CAPACITY = RtTransientKind.BLOCK_OUTLINE.maximumPerFrame();
    private static final RtOutlineRenderStyle[] STYLES = RtOutlineRenderStyle.values();
    private final float[] endpoints = new float[CAPACITY * 6];
    private final float[] widths = new float[CAPACITY];
    private final int[] colors = new int[CAPACITY];
    private final byte[] styles = new byte[CAPACITY];
    private final byte[] afterTerrain = new byte[CAPACITY];
    private int size;

    void clear() { size = 0; }

    boolean add(
            Matrix4fc pose,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int color, float width, RtOutlineRenderStyle style, boolean afterTerrain
    ) {
        if (size == CAPACITY) return false;
        if (pose == null || style == null || !pose.isFinite() || !finite(x0, y0, z0, x1, y1, z1)
                || !Float.isFinite(width) || width <= 0.0F) {
            throw new IllegalArgumentException("invalid outline-edge payload");
        }
        int offset = size * 6;
        endpoints[offset] = transformX(pose, x0, y0, z0);
        endpoints[offset + 1] = transformY(pose, x0, y0, z0);
        endpoints[offset + 2] = transformZ(pose, x0, y0, z0);
        endpoints[offset + 3] = transformX(pose, x1, y1, z1);
        endpoints[offset + 4] = transformY(pose, x1, y1, z1);
        endpoints[offset + 5] = transformZ(pose, x1, y1, z1);
        for (int component = 0; component < 6; component++) {
            if (!Float.isFinite(endpoints[offset + component])) {
                throw new IllegalArgumentException("outline transform exceeded float range");
            }
        }
        colors[size] = color;
        styles[size] = (byte) style.ordinal();
        widths[size] = width;
        this.afterTerrain[size] = (byte) (afterTerrain ? 1 : 0);
        size++;
        return true;
    }

    int size() { return size; }
    RtOutlineEdgeSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        int offset = index * 6;
        return new RtOutlineEdgeSnapshot(
                endpoints[offset], endpoints[offset + 1], endpoints[offset + 2],
                endpoints[offset + 3], endpoints[offset + 4], endpoints[offset + 5],
                colors[index], widths[index], STYLES[styles[index]],
                afterTerrain[index] != 0
        );
    }
    long payloadBytes() { return size * (6L * Float.BYTES + Float.BYTES + Integer.BYTES + Byte.BYTES); }

    private static float transformX(Matrix4fc m, double x, double y, double z) {
        return (float) (m.m00() * x + m.m10() * y + m.m20() * z + m.m30());
    }
    private static float transformY(Matrix4fc m, double x, double y, double z) {
        return (float) (m.m01() * x + m.m11() * y + m.m21() * z + m.m31());
    }
    private static float transformZ(Matrix4fc m, double x, double y, double z) {
        return (float) (m.m02() * x + m.m12() * y + m.m22() * z + m.m32());
    }
    private static boolean finite(double a, double b, double c, double d, double e, double f) {
        return Double.isFinite(a) && Double.isFinite(b) && Double.isFinite(c)
                && Double.isFinite(d) && Double.isFinite(e) && Double.isFinite(f);
    }
}
