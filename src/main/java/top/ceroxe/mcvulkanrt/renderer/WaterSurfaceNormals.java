package top.ceroxe.mcvulkanrt.renderer;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.SplittableRandom;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Tangent-space slopes shared by the exposed faces of every water section. */
final class WaterSurfaceNormals {
    static final long TEXTURE_ID = 1L << 59;
    static final long MATERIAL_ID = 1L << 59;
    static final int PERIOD_BLOCKS = 128;
    private static final int TEXELS = 256;
    // Express motion in blocks/s so changing the tile size does not change the drift.
    static final float SCROLL_U = .375f / PERIOD_BLOCKS, SCROLL_V = -.1875f / PERIOD_BLOCKS;
    record Channels(float[] normals, float[] tangents, float[] uv) {}
    static final Channels EMPTY = new Channels(new float[0], new float[0], new float[0]);

    private WaterSurfaceNormals() {}

    static TextureAsset texture() {
        return NormalTile.TEXTURE;
    }

    private static final class NormalTile {
        private static final TextureAsset TEXTURE = buildTexture();
    }

    private static TextureAsset buildTexture() {
        var seed = new SplittableRandom(0x5741544552L);
        // Independent gradient fields spread the slopes across directions. The finest
        // cells still span almost seven texels, allowing smooth bilinear sampling.
        GradientLayer[] layers = {
                new GradientLayer(11, .105, seed),
                new GradientLayer(23, .068, seed),
                new GradientLayer(37, .036, seed)
        };
        double[] slope = new double[2];
        byte[] pixels = new byte[TEXELS * TEXELS * 4];
        for (int z = 0; z < TEXELS; z++) {
            for (int x = 0; x < TEXELS; x++) {
                double u = (x + .5) / TEXELS, v = (z + .5) / TEXELS;
                slope[0] = 0;
                slope[1] = 0;
                for (GradientLayer layer : layers) layer.addSlope(u, v, slope);
                double nx = -slope[0], nz = -slope[1];
                double inverse = 1 / Math.sqrt(1 + nx * nx + nz * nz);
                int at = 4 * (z * TEXELS + x);
                pixels[at] = encode(nx * inverse);
                pixels[at + 1] = encode(nz * inverse);
                pixels[at + 2] = encode(inverse);
                pixels[at + 3] = (byte) 255;
            }
        }
        return TextureAsset.builder(TEXTURE_ID, TEXELS, TEXELS).colorSpace(TextureAsset.ColorSpace.LINEAR)
                .pixelsRgba8(pixels).build();
    }

    private static byte encode(double normal) { return (byte) Math.round((normal + 1) * 127.5); }

    private static final class GradientLayer {
        private final int cells;
        private final double strength;
        private final double[] dx, dz;

        private GradientLayer(int cells, double strength, SplittableRandom seed) {
            this.cells = cells;
            this.strength = strength;
            dx = new double[cells * cells];
            dz = new double[dx.length];
            for (int i = 0; i < dx.length; i++) {
                double angle = seed.nextDouble(2 * Math.PI);
                dx[i] = Math.cos(angle);
                dz[i] = Math.sin(angle);
            }
        }

        // Differentiate a continuous height field instead of interpolating independent
        // normals. Wrapping the gradient lattice also keeps the slope continuous at the tile edge.
        private void addSlope(double u, double v, double[] slope) {
            double x = u * cells, z = v * cells;
            int ix = (int) x, iz = (int) z;
            x -= ix;
            z -= iz;
            int nextX = (ix + 1) % cells, nextZ = (iz + 1) % cells;
            int a = iz * cells + ix, b = iz * cells + nextX;
            int c = nextZ * cells + ix, d = nextZ * cells + nextX;
            double fa = dx[a] * x + dz[a] * z;
            double fb = dx[b] * (x - 1) + dz[b] * z;
            double fc = dx[c] * x + dz[c] * (z - 1);
            double fd = dx[d] * (x - 1) + dz[d] * (z - 1);
            double wx = fade(x), wz = fade(z);
            double dwx = fadeDerivative(x), dwz = fadeDerivative(z);
            slope[0] += strength * mix(mix(dx[a], dx[b], wx) + dwx * (fb - fa),
                    mix(dx[c], dx[d], wx) + dwx * (fd - fc), wz);
            slope[1] += strength * (mix(mix(dz[a], dz[b], wx), mix(dz[c], dz[d], wx), wz)
                    + dwz * (mix(fc, fd, wx) - mix(fa, fb, wx)));
        }

        private static double mix(double a, double b, double weight) { return a + (b - a) * weight; }

        private static double fade(double t) { return t * t * t * (t * (6 * t - 15) + 10); }

        private static double fadeDerivative(double t) {
            double edge = t * (t - 1);
            return 30 * edge * edge;
        }
    }

    static Channels channels(FloatBuffer positions, IntBuffer indices, int surfaceIndices,
                       int originX, int originY, int originZ) {
        if (surfaceIndices == 0) return EMPTY;
        int count = positions.limit() / 3;
        float[] normals = new float[count * 3], tangents = new float[count * 4], uv = new float[count * 2];
        int phaseX = Math.floorMod(originX, PERIOD_BLOCKS), phaseY = Math.floorMod(originY, PERIOD_BLOCKS), phaseZ = Math.floorMod(originZ, PERIOD_BLOCKS);
        for (int i = 0; i < surfaceIndices; i += 3) {
            int a = indices.get(i) * 3, b = indices.get(i + 1) * 3, c = indices.get(i + 2) * 3;
            float ax = positions.get(a), ay = positions.get(a + 1), az = positions.get(a + 2);
            float bx = positions.get(b) - ax, by = positions.get(b + 1) - ay, bz = positions.get(b + 2) - az;
            float cx = positions.get(c) - ax, cy = positions.get(c + 1) - ay, cz = positions.get(c + 2) - az;
            float nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
            // At a waterfall the second texture axis follows gravity, not the world Z axis.
            // A face owns its four vertices, including at the lip where the tangent frame changes.
            boolean wall=Math.abs(ny)<.001f*Math.max(Math.abs(nx),Math.abs(nz));
            boolean alongZ=wall && Math.abs(nx)>Math.abs(nz);
            float tx=wall?(alongZ?0:-Math.signum(nz)):1, tz=alongZ?Math.signum(nx):0;
            for (int j = i; j < i + 3; j++) {
                int vertex = indices.get(j), p = vertex * 3;
                normals[p] += nx; normals[p + 1] += ny; normals[p + 2] += nz;
                tangents[vertex * 4] = tx;
                tangents[vertex * 4 + 2] = tz;
                tangents[vertex * 4 + 3] = wall||ny<0?1:-1;
                uv[vertex * 2] = (alongZ?tz*(phaseZ+positions.get(p+2)):tx*(phaseX+positions.get(p))) / PERIOD_BLOCKS;
                uv[vertex * 2 + 1] = (wall?-(phaseY+positions.get(p+1)):phaseZ+positions.get(p+2)) / PERIOD_BLOCKS;
            }
        }
        for (int v = 0; v < count; v++) {
            if (tangents[v * 4 + 3] == 0) continue;
            int p = v * 3;
            float x = normals[p], y = normals[p + 1], z = normals[p + 2];
            float inverse = (float) (1 / Math.sqrt(x * x + y * y + z * z));
            normals[p] *= inverse; normals[p + 1] *= inverse; normals[p + 2] *= inverse;
        }
        return new Channels(normals, tangents, uv);
    }
}
