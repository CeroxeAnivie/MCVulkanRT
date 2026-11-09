package top.ceroxe.mcvulkanrt.bridge;

/** RT-only opacity hierarchy. Native pixels and animation buffers are never changed. */
public final class ShadowOpacityMips {
    private ShadowOpacityMips() {}
    public record Chain(int levels, byte[] rgba) {}

    public static Chain build(int width, int height, byte[] source) {
        if (width <= 0 || height <= 0 || source.length != Math.multiplyExact(Math.multiplyExact(width, height), 4))
            throw new IllegalArgumentException("Invalid opacity image");
        int levels = 1, bytes = source.length;
        for (int size = Math.max(width, height); size > 1; size >>= 1) {
            bytes = Math.addExact(bytes, Math.multiplyExact(Math.max(1, width >> levels) * Math.max(1, height >> levels), 4));
            levels++;
        }
        int stride = width + 1;
        long[] covered = new long[Math.multiplyExact(stride, height + 1)], alpha = new long[covered.length];
        boolean binary = true;
        for (int y = 0; y < height; y++) {
            long rowCovered = 0, rowAlpha = 0;
            for (int x = 0; x < width; x++) {
                int value = Byte.toUnsignedInt(source[(y * width + x) * 4 + 3]);
                binary &= value == 0 || value == 255;
                rowCovered += value >= 26 ? 1 : 0; rowAlpha += value;
                covered[(y + 1) * stride + x + 1] = covered[y * stride + x + 1] + rowCovered;
                alpha[(y + 1) * stride + x + 1] = alpha[y * stride + x + 1] + rowAlpha;
            }
        }
        byte[] result = new byte[bytes];
        int offset = 0;
        for (int level = 0; level < levels; level++) {
            int w = Math.max(1, width >> level), h = Math.max(1, height >> level);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                double x0 = (double)x * width / w, x1 = (double)(x + 1) * width / w;
                double y0 = (double)y * height / h, y1 = (double)(y + 1) * height / h;
                double area = (x1 - x0) * (y1 - y0);
                result[offset++] = (byte)Math.clamp(Math.round(255 * area(covered, stride, width, height, x0, y0, x1, y1) / area), 0, 255);
                result[offset++] = (byte)(binary ? 255 : 0);
                result[offset++] = (byte)255; // Project-owned coverage layout marker.
                result[offset++] = level == 0 ? source[(y * width + x) * 4 + 3]
                        : (byte)Math.clamp(Math.round(area(alpha, stride, width, height, x0, y0, x1, y1) / area), 0, 255);
            }
        }
        return new Chain(levels, result);
    }
    private static double area(long[] sum, int stride, int width, int height, double x0, double y0, double x1, double y1) {
        return integral(sum, stride, width, height, x1, y1) - integral(sum, stride, width, height, x0, y1)
                - integral(sum, stride, width, height, x1, y0) + integral(sum, stride, width, height, x0, y0);
    }
    private static double integral(long[] sum, int stride, int width, int height, double x, double y) {
        int ix = Math.min((int)x, width - 1), iy = Math.min((int)y, height - 1);
        double fx = x - ix, fy = y - iy;
        double a = sum[iy * stride + ix] * (1 - fx) + sum[iy * stride + ix + 1] * fx;
        double b = sum[(iy + 1) * stride + ix] * (1 - fx) + sum[(iy + 1) * stride + ix + 1] * fx;
        return a * (1 - fy) + b * fy;
    }
}
