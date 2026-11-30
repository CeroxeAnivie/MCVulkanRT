package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Tangent-space slopes shared by the exposed faces of every water section. */
final class WaterSurfaceNormals {
    static final long TEXTURE_ID = 1L << 59;
    static final long MATERIAL_ID = 1L << 59;
    private static final int PERIOD_BLOCKS = 16;
    private static final int TEXELS = 64;
    // One repeat spans 16 blocks. The surface phase travels at 0.375 and 0.1875 blocks/s.
    static final float SCROLL_U = 3f / 128f, SCROLL_V = -3f / 256f;

    private WaterSurfaceNormals() {}

    static TextureAsset texture() {
        byte[] pixels = new byte[TEXELS * TEXELS * 4];
        for (int z = 0; z < TEXELS; z++) {
            for (int x = 0; x < TEXELS; x++) {
                double u = (x + .5) * (2 * Math.PI / TEXELS);
                double v = (z + .5) * (2 * Math.PI / TEXELS);
                // Integer wave vectors tile exactly, including their derivatives at the seam.
                double a = .048 * Math.cos(u + 2 * v);
                double b = .022 * Math.cos(3 * u - v + .8);
                double c = .009 * Math.cos(2 * u + 5 * v + 1.7);
                double nx = -(a + 3 * b + 2 * c), nz = -(2 * a - b + 5 * c);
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

    static void attach(MeshAsset.Builder mesh, float[] positions, int[] indices, int surfaceIndices,
                       int originX, int originZ) {
        if (surfaceIndices == 0) return;
        int count = positions.length / 3;
        float[] normals = new float[count * 3], tangents = new float[count * 4], uv = new float[count * 2];
        int phaseX = Math.floorMod(originX, PERIOD_BLOCKS), phaseZ = Math.floorMod(originZ, PERIOD_BLOCKS);
        for (int i = 0; i < surfaceIndices; i += 3) {
            int a = indices[i] * 3, b = indices[i + 1] * 3, c = indices[i + 2] * 3;
            float bx = positions[b] - positions[a], by = positions[b + 1] - positions[a + 1], bz = positions[b + 2] - positions[a + 2];
            float cx = positions[c] - positions[a], cy = positions[c + 1] - positions[a + 1], cz = positions[c + 2] - positions[a + 2];
            float nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
            for (int j = i; j < i + 3; j++) {
                int vertex = indices[j], p = vertex * 3;
                normals[p] += nx; normals[p + 1] += ny; normals[p + 2] += nz;
                tangents[vertex * 4] = 1;
                tangents[vertex * 4 + 3] = -1;
                uv[vertex * 2] = (phaseX + positions[p]) / PERIOD_BLOCKS;
                uv[vertex * 2 + 1] = (phaseZ + positions[p + 2]) / PERIOD_BLOCKS;
            }
        }
        for (int v = 0; v < count; v++) {
            if (tangents[v * 4 + 3] == 0) continue;
            int p = v * 3;
            float x = normals[p], y = normals[p + 1], z = normals[p + 2];
            float inverse = (float) (1 / Math.sqrt(x * x + y * y + z * z));
            normals[p] *= inverse; normals[p + 1] *= inverse; normals[p + 2] *= inverse;
        }
        mesh.normals(normals).tangents(tangents).textureCoordinates(uv);
    }
}
