package top.ceroxe.mcvulkanrt.integration.asset;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.FaceInfo;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilerTestFixture;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilerTestVolume;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Direct CPU oracle for the target Jar's FluidRenderer before any historical RT-only face folding.
 *
 * <p>The old renderer branch correctly captured this producer but then collapsed its 11 raster
 * quads into six two-sided primitives. G11 compares the original emission one-for-one instead:
 * it catches topology, face offset, UV and packed-light drift without inheriting that old scene
 * representation assumption.</p>
 */
final class RtFluidTessellatorOracle {
    private RtFluidTessellatorOracle() {
    }

    static void verify() {
        int air = net.minecraft.world.level.block.Block.getId(Blocks.AIR.defaultBlockState());
        int water = Fluid.FLUID_STATE_REGISTRY.getId(Fluids.WATER.defaultFluidState());
        RtAssetResourceGeneration resources = RtAssetTestResources.fluid(1L, false, true);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources,
                new RtAssetCompilerTestVolume().voxel(0, 0, 0, air, water,
                        LightCoordsUtil.pack(4, 11)));
             RtSectionSnapshot snapshot = fixture.capture();
             FluidSprites sprites = new FluidSprites()) {
            RtResolvedFluidModel model = resources.fluidModel(water);
            FluidState fluid = Fluids.WATER.defaultFluidState();

            List<Quad> actual = new ArrayList<>();
            RtAssetBuildStatus status = new RtFluidTessellator().tesselate(
                    snapshot, resources, 0, 0, 0, fluid, model, quad -> {
                        actual.add(Quad.copyOf(quad));
                        return true;
                    }
            );
            check(status == null, "RT fluid tessellator refused a valid static water snapshot");

            RecordingConsumer recorder = new RecordingConsumer();
            new FluidRenderer(sprites.modelSet()).tesselate(
                    new SnapshotLevel(snapshot, resources), BlockPos.ZERO,
                    ignored -> recorder, Blocks.AIR.defaultBlockState(), fluid
            );
            List<Quad> expected = recorder.quads();
            check(expected.size() == 11 && actual.size() == expected.size(),
                    "target FluidRenderer and RT emitted different isolated-water face inventories");
            boolean[] matched = new boolean[actual.size()];
            for (int expectedIndex = 0; expectedIndex < expected.size(); expectedIndex++) {
                int actualIndex = findMatch(expected.get(expectedIndex), actual, matched);
                check(actualIndex >= 0,
                        "vanilla fluid quad " + expectedIndex + " has no exact RT position/UV/light match");
                matched[actualIndex] = true;
            }
        }
    }

    private static int findMatch(Quad expected, List<Quad> actual, boolean[] matched) {
        for (int index = 0; index < actual.size(); index++) {
            if (!matched[index] && same(expected, actual.get(index))) return index;
        }
        return -1;
    }

    private static boolean same(Quad expected, Quad actual) {
        if (expected.packedLight != actual.packedLight) return false;
        for (int vertex = 0; vertex < 4; vertex++) {
            int position = vertex * 3;
            int uv = vertex * 2;
            for (int axis = 0; axis < 3; axis++) {
                if (!close(expected.positions[position + axis], actual.positions[position + axis])) return false;
            }
            for (int axis = 0; axis < 2; axis++) {
                if (!close(expected.uvs[uv + axis], actual.uvs[uv + axis])) return false;
            }
        }
        return true;
    }

    private static boolean close(float left, float right) {
        return Math.abs(left - right) <= 1.0E-6F;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Quad(float[] positions, float[] uvs, int packedLight) {
        static Quad copyOf(RtFluidQuad source) {
            return new Quad(source.positions.clone(), source.uvs.clone(), source.packedLight);
        }
    }

    private static final class RecordingConsumer implements VertexConsumer {
        private final ArrayList<Quad> quads = new ArrayList<>();
        private final float[] positions = new float[12];
        private final float[] uvs = new float[8];
        private int vertex;
        private int packedLight;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (vertex == 4) throw new AssertionError("vanilla fluid producer did not complete its quad");
            int offset = vertex * 3;
            positions[offset] = x;
            positions[offset + 1] = y;
            positions[offset + 2] = z;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            int offset = vertex * 2;
            uvs[offset] = u;
            uvs[offset + 1] = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            packedLight = u & 0xffff | v << 16;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            vertex++;
            if (vertex == 4) {
                quads.add(new Quad(positions.clone(), uvs.clone(), packedLight));
                vertex = 0;
            }
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }

        List<Quad> quads() {
            check(vertex == 0, "target FluidRenderer retained a partial quad");
            return List.copyOf(quads);
        }
    }

    private static final class SnapshotLevel implements BlockAndTintGetter {
        private final RtSectionSnapshot snapshot;
        private final RtAssetResourceGeneration resources;

        private SnapshotLevel(RtSectionSnapshot snapshot, RtAssetResourceGeneration resources) {
            this.snapshot = snapshot;
            this.resources = resources;
        }

        @Override
        public BlockState getBlockState(BlockPos position) {
            BlockState state = resources.rawBlockState(snapshot.blockStateId(
                    position.getX(), position.getY(), position.getZ()));
            return state == null ? Blocks.AIR.defaultBlockState() : state;
        }

        @Override
        public FluidState getFluidState(BlockPos position) {
            FluidState state = Fluid.FLUID_STATE_REGISTRY.byId(snapshot.fluidStateId(
                    position.getX(), position.getY(), position.getZ()));
            return state == null ? Fluids.EMPTY.defaultFluidState() : state;
        }

        @Override
        public int getBrightness(LightLayer layer, BlockPos position) {
            int light = snapshot.packedLight(position.getX(), position.getY(), position.getZ());
            return layer == LightLayer.BLOCK ? LightCoordsUtil.block(light) : LightCoordsUtil.sky(light);
        }

        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }
        @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        @Override public int getBlockTint(BlockPos position, ColorResolver resolver) { return 0xffffff; }
        @Override public BlockEntity getBlockEntity(BlockPos position) { return null; }
        @Override public int getHeight() { return 16; }
        @Override public int getMinY() { return 0; }
    }

    private static final class FluidSprites implements AutoCloseable {
        private final SpriteContents stillContents = contents("still");
        private final SpriteContents flowingContents = contents("flowing");
        private final SpriteContents overlayContents = contents("overlay");
        private final TextureAtlasSprite still = sprite("still", stillContents);
        private final TextureAtlasSprite flowing = sprite("flowing", flowingContents);
        private final TextureAtlasSprite overlay = sprite("overlay", overlayContents);

        FluidStateModelSet modelSet() {
            FluidModel model = new FluidModel(ChunkSectionLayer.TRANSLUCENT,
                    new Material.Baked(still, false), new Material.Baked(flowing, false),
                    new Material.Baked(overlay, false), (BlockTintSource) null);
            return new FluidStateModelSet(Map.of(Fluids.WATER, model, Fluids.FLOWING_WATER, model), model);
        }

        @Override
        public void close() {
            stillContents.close();
            flowingContents.close();
            overlayContents.close();
        }

        private static SpriteContents contents(String name) {
            NativeImage image = new NativeImage(16, 16, false);
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) image.setPixel(x, y, 0xffff_ffff);
            return new SpriteContents(Identifier.withDefaultNamespace("mcvulkanrt_oracle/" + name),
                    new FrameSize(16, 16), image);
        }

        private static TextureAtlasSprite sprite(String name, SpriteContents contents) {
            return new TestSprite(Identifier.withDefaultNamespace("textures/atlas/oracle.png"), contents);
        }
    }

    private static final class TestSprite extends TextureAtlasSprite {
        private TestSprite(Identifier atlas, SpriteContents contents) {
            super(atlas, contents, 16, 16, 0, 0, 0);
        }
    }
}
