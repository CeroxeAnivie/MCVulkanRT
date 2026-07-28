package top.ceroxe.mcvulkanrt.integration.actor;

import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3fc;

/** Exact local-space compiler for the immutable portion of a vanilla ModelPart.Cube. */
final class RtActorModelCubeCompiler {
    private RtActorModelCubeCompiler() {
    }

    static RtActorModelAssetDefinition compile(
            ModelPart.Cube cube,
            long resourceGeneration,
            int assetId
    ) {
        if (cube == null) throw new IllegalArgumentException("cube must be present");
        ModelPart.Polygon[] polygons = cube.polygons;
        if (polygons.length == 0) throw new IllegalArgumentException("cube has no polygons");
        int vertexCount = Math.multiplyExact(polygons.length, 4);
        float[] positions = new float[Math.multiplyExact(vertexCount, 3)];
        float[] uvs = new float[Math.multiplyExact(vertexCount, 2)];
        float[] normals = new float[Math.multiplyExact(vertexCount, 3)];
        int[] indices = new int[Math.multiplyExact(polygons.length, 6)];
        int vertexCursor = 0;
        int indexCursor = 0;
        for (ModelPart.Polygon polygon : polygons) {
            ModelPart.Vertex[] vertices = polygon.vertices();
            if (vertices.length != 4) {
                throw new IllegalArgumentException("model cube polygon is not a quad");
            }
            Vector3fc normal = polygon.normal();
            int base = vertexCursor;
            for (ModelPart.Vertex vertex : vertices) {
                int position = vertexCursor * 3;
                positions[position] = vertex.worldX();
                positions[position + 1] = vertex.worldY();
                positions[position + 2] = vertex.worldZ();
                int uv = vertexCursor * 2;
                uvs[uv] = vertex.u();
                uvs[uv + 1] = vertex.v();
                normals[position] = normal.x();
                normals[position + 1] = normal.y();
                normals[position + 2] = normal.z();
                vertexCursor++;
            }
            // Vanilla emits each face as a four-vertex strip. These two triangles preserve the
            // exact vertex order/winding without sharing normals across hard cube edges.
            indices[indexCursor++] = base;
            indices[indexCursor++] = base + 1;
            indices[indexCursor++] = base + 2;
            indices[indexCursor++] = base;
            indices[indexCursor++] = base + 2;
            indices[indexCursor++] = base + 3;
        }
        return new RtActorModelAssetDefinition(
                resourceGeneration, assetId, positions, uvs, normals, indices
        );
    }
}
