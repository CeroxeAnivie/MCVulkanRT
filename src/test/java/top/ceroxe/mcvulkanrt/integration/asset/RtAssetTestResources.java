package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Arrays;

/** Minimal detached cube catalog used by host-only G7 fault and performance tests. */
public final class RtAssetTestResources {
    private RtAssetTestResources() {
    }

    public static RtAssetResourceGeneration cube(long generation, boolean ambientOcclusion, boolean animated) {
        return cube(generation, ambientOcclusion, animated, false,
                Blocks.STONE.defaultBlockState(), -1, null);
    }

    /** Adds one exact cross-domain texture key without bypassing generation validation. */
    public static RtAssetResourceGeneration cubeWithTextureLogicalKey(
            long generation,
            String logicalKey
    ) {
        if (logicalKey == null || logicalKey.isEmpty()) {
            throw new IllegalArgumentException("logicalKey");
        }
        return cubeWithTextureLogicalKeys(generation, logicalKey);
    }

    public static RtAssetResourceGeneration cubeWithTextureLogicalKeys(
            long generation,
            String... logicalKeys
    ) {
        if (logicalKeys == null || logicalKeys.length == 0) {
            throw new IllegalArgumentException("logicalKeys");
        }
        for (String key : logicalKeys) {
            if (key == null || key.isEmpty()) throw new IllegalArgumentException("logicalKeys");
        }
        return cube(generation, false, false, false,
                Blocks.STONE.defaultBlockState(), -1, logicalKeys.clone());
    }

    /** Installs one detached candidate through the same two-phase catalog boundary as a reload. */
    public static void activateForTest(RtAssetResourceGeneration resources) {
        long token = RtAssetResourceCatalog.beginReload();
        RtAssetResourceCatalog.stagePrepared(token, resources);
        RtAssetResourceCatalog.ReloadCommit commit = RtAssetResourceCatalog.sealReload();
        if (commit == null || !RtAssetResourceCatalog.activatePrepared(
                commit.reloadToken(), commit.resourceGeneration())) {
            throw new AssertionError("test resource generation did not activate atomically");
        }
    }

    public static RtAssetResourceGeneration emissiveCube(long generation, boolean ambientOcclusion) {
        return cube(generation, ambientOcclusion, false, false,
                Blocks.GLOWSTONE.defaultBlockState(), -1, null);
    }

    public static RtAssetResourceGeneration tintedCube(long generation, boolean ambientOcclusion) {
        return cube(generation, ambientOcclusion, false, false,
                Blocks.STONE.defaultBlockState(), 0, null);
    }

    public static RtAssetResourceGeneration cubeWithInvisibleAirFallback(
            long generation,
            boolean ambientOcclusion,
            boolean animated
    ) {
        return cube(generation, ambientOcclusion, animated, true,
                Blocks.STONE.defaultBlockState(), -1, null);
    }

    public static RtAssetResourceGeneration fluid(
            long generation,
            boolean animated,
            boolean overlay
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
        int airId = Block.getId(air);
        int leavesId = Block.getId(leaves);
        int length = Math.max(airId, leavesId) + 1;
        RtResolvedModel empty = new RtResolvedMultipartModel(new RtResolvedModel[0]);
        RtResolvedModel[] models = new RtResolvedModel[length];
        BlockState[] states = new BlockState[length];
        int[][] tints = new int[length][];
        Arrays.fill(models, empty);
        Arrays.fill(states, air);
        for (int index = 0; index < tints.length; index++) tints[index] = new int[0];
        states[leavesId] = leaves;

        TextureAsset stillTexture = TextureAsset.color(11L, 1, 1, new byte[]{-1, -1, -1, -1});
        TextureAsset flowingTexture = TextureAsset.color(12L, 1, 1, new byte[]{-1, -1, -1, -1});
        TextureAsset overlayTexture = TextureAsset.color(13L, 1, 1, new byte[]{-1, -1, -1, -1});
        MaterialAsset stillMaterial = MaterialAsset.builder(21L).baseColorTexture(stillTexture).build();
        MaterialAsset flowingMaterial = MaterialAsset.builder(22L).baseColorTexture(flowingTexture).build();
        MaterialAsset overlayMaterial = MaterialAsset.builder(23L).baseColorTexture(overlayTexture).build();

        int maximumFluidStateId = 0;
        for (FluidState state : Fluid.FLUID_STATE_REGISTRY) {
            maximumFluidStateId = Math.max(maximumFluidStateId, Fluid.FLUID_STATE_REGISTRY.getId(state));
        }
        RtResolvedFluidModel fluidModel = new RtResolvedFluidModel(
                stillMaterial.id(), flowingMaterial.id(), overlay ? overlayMaterial.id() : -1L,
                false, animated
        );
        RtResolvedFluidModel[] fluidModels = new RtResolvedFluidModel[maximumFluidStateId + 1];
        Arrays.fill(fluidModels, fluidModel);
        return new RtAssetResourceGeneration(
                generation, models, states, new RtResolvedPart[0], tints, fluidModels,
                overlay
                        ? new TextureAsset[]{stillTexture, flowingTexture, overlayTexture}
                        : new TextureAsset[]{stillTexture, flowingTexture},
                overlay
                        ? new MaterialAsset[]{stillMaterial, flowingMaterial, overlayMaterial}
                        : new MaterialAsset[]{stillMaterial, flowingMaterial},
                overlay ? 12L : 8L, 1L
        );
    }

    private static RtAssetResourceGeneration cube(
            long generation,
            boolean ambientOcclusion,
            boolean animated,
            boolean airUsesCubeFallback,
            BlockState renderedState,
            int tintIndex,
            String[] textureLogicalKeys
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        int airId = Block.getId(air);
        int renderedStateId = Block.getId(renderedState);
        int length = Math.max(airId, renderedStateId) + 1;
        RtResolvedModel empty = new RtResolvedMultipartModel(new RtResolvedModel[0]);
        RtResolvedModel cube = new RtResolvedSingleModel(0);
        RtResolvedModel[] models = new RtResolvedModel[length];
        BlockState[] states = new BlockState[length];
        int[][] tints = new int[length][];
        Arrays.fill(models, empty);
        Arrays.fill(states, air);
        for (int index = 0; index < tints.length; index++) tints[index] = new int[0];
        models[renderedStateId] = cube;
        states[renderedStateId] = renderedState;
        if (tintIndex >= 0) tints[renderedStateId] = new int[]{tintIndex};
        if (airUsesCubeFallback) models[airId] = cube;

        RtAnimatedTextureTimeline animation = animated ? testAnimation(1L) : null;
        int textureCount = textureLogicalKeys == null ? 1 : textureLogicalKeys.length;
        TextureAsset[] textureAssets = new TextureAsset[textureCount];
        for (int index = 0; index < textureCount; index++) {
            textureAssets[index] = index == 0 && animation != null
                    ? animation.initialTexture()
                    : TextureAsset.color(index + 1L, 1, 1,
                    new byte[]{-1, -1, -1, -1});
        }
        TextureAsset texture = textureAssets[0];
        MaterialAsset[] materialAssets = new MaterialAsset[textureCount];
        for (int index = 0; index < textureCount; index++) {
            materialAssets[index] = MaterialAsset.builder(index + 2L)
                    .baseColorTexture(textureAssets[index]).build();
        }
        MaterialAsset material = materialAssets[0];
        RtResolvedQuad[][] buckets = new RtResolvedQuad[RtResolvedPart.UNCULLED_BUCKET + 1][];
        for (Direction direction : Direction.values()) {
            buckets[direction.ordinal()] = new RtResolvedQuad[]{
                    quad(direction, material.id(), tintIndex, animated)
            };
        }
        RtResolvedQuad[] closureQuads = new RtResolvedQuad[Math.max(0, textureCount - 1)];
        for (int index = 1; index < textureCount; index++) {
            closureQuads[index - 1] = quad(Direction.UP, materialAssets[index].id(), -1, false);
        }
        buckets[RtResolvedPart.UNCULLED_BUCKET] = closureQuads;
        int maximumFluidStateId = 0;
        for (FluidState state : Fluid.FLUID_STATE_REGISTRY) {
            maximumFluidStateId = Math.max(maximumFluidStateId, Fluid.FLUID_STATE_REGISTRY.getId(state));
        }
        RtResolvedFluidModel fluidModel =
                new RtResolvedFluidModel(material.id(), material.id(), -1L, false, animated);
        RtResolvedFluidModel[] fluidModels = new RtResolvedFluidModel[maximumFluidStateId + 1];
        Arrays.fill(fluidModels, fluidModel);
        return new RtAssetResourceGeneration(
                generation, models, states,
                new RtResolvedPart[]{new RtResolvedPart(buckets, ambientOcclusion)},
                tints, fluidModels,
                textureAssets, materialAssets,
                animation == null ? new RtAnimatedTextureTimeline[0]
                        : new RtAnimatedTextureTimeline[]{animation},
                textureLogicalKeys == null ? new String[0] : textureLogicalKeys,
                animation == null ? textureCount * 4L
                        : animation.retainedPixelBytes() + (textureCount - 1L) * 4L, 1L
        );
    }

    private static RtAnimatedTextureTimeline testAnimation(long textureId) {
        return RtAnimatedTextureTimeline.create(
                "test:resource-animation-" + textureId, textureId, 1, 1,
                new int[]{0, 1}, new int[]{2, 1}, true,
                new byte[][]{
                        {(byte) 255, 0, 0, (byte) 255},
                        {0, 0, (byte) 255, (byte) 255}
                }
        );
    }

    private static RtResolvedQuad quad(
            Direction direction, long materialId, int tintIndex, boolean animated
    ) {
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
                materialId, tintIndex, direction.ordinal(), true, 0, animated
        );
    }

    private static float[] face(float... values) {
        return values;
    }
}
