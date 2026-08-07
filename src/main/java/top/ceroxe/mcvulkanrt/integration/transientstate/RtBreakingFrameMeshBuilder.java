package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtPartCollector;
import top.ceroxe.mcvulkanrt.integration.asset.RtResolvedModel;
import top.ceroxe.mcvulkanrt.integration.asset.RtResolvedPart;
import top.ceroxe.mcvulkanrt.integration.asset.RtResolvedQuad;

/** Exact frozen-model and SheetedDecal reconstruction for one vanilla breaking overlay. */
final class RtBreakingFrameMeshBuilder implements RtPartCollector {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int BUCKETS = DIRECTIONS.length + 1;
    private int[] partIds = new int[16];
    private int partCount;
    private final Vector3f projected = new Vector3f();

    RtFramePrimitiveGeometry build(
            RtAssetResourceGeneration resources,
            int blockStateId,
            long modelSeed,
            long materialId
    ) {
        RtResolvedModel model = resources.model(blockStateId);
        if (model == null) throw new IllegalArgumentException("breaking model is unavailable");
        partCount = 0;
        model.collectParts(RandomSource.create(modelSeed), this);
        int quads = 0;
        for (int partIndex = 0; partIndex < partCount; partIndex++) {
            RtResolvedPart part = resources.part(partIds[partIndex]);
            for (int bucket = 0; bucket < BUCKETS; bucket++) {
                quads = Math.addExact(quads, part.quadCount(bucket));
            }
        }
        if (quads <= 0) throw new IllegalArgumentException("breaking model has no quads");
        int vertices = Math.multiplyExact(quads, 4);
        float[] positions = new float[Math.multiplyExact(vertices, 3)];
        float[] normals = new float[Math.multiplyExact(vertices, 3)];
        float[] uvs = new float[Math.multiplyExact(vertices, 2)];
        float[] lightmap = new float[Math.multiplyExact(vertices, 2)];
        int[] colors = new int[vertices];
        int[] indices = new int[Math.multiplyExact(quads, 6)];
        long[] materials = new long[Math.multiplyExact(quads, 2)];
        int outputQuad = 0;
        for (int partIndex = 0; partIndex < partCount; partIndex++) {
            RtResolvedPart part = resources.part(partIds[partIndex]);
            for (int bucket = 0; bucket < BUCKETS; bucket++) {
                for (int quadIndex = 0; quadIndex < part.quadCount(bucket); quadIndex++) {
                    append(part.quad(bucket, quadIndex), materialId, outputQuad++,
                            positions, normals, uvs, lightmap, colors, indices, materials);
                }
            }
        }
        return new RtFramePrimitiveGeometry(
                positions, normals, uvs, lightmap, colors, indices, materials
        );
    }

    @Override
    public void accept(int partId) {
        if (partCount == partIds.length) partIds = Arrays.copyOf(partIds, partIds.length << 1);
        partIds[partCount++] = partId;
    }

    private void append(
            RtResolvedQuad quad,
            long materialId,
            int outputQuad,
            float[] positions,
            float[] normals,
            float[] uvs,
            float[] lightmap,
            int[] colors,
            int[] indices,
            long[] materials
    ) {
        Direction direction = DIRECTIONS[quad.faceDirection()];
        for (int vertex = 0; vertex < 4; vertex++) {
            int outputVertex = outputQuad * 4 + vertex;
            int position = outputVertex * 3;
            float x = quad.position(vertex, 0);
            float y = quad.position(vertex, 1);
            float z = quad.position(vertex, 2);
            positions[position] = x;
            positions[position + 1] = y;
            positions[position + 2] = z;
            normals[position] = direction.getStepX();
            normals[position + 1] = direction.getStepY();
            normals[position + 2] = direction.getStepZ();
            projected.set(x, y, z)
                    .rotateY((float) Math.PI)
                    .rotateX(-(float) Math.PI * 0.5F)
                    .rotate(direction.getRotation());
            int uv = outputVertex * 2;
            uvs[uv] = -projected.x;
            uvs[uv + 1] = -projected.y;
            lightmap[uv] = 240.0F;
            lightmap[uv + 1] = 240.0F;
            colors[outputVertex] = -1;
        }
        int vertexBase = outputQuad * 4;
        int index = outputQuad * 6;
        indices[index] = vertexBase;
        indices[index + 1] = vertexBase + 1;
        indices[index + 2] = vertexBase + 2;
        indices[index + 3] = vertexBase + 2;
        indices[index + 4] = vertexBase + 3;
        indices[index + 5] = vertexBase;
        materials[outputQuad * 2] = materialId;
        materials[outputQuad * 2 + 1] = materialId;
    }
}
