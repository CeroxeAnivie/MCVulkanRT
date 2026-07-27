package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact-sized second pass. No growable collection or per-quad allocation exists here. */
final class RtSectionMeshEmitter implements RtSectionQuadVisitor {
    private static final long RAW_BYTES_PER_QUAD =
            12L * Float.BYTES + 12L * Float.BYTES + 8L * Float.BYTES
                    + 8L * Float.BYTES + 4L * Integer.BYTES
                    + 6L * Integer.BYTES + 2L * Long.BYTES;
    private final RtSectionSnapshot snapshot;
    private final float[] positions;
    private final float[] normals;
    private final float[] textureCoordinates;
    private final float[] lightmapCoordinates;
    private final int[] colors;
    private final int[] indices;
    private final long[] materialIds;
    private int quadCursor;

    RtSectionMeshEmitter(RtSectionSnapshot snapshot, int quadCount) {
        if (quadCount <= 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        this.snapshot = snapshot;
        int vertices = Math.multiplyExact(quadCount, 4);
        positions = new float[Math.multiplyExact(vertices, 3)];
        normals = new float[Math.multiplyExact(vertices, 3)];
        textureCoordinates = new float[Math.multiplyExact(vertices, 2)];
        lightmapCoordinates = new float[Math.multiplyExact(vertices, 2)];
        colors = new int[vertices];
        indices = new int[Math.multiplyExact(quadCount, 6)];
        materialIds = new long[Math.multiplyExact(quadCount, 2)];
    }

    static long reservationBytes(int quadCount) {
        if (quadCount < 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        // Raw arrays, builder-owned copies and final immutable asset copies can coexist in build().
        return Math.addExact(4096L, Math.multiplyExact(Math.multiplyExact(
                RAW_BYTES_PER_QUAD, quadCount), 3L));
    }

    @Override
    public void visit(
            RtResolvedQuad quad,
            int blockX,
            int blockY,
            int blockZ,
            int lightX,
            int lightY,
            int lightZ
    ) {
        int vertexBase = quadCursor * 4;
        Direction direction = Direction.values()[quad.faceDirection()];
        int packedLight = snapshot.packedLight(lightX, lightY, lightZ);
        float blockLight = packedLight & 0xffff;
        float skyLight = packedLight >>> 16 & 0xffff;
        int color = quad.tintIndex() < 0
                ? 0xffff_ffff
                : snapshot.modelTintRgb(blockX, blockY, blockZ, quad.tintIndex()) << 8 | 0xff;
        for (int vertex = 0; vertex < 4; vertex++) {
            int outputVertex = vertexBase + vertex;
            int positionBase = outputVertex * 3;
            positions[positionBase] = blockX + quad.position(vertex, 0);
            positions[positionBase + 1] = blockY + quad.position(vertex, 1);
            positions[positionBase + 2] = blockZ + quad.position(vertex, 2);
            normals[positionBase] = direction.getStepX();
            normals[positionBase + 1] = direction.getStepY();
            normals[positionBase + 2] = direction.getStepZ();
            int attributeBase = outputVertex * 2;
            textureCoordinates[attributeBase] = quad.textureCoordinate(vertex, 0);
            textureCoordinates[attributeBase + 1] = quad.textureCoordinate(vertex, 1);
            lightmapCoordinates[attributeBase] = blockLight;
            lightmapCoordinates[attributeBase + 1] = skyLight;
            colors[outputVertex] = color;
        }
        emitWinding(quad, vertexBase, quadCursor * 6, direction);
        materialIds[quadCursor * 2] = quad.materialId();
        materialIds[quadCursor * 2 + 1] = quad.materialId();
        quadCursor++;
    }

    MeshAsset build(long meshId, int expectedQuadCount) {
        if (quadCursor != expectedQuadCount) {
            throw new IllegalStateException("preflight and emission quad counts diverged");
        }
        return MeshAsset.builder(meshId, positions, indices, materialIds)
                .normals(normals)
                .textureCoordinates(textureCoordinates)
                .lightmapCoordinates(lightmapCoordinates)
                .vertexColorsRgba8(colors)
                .build();
    }

    private void emitWinding(
            RtResolvedQuad quad,
            int vertexBase,
            int indexBase,
            Direction direction
    ) {
        float ax = quad.position(1, 0) - quad.position(0, 0);
        float ay = quad.position(1, 1) - quad.position(0, 1);
        float az = quad.position(1, 2) - quad.position(0, 2);
        float bx = quad.position(2, 0) - quad.position(0, 0);
        float by = quad.position(2, 1) - quad.position(0, 1);
        float bz = quad.position(2, 2) - quad.position(0, 2);
        float crossX = ay * bz - az * by;
        float crossY = az * bx - ax * bz;
        float crossZ = ax * by - ay * bx;
        float facing = crossX * direction.getStepX()
                + crossY * direction.getStepY() + crossZ * direction.getStepZ();
        if (!Float.isFinite(facing) || Math.abs(facing) <= 1.0E-8F) {
            throw new IllegalArgumentException("baked quad is degenerate or has invalid winding");
        }
        if (facing > 0.0F) {
            setTriangles(indexBase, vertexBase, 0, 1, 2, 0, 2, 3);
        } else {
            setTriangles(indexBase, vertexBase, 0, 2, 1, 0, 3, 2);
        }
    }

    private void setTriangles(
            int indexBase,
            int vertexBase,
            int a,
            int b,
            int c,
            int d,
            int e,
            int f
    ) {
        indices[indexBase] = vertexBase + a;
        indices[indexBase + 1] = vertexBase + b;
        indices[indexBase + 2] = vertexBase + c;
        indices[indexBase + 3] = vertexBase + d;
        indices[indexBase + 4] = vertexBase + e;
        indices[indexBase + 5] = vertexBase + f;
    }
}
