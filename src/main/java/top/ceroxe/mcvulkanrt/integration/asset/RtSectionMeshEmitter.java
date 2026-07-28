package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.rt.renderer.api.MeshAsset;

/** Exact-sized second pass. No growable collection or per-quad allocation exists here. */
final class RtSectionMeshEmitter implements RtSectionQuadVisitor {
    private static final Direction[] DIRECTIONS = Direction.values();
    private final RtSectionSnapshot snapshot;
    private RtDirectMeshStorage storage;
    private int quadCursor;

    RtSectionMeshEmitter(RtSectionSnapshot snapshot, int quadCount) {
        if (quadCount <= 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        this.snapshot = snapshot;
        storage = new RtDirectMeshStorage(quadCount);
    }

    static long reservationBytes(int quadCount) {
        if (quadCount < 0 || quadCount > RtSectionQuadWalker.MAX_QUADS) {
            throw new IllegalArgumentException("quadCount is outside the admitted range");
        }
        // One exact direct payload survives acceptance; fixed bytes cover the asset, views and
        // result metadata that coexist with it while downstream owns the result lease.
        return Math.addExact(4096L, RtDirectMeshStorage.retainedBytes(quadCount));
    }

    @Override
    public void visit(
            RtResolvedQuad quad,
            int blockX,
            int blockY,
            int blockZ,
            RtQuadShading shading
    ) {
        int vertexBase = quadCursor * 4;
        Direction direction = DIRECTIONS[quad.faceDirection()];
        int tint = quad.tintIndex() < 0
                ? 0xffffff : snapshot.modelTintRgb(blockX, blockY, blockZ, quad.tintIndex());
        for (int vertex = 0; vertex < 4; vertex++) {
            int outputVertex = vertexBase + vertex;
            int positionBase = outputVertex * 3;
            storage.position(positionBase, blockX + quad.position(vertex, 0));
            storage.position(positionBase + 1, blockY + quad.position(vertex, 1));
            storage.position(positionBase + 2, blockZ + quad.position(vertex, 2));
            storage.normal(positionBase, direction.getStepX());
            storage.normal(positionBase + 1, direction.getStepY());
            storage.normal(positionBase + 2, direction.getStepZ());
            int attributeBase = outputVertex * 2;
            storage.textureCoordinate(attributeBase, quad.textureCoordinate(vertex, 0));
            storage.textureCoordinate(attributeBase + 1, quad.textureCoordinate(vertex, 1));
            int packedLight = shading.packedLight[vertex];
            float blockLight = packedLight & 0xffff;
            float skyLight = packedLight >>> 16 & 0xffff;
            storage.lightmapCoordinate(attributeBase, blockLight);
            storage.lightmapCoordinate(attributeBase + 1, skyLight);
            int color = quad.tintIndex() < 0
                    ? shading.colorArgb[vertex]
                    : ARGB.multiply(shading.colorArgb[vertex], 0xff00_0000 | tint);
            storage.color(outputVertex, argbToRgba(color));
        }
        emitWinding(quad, vertexBase, quadCursor * 6, direction);
        storage.materialId(quadCursor * 2, quad.materialId());
        storage.materialId(quadCursor * 2 + 1, quad.materialId());
        quadCursor++;
    }

    @Override
    public void visitFluid(RtFluidQuad quad) {
        int vertexBase = quadCursor * 4;
        float blockLight = quad.packedLight & 0xffff;
        float skyLight = quad.packedLight >>> 16 & 0xffff;
        int color = quad.tintRgb << 8 | 0xff;
        for (int vertex = 0; vertex < 4; vertex++) {
            int outputVertex = vertexBase + vertex;
            int positionBase = outputVertex * 3;
            int sourcePosition = vertex * 3;
            storage.position(positionBase, quad.positions[sourcePosition]);
            storage.position(positionBase + 1, quad.positions[sourcePosition + 1]);
            storage.position(positionBase + 2, quad.positions[sourcePosition + 2]);
            storage.normal(positionBase, quad.direction.getStepX());
            storage.normal(positionBase + 1, quad.direction.getStepY());
            storage.normal(positionBase + 2, quad.direction.getStepZ());
            int attributeBase = outputVertex * 2;
            storage.textureCoordinate(attributeBase, quad.uvs[vertex * 2]);
            storage.textureCoordinate(attributeBase + 1, quad.uvs[vertex * 2 + 1]);
            storage.lightmapCoordinate(attributeBase, blockLight);
            storage.lightmapCoordinate(attributeBase + 1, skyLight);
            storage.color(outputVertex, color);
        }
        emitWinding(quad.positions, vertexBase, quadCursor * 6, quad.direction);
        storage.materialId(quadCursor * 2, quad.materialId);
        storage.materialId(quadCursor * 2 + 1, quad.materialId);
        quadCursor++;
    }

    MeshAsset build(long meshId, int expectedQuadCount) {
        if (quadCursor != expectedQuadCount) {
            throw new IllegalStateException("preflight and emission quad counts diverged");
        }
        RtDirectMeshStorage completed = storage;
        storage = null;
        return completed.seal(meshId);
    }

    private void emitWinding(
            RtResolvedQuad quad,
            int vertexBase,
            int indexBase,
            Direction direction
    ) {
        emitWindingFromEdges(
                quad.position(1, 0) - quad.position(0, 0),
                quad.position(1, 1) - quad.position(0, 1),
                quad.position(1, 2) - quad.position(0, 2),
                quad.position(2, 0) - quad.position(0, 0),
                quad.position(2, 1) - quad.position(0, 1),
                quad.position(2, 2) - quad.position(0, 2),
                vertexBase, indexBase, direction
        );
    }

    private void emitWinding(
            float[] source,
            int vertexBase,
            int indexBase,
            Direction direction
    ) {
        emitWindingFromEdges(
                source[3] - source[0], source[4] - source[1], source[5] - source[2],
                source[6] - source[0], source[7] - source[1], source[8] - source[2],
                vertexBase, indexBase, direction
        );
    }

    private void emitWindingFromEdges(
            float ax, float ay, float az,
            float bx, float by, float bz,
            int vertexBase, int indexBase, Direction direction
    ) {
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
        storage.index(indexBase, vertexBase + a);
        storage.index(indexBase + 1, vertexBase + b);
        storage.index(indexBase + 2, vertexBase + c);
        storage.index(indexBase + 3, vertexBase + d);
        storage.index(indexBase + 4, vertexBase + e);
        storage.index(indexBase + 5, vertexBase + f);
    }

    private static int argbToRgba(int argb) {
        return argb << 8 | argb >>> 24;
    }
}
