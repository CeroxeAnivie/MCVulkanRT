package top.ceroxe.mcvulkanrt.bridge.material;

import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.FaceTexture;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog.ModelQuad;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/** Pure baked-quad geometry and UV adaptation; owns no Minecraft or renderer lifetime. */
final class VanillaQuadGeometry {
    private static final int QUAD_VERTEX_COUNT = 4;
    private static final int POSITION_COMPONENTS = 3;
    private static final int QUAD_POSITION_FLOATS = QUAD_VERTEX_COUNT * POSITION_COMPONENTS;
    private static final float SIMPLE_CUBE_POSITION_EPSILON = 1.0e-4F;
    private static final float[] UNIT_SCALE_CANDIDATES = {1.0F, 1.0F / 16.0F};
    private static final float[][] GENERATED_FACE_VERTICES = {
            {0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0},
            {1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1},
            {0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1},
            {0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0},
            {1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0},
            {0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1}
    };

    private VanillaQuadGeometry() {
    }

    static boolean isSimpleCubeModel(List<ModelQuad> quads, int[] directionalQuadCounts) {
        Objects.requireNonNull(quads, "quads");
        Objects.requireNonNull(directionalQuadCounts, "directionalQuadCounts");
        if (quads.size() != FaceDirection.values().length
                || directionalQuadCounts.length != FaceDirection.values().length) return false;
        int[] resolvedDirectionCounts = new int[FaceDirection.values().length];
        for (ModelQuad quad : quads) {
            ModelQuad checked = Objects.requireNonNull(quad, "quad");
            resolvedDirectionCounts[checked.direction().ordinal()]++;
            if (!matchesGeneratedFaceVertices(checked.direction(), checked.positions())) return false;
        }
        for (FaceDirection direction : FaceDirection.values()) {
            int index = direction.ordinal();
            if (resolvedDirectionCounts[index] != 1 || directionalQuadCounts[index] > 1) return false;
        }
        return true;
    }

    static List<ModelQuad> normalizeSimpleCubeQuads(
            List<ModelQuad> quads,
            BiFunction<ModelQuad, FaceDirection, FaceTexture> textureResolver
    ) {
        Objects.requireNonNull(quads, "quads");
        BiFunction<ModelQuad, FaceDirection, FaceTexture> resolver = Objects.requireNonNull(
                textureResolver, "textureResolver"
        );
        List<ModelQuad> normalized = new ArrayList<>(quads.size());
        for (ModelQuad quad : quads) {
            ModelQuad checked = Objects.requireNonNull(quad, "quad");
            FaceDirection direction = checked.direction();
            normalized.add(new ModelQuad(
                    GENERATED_FACE_VERTICES[direction.ordinal()],
                    direction,
                    resolver.apply(checked, direction),
                    checked.directionalCull()
            ));
        }
        return List.copyOf(normalized);
    }

    static int[] reorderFaceUvsForGeneratedVertices(
            FaceDirection direction,
            float[] quadPositions,
            int[] quadUvs
    ) {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(quadPositions, "quadPositions");
        Objects.requireNonNull(quadUvs, "quadUvs");
        if (quadPositions.length != QUAD_POSITION_FLOATS) {
            throw new IllegalArgumentException("quadPositions must contain four xyz vertices");
        }
        if (quadUvs.length != QUAD_VERTEX_COUNT) {
            throw new IllegalArgumentException("quadUvs must contain four UV values");
        }
        UvAssignment best = UvAssignment.invalid(quadUvs);
        for (float scale : UNIT_SCALE_CANDIDATES) {
            UvAssignment candidate = reorder(direction, quadPositions, quadUvs, scale);
            if (candidate.totalDistanceSquared() < best.totalDistanceSquared()) best = candidate;
        }
        return best.orderedUvs();
    }

    static float[] rawPositions(BakedQuad quad) {
        BakedQuad checked = Objects.requireNonNull(quad, "quad");
        float[] positions = new float[QUAD_POSITION_FLOATS];
        for (int vertex = 0; vertex < QUAD_VERTEX_COUNT; vertex++) {
            Vector3fc position = checked.position(vertex);
            int offset = vertex * POSITION_COMPONENTS;
            positions[offset] = position.x();
            positions[offset + 1] = position.y();
            positions[offset + 2] = position.z();
        }
        return positions;
    }

    static float[] normalizedPositions(BakedQuad quad) {
        float[] positions = rawPositions(quad);
        float scale = modelPositionScale(positions);
        for (int index = 0; index < positions.length; index++) positions[index] *= scale;
        return positions;
    }

    static Direction toMinecraftDirection(FaceDirection direction) {
        return switch (Objects.requireNonNull(direction, "direction")) {
            case NEGATIVE_X -> Direction.WEST;
            case POSITIVE_X -> Direction.EAST;
            case NEGATIVE_Y -> Direction.DOWN;
            case POSITIVE_Y -> Direction.UP;
            case NEGATIVE_Z -> Direction.NORTH;
            case POSITIVE_Z -> Direction.SOUTH;
        };
    }

    static FaceDirection directionFromQuad(BakedQuad quad) {
        BakedQuad checked = Objects.requireNonNull(quad, "quad");
        Direction direction = checked.direction();
        return direction == null
                ? directionFromPositions(normalizedPositions(checked))
                : fromMinecraftDirection(direction);
    }

    private static boolean matchesGeneratedFaceVertices(FaceDirection direction, float[] positions) {
        if (positions == null || positions.length != QUAD_POSITION_FLOATS) return false;
        float[] generated = GENERATED_FACE_VERTICES[direction.ordinal()];
        boolean[] used = new boolean[QUAD_VERTEX_COUNT];
        for (int generatedVertex = 0; generatedVertex < QUAD_VERTEX_COUNT; generatedVertex++) {
            int bestVertex = -1;
            float bestDistance = Float.POSITIVE_INFINITY;
            for (int quadVertex = 0; quadVertex < QUAD_VERTEX_COUNT; quadVertex++) {
                if (used[quadVertex]) continue;
                float distance = distanceSquared(generated, generatedVertex, positions, quadVertex, 1.0F);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    bestVertex = quadVertex;
                }
            }
            if (bestVertex < 0 || bestDistance > SIMPLE_CUBE_POSITION_EPSILON) return false;
            used[bestVertex] = true;
        }
        return true;
    }

    private static UvAssignment reorder(
            FaceDirection direction,
            float[] positions,
            int[] uvs,
            float scale
    ) {
        float[] generated = GENERATED_FACE_VERTICES[direction.ordinal()];
        int[] ordered = new int[QUAD_VERTEX_COUNT];
        boolean[] used = new boolean[QUAD_VERTEX_COUNT];
        float totalDistance = 0.0F;
        for (int generatedVertex = 0; generatedVertex < QUAD_VERTEX_COUNT; generatedVertex++) {
            int bestVertex = -1;
            float bestDistance = Float.POSITIVE_INFINITY;
            for (int quadVertex = 0; quadVertex < QUAD_VERTEX_COUNT; quadVertex++) {
                if (used[quadVertex]) continue;
                float distance = distanceSquared(generated, generatedVertex, positions, quadVertex, scale);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    bestVertex = quadVertex;
                }
            }
            if (bestVertex < 0 || !Float.isFinite(bestDistance)) return UvAssignment.invalid(uvs);
            used[bestVertex] = true;
            ordered[generatedVertex] = uvs[bestVertex];
            totalDistance += bestDistance;
        }
        return new UvAssignment(ordered, totalDistance);
    }

    private static float distanceSquared(
            float[] generated,
            int generatedVertex,
            float[] positions,
            int quadVertex,
            float scale
    ) {
        int generatedOffset = generatedVertex * POSITION_COMPONENTS;
        int quadOffset = quadVertex * POSITION_COMPONENTS;
        float dx = generated[generatedOffset] - positions[quadOffset] * scale;
        float dy = generated[generatedOffset + 1] - positions[quadOffset + 1] * scale;
        float dz = generated[generatedOffset + 2] - positions[quadOffset + 2] * scale;
        return dx * dx + dy * dy + dz * dz;
    }

    private static float modelPositionScale(float[] positions) {
        float maxAbs = 0.0F;
        for (float position : positions) {
            if (!Float.isFinite(position)) return 1.0F;
            maxAbs = Math.max(maxAbs, Math.abs(position));
        }
        return maxAbs > 2.0F ? 1.0F / 16.0F : 1.0F;
    }

    private static FaceDirection fromMinecraftDirection(Direction direction) {
        return switch (direction) {
            case WEST -> FaceDirection.NEGATIVE_X;
            case EAST -> FaceDirection.POSITIVE_X;
            case DOWN -> FaceDirection.NEGATIVE_Y;
            case UP -> FaceDirection.POSITIVE_Y;
            case NORTH -> FaceDirection.NEGATIVE_Z;
            case SOUTH -> FaceDirection.POSITIVE_Z;
        };
    }

    private static FaceDirection directionFromPositions(float[] positions) {
        float ax = positions[3] - positions[0];
        float ay = positions[4] - positions[1];
        float az = positions[5] - positions[2];
        float bx = positions[6] - positions[0];
        float by = positions[7] - positions[1];
        float bz = positions[8] - positions[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float absX = Math.abs(nx);
        float absY = Math.abs(ny);
        float absZ = Math.abs(nz);
        if (absX >= absY && absX >= absZ) {
            return nx < 0 ? FaceDirection.NEGATIVE_X : FaceDirection.POSITIVE_X;
        }
        if (absY >= absZ) return ny < 0 ? FaceDirection.NEGATIVE_Y : FaceDirection.POSITIVE_Y;
        return nz < 0 ? FaceDirection.NEGATIVE_Z : FaceDirection.POSITIVE_Z;
    }

    private record UvAssignment(int[] orderedUvs, float totalDistanceSquared) {
        private UvAssignment {
            orderedUvs = orderedUvs.clone();
            if (orderedUvs.length != QUAD_VERTEX_COUNT || Float.isNaN(totalDistanceSquared)) {
                throw new IllegalArgumentException("invalid UV assignment");
            }
        }

        @Override
        public int[] orderedUvs() { return orderedUvs.clone(); }

        private static UvAssignment invalid(int[] fallback) {
            return new UvAssignment(fallback, Float.POSITIVE_INFINITY);
        }
    }
}
