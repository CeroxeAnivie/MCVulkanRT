package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import java.util.List;
import net.minecraft.client.model.geom.ModelPart;

/** Local cube geometry belongs to its baked MC ModelPart; poses never enter this cache. */
public final class RigidModelMesh {
    private final float[] positions, uv, normals;
    private final int[] indices;
    private int color;
    private FeatureVertices vertices;
    public RigidModelMesh(List<ModelPart.Cube> cubes) {
        int count = 0;
        for (var cube : cubes) for (var polygon : cube.polygons) count += polygon.vertices().length;
        positions = new float[count*3]; uv = new float[count*2]; normals = new float[count*3];
        indices = new int[count/4*6];
        int v = 0;
        for (var cube : cubes) for (var polygon : cube.polygons) {
            if (polygon.vertices().length != 4) throw new IllegalArgumentException("Non-quad model cube");
            for (var vertex : polygon.vertices()) {
                positions[v*3] = vertex.worldX(); positions[v*3+1] = vertex.worldY(); positions[v*3+2] = vertex.worldZ();
                uv[v*2] = vertex.u(); uv[v*2+1] = vertex.v();
                normals[v*3] = polygon.normal().x(); normals[v*3+1] = polygon.normal().y(); normals[v*3+2] = polygon.normal().z();
                v++;
            }
        }
        int[] winding = {0,1,2,2,3,0};
        for (int i=0;i<indices.length;i++) indices[i] = i/6*4 + winding[i%6];
    }
    public FeatureVertices vertices(int argb) {
        if (vertices == null || color != argb) {
            int[] colors = new int[positions.length/3];
            Arrays.fill(colors, (argb & 0xff00ff00) | ((argb >>> 16) & 255) | ((argb & 255) << 16));
            vertices = new FeatureVertices(positions, uv, new float[0], normals, colors, indices);
            color = argb;
        }
        return vertices;
    }
}
