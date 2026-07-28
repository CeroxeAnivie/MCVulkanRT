package top.ceroxe.mcvulkanrt.integration.actor;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.EnumSet;

/** CPU oracle: compiled local geometry plus captured pose must equal vanilla Cube.compile output. */
final class RtActorModelCubeOracle {
    private static final float EPSILON = 1.0e-5f;

    private RtActorModelCubeOracle() {
    }

    static void assertParity() {
        ModelPart.Cube cube = new ModelPart.Cube(
                3, 5, -4.0f, 2.0f, 7.0f,
                13.0f, 9.0f, 11.0f,
                0.25f, 0.5f, 0.75f,
                true, 64.0f, 32.0f, EnumSet.allOf(Direction.class)
        );
        RtActorModelAssetDefinition asset = RtActorModelCubeCompiler.compile(cube, 11L, 0);
        PoseStack poseStack = new PoseStack();
        poseStack.translate(3.25f, -2.5f, 7.75f);
        poseStack.mulPose(new Quaternionf().rotationZYX(0.21f, -0.37f, 0.13f));
        poseStack.scale(1.25f, 0.75f, 1.5f);
        PoseStack.Pose pose = poseStack.last();
        CollectingConsumer vanilla = new CollectingConsumer(asset.positions().length / 3);
        cube.compile(pose, vanilla, 0x00A000B0, 0, -1);

        float[] positions = asset.positions();
        float[] uvs = asset.uvs();
        float[] normals = asset.normals();
        check(vanilla.vertexCount == positions.length / 3, "vertex cardinality");
        Vector3f scratch = new Vector3f();
        for (int vertex = 0; vertex < vanilla.vertexCount; vertex++) {
            int p = vertex * 3;
            pose.pose().transformPosition(
                    positions[p], positions[p + 1], positions[p + 2], scratch
            );
            near(vanilla.positions[p], scratch.x(), "position.x");
            near(vanilla.positions[p + 1], scratch.y(), "position.y");
            near(vanilla.positions[p + 2], scratch.z(), "position.z");
            int uv = vertex * 2;
            near(vanilla.uvs[uv], uvs[uv], "uv.u");
            near(vanilla.uvs[uv + 1], uvs[uv + 1], "uv.v");
            pose.transformNormal(normals[p], normals[p + 1], normals[p + 2], scratch);
            near(vanilla.normals[p], scratch.x(), "normal.x");
            near(vanilla.normals[p + 1], scratch.y(), "normal.y");
            near(vanilla.normals[p + 2], scratch.z(), "normal.z");
        }

        int[] indices = asset.indices();
        check(indices.length == cube.polygons.length * 6, "index cardinality");
        for (int face = 0; face < cube.polygons.length; face++) {
            int vertex = face * 4;
            int index = face * 6;
            check(indices[index] == vertex && indices[index + 1] == vertex + 1
                            && indices[index + 2] == vertex + 2
                            && indices[index + 3] == vertex
                            && indices[index + 4] == vertex + 2
                            && indices[index + 5] == vertex + 3,
                    "triangle winding");
        }
    }

    private static void near(float actual, float expected, String field) {
        if (Math.abs(actual - expected) > EPSILON) {
            throw new AssertionError(field + " diverged: " + actual + " != " + expected);
        }
    }

    private static void check(boolean condition, String field) {
        if (!condition) throw new AssertionError("model cube oracle failed: " + field);
    }

    private static final class CollectingConsumer implements VertexConsumer {
        final float[] positions;
        final float[] uvs;
        final float[] normals;
        int vertexCount;

        CollectingConsumer(int capacity) {
            positions = new float[capacity * 3];
            uvs = new float[capacity * 2];
            normals = new float[capacity * 3];
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            int offset = vertexCount * 3;
            positions[offset] = x;
            positions[offset + 1] = y;
            positions[offset + 2] = z;
            vertexCount++;
            return this;
        }

        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setColor(int color) { return this; }

        @Override public VertexConsumer setUv(float u, float v) {
            int offset = (vertexCount - 1) * 2;
            uvs[offset] = u;
            uvs[offset + 1] = v;
            return this;
        }

        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }

        @Override public VertexConsumer setNormal(float x, float y, float z) {
            int offset = (vertexCount - 1) * 3;
            normals[offset] = x;
            normals[offset + 1] = y;
            normals[offset + 2] = z;
            return this;
        }

        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
