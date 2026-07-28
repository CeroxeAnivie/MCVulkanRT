package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

/** Detached primitive port of Minecraft 26.2 BlockModelLighter. */
final class RtBlockQuadLighter {
    private static final Direction[] DIRECTIONS = Direction.values();
    private final int[] cornerLight = new int[4];
    private final float[] cornerShade = new float[4];

    void prepareFlat(
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            BlockState state,
            RtResolvedQuad quad,
            int x,
            int y,
            int z,
            Direction culledDirection,
            RtQuadShading output
    ) {
        Direction face = DIRECTIONS[quad.faceDirection()];
        int lightX = x;
        int lightY = y;
        int lightZ = z;
        if (culledDirection != null || faceCubic(snapshot, state, quad, x, y, z, face)) {
            Direction lightDirection = culledDirection == null ? face : culledDirection;
            lightX += lightDirection.getStepX();
            lightY += lightDirection.getStepY();
            lightZ += lightDirection.getStepZ();
        }
        int light = LightCoordsUtil.lightCoordsWithEmission(
                snapshot.packedLight(lightX, lightY, lightZ), quad.lightEmission()
        );
        float shade = quad.shade()
                ? snapshot.cardinalLighting(face)
                : snapshot.cardinalLighting(Direction.UP);
        output.uniform(light, ARGB.gray(shade));
    }

    void prepareAmbient(
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            BlockState state,
            RtResolvedQuad quad,
            int x,
            int y,
            int z,
            RtQuadShading output
    ) {
        Direction face = DIRECTIONS[quad.faceDirection()];
        boolean cubic = faceCubic(snapshot, state, quad, x, y, z, face);
        int baseX = x + (cubic ? face.getStepX() : 0);
        int baseY = y + (cubic ? face.getStepY() : 0);
        int baseZ = z + (cubic ? face.getStepZ() : 0);

        Direction negativeU;
        Direction positiveU;
        Direction negativeV;
        Direction positiveV;
        switch (face.getAxis()) {
            case Y -> {
                negativeU = Direction.WEST;
                positiveU = Direction.EAST;
                negativeV = Direction.NORTH;
                positiveV = Direction.SOUTH;
            }
            case Z -> {
                negativeU = Direction.WEST;
                positiveU = Direction.EAST;
                negativeV = Direction.DOWN;
                positiveV = Direction.UP;
            }
            case X -> {
                negativeU = Direction.NORTH;
                positiveU = Direction.SOUTH;
                negativeV = Direction.DOWN;
                positiveV = Direction.UP;
            }
            default -> throw new AssertionError(face);
        }

        int centerLight = snapshot.packedLight(x, y, z);
        int nextX = x + face.getStepX();
        int nextY = y + face.getStepY();
        int nextZ = z + face.getStepZ();
        BlockState next = resources.rawBlockState(snapshot.blockStateId(nextX, nextY, nextZ));
        if (next == null) throw new IllegalStateException("AO neighbor state is absent");
        if (cubic || !next.isSolidRender()) centerLight = snapshot.packedLight(nextX, nextY, nextZ);
        float centerShade = snapshot.shadeBrightness(
                cubic ? baseX : x, cubic ? baseY : y, cubic ? baseZ : z
        );

        sampleCorner(snapshot, baseX, baseY, baseZ, face, negativeU, negativeV,
                centerLight, centerShade, 0);
        sampleCorner(snapshot, baseX, baseY, baseZ, face, positiveU, negativeV,
                centerLight, centerShade, 1);
        sampleCorner(snapshot, baseX, baseY, baseZ, face, positiveU, positiveV,
                centerLight, centerShade, 2);
        sampleCorner(snapshot, baseX, baseY, baseZ, face, negativeU, positiveV,
                centerLight, centerShade, 3);

        float cardinal = quad.shade()
                ? snapshot.cardinalLighting(face)
                : snapshot.cardinalLighting(Direction.UP);
        for (int vertex = 0; vertex < 4; vertex++) {
            float u;
            float v;
            switch (face.getAxis()) {
                case Y -> {
                    u = quad.position(vertex, 0);
                    v = quad.position(vertex, 2);
                }
                case Z -> {
                    u = quad.position(vertex, 0);
                    v = quad.position(vertex, 1);
                }
                case X -> {
                    u = quad.position(vertex, 2);
                    v = quad.position(vertex, 1);
                }
                default -> throw new AssertionError(face);
            }
            u = Math.clamp(u, 0.0f, 1.0f);
            v = Math.clamp(v, 0.0f, 1.0f);
            float w0 = (1.0f - u) * (1.0f - v);
            float w1 = u * (1.0f - v);
            float w2 = u * v;
            float w3 = (1.0f - u) * v;
            float ambient = Math.clamp(
                    cornerShade[0] * w0 + cornerShade[1] * w1
                            + cornerShade[2] * w2 + cornerShade[3] * w3,
                    0.0f, 1.0f
            );
            // Vanilla quantizes ambient brightness before cardinal face shading. Keeping the
            // two 8-bit stages separate avoids the systematic +1 drift from a fused float path.
            output.colorArgb[vertex] = ARGB.scaleRGB(ARGB.gray(ambient), cardinal);
            output.packedLight[vertex] = LightCoordsUtil.lightCoordsWithEmission(
                    LightCoordsUtil.smoothWeightedBlend(
                            cornerLight[0], cornerLight[1], cornerLight[2], cornerLight[3],
                            w0, w1, w2, w3
                    ),
                    quad.lightEmission()
            );
        }
    }

    private void sampleCorner(
            RtSectionSnapshot snapshot,
            int baseX,
            int baseY,
            int baseZ,
            Direction face,
            Direction first,
            Direction second,
            int centerLight,
            float centerShade,
            int outputIndex
    ) {
        int firstX = baseX + first.getStepX();
        int firstY = baseY + first.getStepY();
        int firstZ = baseZ + first.getStepZ();
        int secondX = baseX + second.getStepX();
        int secondY = baseY + second.getStepY();
        int secondZ = baseZ + second.getStepZ();
        int firstLight = snapshot.packedLight(firstX, firstY, firstZ);
        int secondLight = snapshot.packedLight(secondX, secondY, secondZ);
        float firstShade = snapshot.shadeBrightness(firstX, firstY, firstZ);
        float secondShade = snapshot.shadeBrightness(secondX, secondY, secondZ);

        boolean firstOpen = snapshot.aoTranslucent(
                firstX + face.getStepX(), firstY + face.getStepY(), firstZ + face.getStepZ()
        );
        boolean secondOpen = snapshot.aoTranslucent(
                secondX + face.getStepX(), secondY + face.getStepY(), secondZ + face.getStepZ()
        );
        int diagonalLight;
        float diagonalShade;
        if (firstOpen || secondOpen) {
            int diagonalX = baseX + first.getStepX() + second.getStepX();
            int diagonalY = baseY + first.getStepY() + second.getStepY();
            int diagonalZ = baseZ + first.getStepZ() + second.getStepZ();
            diagonalLight = snapshot.packedLight(diagonalX, diagonalY, diagonalZ);
            diagonalShade = snapshot.shadeBrightness(diagonalX, diagonalY, diagonalZ);
        } else {
            diagonalLight = firstLight;
            diagonalShade = firstShade;
        }
        cornerLight[outputIndex] = LightCoordsUtil.smoothBlend(
                firstLight, secondLight, diagonalLight, centerLight
        );
        cornerShade[outputIndex] =
                (firstShade + secondShade + diagonalShade + centerShade) * 0.25f;
    }

    private static boolean faceCubic(
            RtSectionSnapshot snapshot,
            BlockState state,
            RtResolvedQuad quad,
            int x,
            int y,
            int z,
            Direction face
    ) {
        int axis = switch (face.getAxis()) {
            case X -> 0;
            case Y -> 1;
            case Z -> 2;
        };
        float minimum = Float.POSITIVE_INFINITY;
        float maximum = Float.NEGATIVE_INFINITY;
        for (int vertex = 0; vertex < 4; vertex++) {
            float value = quad.position(vertex, axis);
            minimum = Math.min(minimum, value);
            maximum = Math.max(maximum, value);
        }
        if (minimum != maximum) return false;
        boolean reachesBoundary = face.getAxisDirection() == Direction.AxisDirection.NEGATIVE
                ? minimum < 1.0E-4f
                : maximum > 0.9999f;
        return reachesBoundary || snapshot.collisionShapeFullBlock(x, y, z);
    }
}
