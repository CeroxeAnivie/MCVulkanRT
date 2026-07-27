package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Arrays;

/** Minimal detached cube catalog used by host-only G7 fault and performance tests. */
public final class RtAssetTestResources {
    private RtAssetTestResources() {
    }

    public static RtAssetResourceGeneration cube(long generation, boolean ambientOcclusion, boolean animated) {
        return cube(generation, ambientOcclusion, animated, false);
    }

    public static RtAssetResourceGeneration cubeWithInvisibleAirFallback(
            long generation,
            boolean ambientOcclusion,
            boolean animated
    ) {
        return cube(generation, ambientOcclusion, animated, true);
    }

    private static RtAssetResourceGeneration cube(
            long generation,
            boolean ambientOcclusion,
            boolean animated,
            boolean airUsesCubeFallback
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();
        int airId = Block.getId(air);
        int stoneId = Block.getId(stone);
        int length = Math.max(airId, stoneId) + 1;
        RtResolvedModel empty = new RtResolvedMultipartModel(new RtResolvedModel[0]);
        RtResolvedModel cube = new RtResolvedSingleModel(0);
        RtResolvedModel[] models = new RtResolvedModel[length];
        BlockState[] states = new BlockState[length];
        int[][] tints = new int[length][];
        Arrays.fill(models, empty);
        Arrays.fill(states, air);
        for (int index = 0; index < tints.length; index++) tints[index] = new int[0];
        models[stoneId] = cube;
        states[stoneId] = stone;
        if (airUsesCubeFallback) models[airId] = cube;

        TextureAsset texture = TextureAsset.color(1L, 1, 1, new byte[]{-1, -1, -1, -1});
        MaterialAsset material = MaterialAsset.builder(2L).baseColorTexture(texture).build();
        RtResolvedQuad[][] buckets = new RtResolvedQuad[RtResolvedPart.UNCULLED_BUCKET + 1][];
        for (Direction direction : Direction.values()) {
            buckets[direction.ordinal()] = new RtResolvedQuad[]{quad(direction, material.id(), animated)};
        }
        buckets[RtResolvedPart.UNCULLED_BUCKET] = new RtResolvedQuad[0];
        return new RtAssetResourceGeneration(
                generation, models, states,
                new RtResolvedPart[]{new RtResolvedPart(buckets, ambientOcclusion)},
                tints, new TextureAsset[]{texture}, new MaterialAsset[]{material},
                4L, 1L
        );
    }

    private static RtResolvedQuad quad(Direction direction, long materialId, boolean animated) {
        float[] positions = switch (direction) {
            case DOWN -> face(0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1);
            case UP -> face(0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0);
            case NORTH -> face(0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0);
            case SOUTH -> face(0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1);
            case WEST -> face(0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0);
            case EAST -> face(1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1);
        };
        return new RtResolvedQuad(
                positions,
                new float[]{0, 0, 1, 0, 1, 1, 0, 1},
                materialId, -1, direction.ordinal(), true, 0, animated
        );
    }

    private static float[] face(float... values) {
        return values;
    }
}
