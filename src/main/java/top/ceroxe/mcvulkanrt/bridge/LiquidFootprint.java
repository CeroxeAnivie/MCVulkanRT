package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Matrix4dc;

/** Bounds of the volume integration geometry, in section coordinates. */
record LiquidFootprint(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
    static LiquidFootprint fromVertices(float[] vertices) {
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int i = LiquidMesh.VOLUME_POSITION; i < vertices.length; i += LiquidMesh.STRIDE_FLOATS) {
            float x = vertices[i], y = vertices[i + 1], z = vertices[i + 2];
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
            x1 = Math.max(x1, x); y1 = Math.max(y1, y); z1 = Math.max(z1, z);
        }
        return new LiquidFootprint(x0, y0, z0, x1, y1, z1);
    }

    /** Reused each frame. A box crossing the eye plane takes the full viewport. */
    static final class Screen {
        int left, bottom, right, top;
        private int width, height;

        void reset(int width, int height) {
            this.width = width; this.height = height;
            left = width; bottom = height; right = top = 0;
        }

        void full() { left = bottom = 0; right = width; top = height; }
        boolean isFull() { return left == 0 && bottom == 0 && right == width && top == height; }
        boolean isEmpty() { return left >= right || bottom >= top; }

        void include(Matrix4dc clip, LiquidFootprint box) {
            if (isFull()) return;
            double xmin = Double.POSITIVE_INFINITY, xmax = -xmin, ymin = xmin, ymax = -xmin;
            // Match the float matrix uploaded to the shader. The error margin covers
            // GPU multiply-add rounding before division, including a nearly zero w.
            for (int i = 0; i < 8; i++) {
                float x = (i & 1) == 0 ? box.minX : box.maxX;
                float y = (i & 2) == 0 ? box.minY : box.maxY;
                float z = (i & 4) == 0 ? box.minZ : box.maxZ;
                double cx = coord(clip, 0, x, y, z), cy = coord(clip, 1, x, y, z), w = coord(clip, 3, x, y, z);
                double errW = error(clip, 3, x, y, z);
                if (!(w > errW) || !Double.isFinite(cx + cy + w)) { full(); return; }
                double nx = cx / w, ny = cy / w;
                double ex = (error(clip, 0, x, y, z) + Math.abs(nx) * errW) / (w - errW);
                double ey = (error(clip, 1, x, y, z) + Math.abs(ny) * errW) / (w - errW);
                xmin = Math.min(xmin, nx - ex); xmax = Math.max(xmax, nx + ex);
                ymin = Math.min(ymin, ny - ey); ymax = Math.max(ymax, ny + ey);
            }
            // Perspective extrema occur at box vertices while w stays positive.
            int x0 = lowPixel(xmin, width), x1 = highPixel(xmax, width);
            int y0 = lowPixel(ymin, height), y1 = highPixel(ymax, height);
            if (x0 >= x1 || y0 >= y1) return;
            left = Math.min(left, x0); right = Math.max(right, x1);
            bottom = Math.min(bottom, y0); top = Math.max(top, y1);
        }

        private static int lowPixel(double ndc, int size) {
            return (int)Math.clamp(Math.floor((ndc + 1) * .5 * size) - 1, 0, size);
        }
        private static int highPixel(double ndc, int size) {
            return (int)Math.clamp(Math.ceil((ndc + 1) * .5 * size) + 1, 0, size);
        }
        private static double coord(Matrix4dc m, int r, float x, float y, float z) {
            return (double)(float)m.get(0,r)*x + (double)(float)m.get(1,r)*y + (double)(float)m.get(2,r)*z + (float)m.get(3,r);
        }
        private static double error(Matrix4dc m, int r, float x, float y, float z) {
            return 1e-6 * (1 + Math.abs(m.get(0,r)*x) + Math.abs(m.get(1,r)*y) + Math.abs(m.get(2,r)*z) + Math.abs(m.get(3,r)));
        }
    }
}
