package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.FaceInfo;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilerTestFixture;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilerTestVolume;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

/** Exact host oracle against the preserved Minecraft 26.2 block-lighting implementation. */
final class RtBlockQuadLighterOracle {
    private static final int CENTER = 8;

    private RtBlockQuadLighterOracle() {
    }

    static void verify() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, true, false);
        RtAssetCompilerTestVolume volume = patternedVolume();
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, volume);
             RtSectionSnapshot snapshot = fixture.capture()) {
            BlockState state = Blocks.STONE.defaultBlockState();
            SnapshotLevel level = new SnapshotLevel(snapshot, resources);
            RtBlockQuadLighter actual = new RtBlockQuadLighter();
            BlockModelLighter vanilla = new BlockModelLighter();
            BlockPos pos = new BlockPos(CENTER, CENTER, CENTER);

            for (Direction face : Direction.values()) {
                compareAmbient(actual, vanilla, level, snapshot, resources, state, pos,
                        quad(face, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, true, 0));
                compareAmbient(actual, vanilla, level, snapshot, resources, state, pos,
                        quad(face, 0.18f, 0.27f, 0.33f, 0.76f, 0.82f, 0.91f, true, 3));
                compareFlat(actual, vanilla, level, snapshot, resources, state, pos,
                        quad(face, 0.18f, 0.27f, 0.33f, 0.76f, 0.82f, 0.91f, false, 5), null);
                compareFlat(actual, vanilla, level, snapshot, resources, state, pos,
                        quad(face, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, true, 2), face);
            }
        }
    }

    private static RtAssetCompilerTestVolume patternedVolume() {
        int air = Block.getId(Blocks.AIR.defaultBlockState());
        int stone = Block.getId(Blocks.STONE.defaultBlockState());
        int emptyFluid = net.minecraft.world.level.material.Fluid.FLUID_STATE_REGISTRY
                .getId(Fluids.EMPTY.defaultFluidState());
        RtAssetCompilerTestVolume volume = new RtAssetCompilerTestVolume();
        for (int z = CENTER - 2; z <= CENTER + 2; z++) {
            for (int y = CENTER - 2; y <= CENTER + 2; y++) {
                for (int x = CENTER - 2; x <= CENTER + 2; x++) {
                    int hash = x * 31 + y * 17 + z * 13;
                    int state = (hash & 3) == 0 ? stone : air;
                    int light = LightCoordsUtil.pack(Math.floorMod(hash, 16),
                            Math.floorMod(hash >>> 2, 16));
                    volume.voxel(x, y, z, state, emptyFluid, light);
                }
            }
        }
        return volume.voxel(CENTER, CENTER, CENTER, stone, emptyFluid,
                LightCoordsUtil.pack(4, 11));
    }

    private static void compareAmbient(
            RtBlockQuadLighter actual,
            BlockModelLighter vanilla,
            SnapshotLevel level,
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            BlockState state,
            BlockPos pos,
            QuadPair pair
    ) {
        RtQuadShading output = new RtQuadShading();
        actual.prepareAmbient(snapshot, resources, state, pair.resolved,
                pos.getX(), pos.getY(), pos.getZ(), output);
        QuadInstance expected = new QuadInstance();
        vanilla.prepareQuadAmbientOcclusion(level, state, pos, pair.baked, expected);
        compareVertices("ambient " + pair.baked.direction(), pair, output, expected);
    }

    private static void compareFlat(
            RtBlockQuadLighter actual,
            BlockModelLighter vanilla,
            SnapshotLevel level,
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources,
            BlockState state,
            BlockPos pos,
            QuadPair pair,
            Direction culledDirection
    ) {
        RtQuadShading output = new RtQuadShading();
        actual.prepareFlat(snapshot, resources, state, pair.resolved,
                pos.getX(), pos.getY(), pos.getZ(), culledDirection, output);
        int suppliedLight = culledDirection == null
                ? -1 : vanilla.getLightCoords(state, level, pos.relative(culledDirection));
        QuadInstance expected = new QuadInstance();
        vanilla.prepareQuadFlat(level, state, pos, suppliedLight, pair.baked, expected);
        compareVertices("flat " + pair.baked.direction(), pair, output, expected);
    }

    private static void compareVertices(
            String mode,
            QuadPair pair,
            RtQuadShading actual,
            QuadInstance expected
    ) {
        for (int vertex = 0; vertex < 4; vertex++) {
            int expectedLight = expected.getLightCoordsWithEmission(
                    vertex, pair.resolved.lightEmission());
            check(actual.packedLight[vertex] == expectedLight,
                    mode + " vertex " + vertex + " packed light diverged from vanilla");
            check(actual.colorArgb[vertex] == expected.getColor(vertex),
                    mode + " vertex " + vertex + " color diverged from vanilla");
        }
    }

    private static QuadPair quad(
            Direction face,
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            boolean shade,
            int lightEmission
    ) {
        Vector3f min = new Vector3f(minX, minY, minZ);
        Vector3f max = new Vector3f(maxX, maxY, maxZ);
        Vector3f[] vertices = new Vector3f[4];
        float[] positions = new float[12];
        FaceInfo info = FaceInfo.fromFacing(face);
        for (int vertex = 0; vertex < 4; vertex++) {
            Vector3f value = info.getVertexInfo(vertex).select(min, max);
            vertices[vertex] = value;
            positions[vertex * 3] = value.x;
            positions[vertex * 3 + 1] = value.y;
            positions[vertex * 3 + 2] = value.z;
        }
        BakedQuad.MaterialInfo material = new BakedQuad.MaterialInfo(
                null, null, null, -1, shade, lightEmission);
        BakedQuad baked = new BakedQuad(vertices[0], vertices[1], vertices[2], vertices[3],
                0L, 0L, 0L, 0L, face, material);
        RtResolvedQuad resolved = new RtResolvedQuad(positions, new float[8], 1L,
                -1, face.ordinal(), shade, lightEmission, false);
        return new QuadPair(baked, resolved);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record QuadPair(BakedQuad baked, RtResolvedQuad resolved) {
    }

    private record SnapshotLevel(
            RtSectionSnapshot snapshot,
            RtAssetResourceGeneration resources
    ) implements BlockAndTintGetter {
        @Override
        public BlockState getBlockState(BlockPos pos) {
            BlockState state = resources.rawBlockState(
                    snapshot.blockStateId(pos.getX(), pos.getY(), pos.getZ()));
            if (state == null) throw new AssertionError("oracle snapshot has no block state");
            return state;
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public int getBrightness(LightLayer layer, BlockPos pos) {
            int light = snapshot.packedLight(pos.getX(), pos.getY(), pos.getZ());
            return layer == LightLayer.BLOCK ? LightCoordsUtil.block(light) : LightCoordsUtil.sky(light);
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            return -1;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getHeight() {
            return 16;
        }

        @Override
        public int getMinY() {
            return 0;
        }
    }
}
