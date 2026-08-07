package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Detached mesh payload used for exact cache comparison before assigning a resident identity. */
final class RtFramePrimitiveGeometry {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    final float[] positions;
    final float[] normals;
    final float[] uvs;
    final float[] lightmap;
    final int[] colors;
    final int[] indices;
    final long[] materials;
    final long fingerprint;
    final long retainedBytes;

    RtFramePrimitiveGeometry(
            float[] positions,
            float[] normals,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int[] indices,
            long[] materials
    ) {
        this.positions = positions;
        this.normals = normals;
        this.uvs = uvs;
        this.lightmap = lightmap;
        this.colors = colors;
        this.indices = indices;
        this.materials = materials;
        fingerprint = fingerprint();
        retainedBytes = Math.addExact(
                Math.addExact(
                        Math.multiplyExact(
                                (long) positions.length + normals.length + uvs.length
                                        + lightmap.length,
                                Float.BYTES
                        ),
                        Math.multiplyExact((long) colors.length + indices.length, Integer.BYTES)
                ),
                Math.multiplyExact((long) materials.length, Long.BYTES)
        );
    }

    MeshAsset build(long meshId) {
        return MeshAsset.builder(meshId, positions, indices, materials)
                .normals(normals)
                .textureCoordinates(uvs)
                .lightmapCoordinates(lightmap)
                .vertexColorsRgba8(colors)
                .build();
    }

    boolean contentEquals(MeshAsset mesh) {
        return equal(mesh.positions(), positions)
                && equal(mesh.normals(), normals)
                && equal(mesh.textureCoordinates(), uvs)
                && equal(mesh.lightmapCoordinates(), lightmap)
                && equal(mesh.vertexColorsRgba8(), colors)
                && equal(mesh.triangleIndices(), indices)
                && equal(mesh.triangleMaterialIds(), materials);
    }

    private long fingerprint() {
        long hash = FNV_OFFSET;
        hash = mix(hash, positions);
        hash = mix(hash, normals);
        hash = mix(hash, uvs);
        hash = mix(hash, lightmap);
        hash = mix(hash, colors);
        hash = mix(hash, indices);
        for (long value : materials) hash = mix(hash, value);
        return hash;
    }

    private static long mix(long hash, float[] values) {
        for (float value : values) hash = mix(hash, Integer.toUnsignedLong(Float.floatToRawIntBits(value)));
        return hash;
    }

    private static long mix(long hash, int[] values) {
        for (int value : values) hash = mix(hash, Integer.toUnsignedLong(value));
        return hash;
    }

    private static long mix(long hash, long value) {
        hash = (hash ^ value) * FNV_PRIME;
        return (hash ^ (value >>> 32)) * FNV_PRIME;
    }

    private static boolean equal(FloatBuffer actual, float[] expected) {
        if (actual.remaining() != expected.length) return false;
        for (int index = 0; index < expected.length; index++) {
            if (Float.floatToRawIntBits(actual.get(index))
                    != Float.floatToRawIntBits(expected[index])) return false;
        }
        return true;
    }

    private static boolean equal(IntBuffer actual, int[] expected) {
        if (actual.remaining() != expected.length) return false;
        for (int index = 0; index < expected.length; index++) {
            if (actual.get(index) != expected[index]) return false;
        }
        return true;
    }

    private static boolean equal(LongBuffer actual, long[] expected) {
        if (actual.remaining() != expected.length) return false;
        for (int index = 0; index < expected.length; index++) {
            if (actual.get(index) != expected[index]) return false;
        }
        return true;
    }
}
