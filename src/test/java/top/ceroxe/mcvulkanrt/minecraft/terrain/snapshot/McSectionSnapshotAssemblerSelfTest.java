package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Map;

/** Focused CFR fact, immutable light, boundary, and typed-failure checks. */
public final class McSectionSnapshotAssemblerSelfTest {
    private McSectionSnapshotAssemblerSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        capturesExactStaticGeometryAndTintSentinels();
        canonicalizesFluidFamilyAndPreservesWhiteNoTint();
        sharesOverlappingLightPagesWithinOneExtraction();
        assemblesCenterAndBoundaryWithoutMinecraftPayloadEscape();
        preservesStageAndCoordinateOnFailure();
        System.out.println("McSectionSnapshotAssemblerSelfTest passed");
    }

    private static void capturesExactStaticGeometryAndTintSentinels() {
        BlockState stone = Blocks.STONE.defaultBlockState();
        McBlockMaterialFacts stoneFacts = McBlockMaterialFacts.capture(
                stone, BlockAndTintGetter.EMPTY, BlockPos.ZERO
        );
        require((Byte.toUnsignedInt(stoneFacts.materialFlags())
                & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0,
                "MODEL states must enter static section geometry");

        McBlockMaterialFacts liquidFacts = McBlockMaterialFacts.capture(
                Blocks.WATER.defaultBlockState(), BlockAndTintGetter.EMPTY, BlockPos.ZERO
        );
        require((Byte.toUnsignedInt(liquidFacts.materialFlags())
                & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) == 0,
                "INVISIBLE liquid blocks must remain outside static block geometry");

        BlockColors colors = new BlockColors();
        McBlockTintFacts absent = McBlockTintFacts.capture(
                stone, BlockAndTintGetter.EMPTY, BlockPos.ZERO, colors
        );
        require(absent.layer0() == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "missing layer zero must remain the -1 sentinel, not black");
        colors.register(List.of((BlockTintSource) ignored -> -1, ignored -> 0xFFA1B2C3), Blocks.STONE);
        McBlockTintFacts layered = McBlockTintFacts.capture(
                stone, BlockAndTintGetter.EMPTY, BlockPos.ZERO, colors
        );
        require(layered.layer0() == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "Vanilla -1 tint must remain absent");
        require(layered.layer1() == 0xA1B2C3, "ARGB tint must be reduced to renderer RGB");
    }

    private static void canonicalizesFluidFamilyAndPreservesWhiteNoTint() {
        McFluidFamilyIds ids = new McFluidFamilyIds();
        FluidState source = Fluids.WATER.defaultFluidState();
        FluidState flowing = ((FlowingFluid) Fluids.WATER).getFlowing(4, false);
        McFluidFacts sourceFacts = McFluidFacts.capture(source, ids);
        McFluidFacts flowingFacts = McFluidFacts.capture(flowing, ids);
        require(sourceFacts.familyId() == flowingFacts.familyId(),
                "still and flowing water must share one canonical family");

        McFluidSurfaceFacts surface = McFluidSurfaceFacts.capture(
                source,
                Blocks.WATER.defaultBlockState(),
                BlockAndTintGetter.EMPTY,
                BlockPos.ZERO,
                fluidModels(null)
        );
        require(surface.tintRgb() == SectionVoxelSnapshot.MAP_COLOR_RGB_MASK,
                "FluidRenderer's -1/no tint means white modulation");
        require(surface.flowX() == 0 && surface.flowZ() == 0,
                "source water in an empty neighborhood must select the still surface");
    }

    private static void sharesOverlappingLightPagesWithinOneExtraction() {
        SparseView view = new SparseView();
        McSectionLightSnapshot.CaptureCache cache = new McSectionLightSnapshot.CaptureCache();
        McSectionLightSnapshot.captureView(new SectionKey(0, 0, 0), view, cache);
        McSectionLightSnapshot.captureView(new SectionKey(1, 0, 0), view, cache);

        // Two adjacent 3x3x3 regions have a 2x3x3 overlap. SKY and BLOCK each
        // retain only the 4x3x3 union, rather than two independent 27-page copies.
        require(cache.capturedPageCount() == 2 * 4 * 3 * 3,
                "one extraction must share immutable overlapping light pages");
    }

    private static void assemblesCenterAndBoundaryWithoutMinecraftPayloadEscape() {
        SectionKey key = new SectionKey(0, 0, 0);
        SparseView view = new SparseView();
        view.put(0, 0, 0, Blocks.WATER.defaultBlockState());
        view.put(1, 0, 0, Blocks.STONE.defaultBlockState());
        BlockColors colors = new BlockColors();
        colors.register(List.of((BlockTintSource) ignored -> 0xFF336699), Blocks.STONE);
        McSectionSnapshotSource source = McSectionSnapshotSource.forTesting(
                key,
                view,
                colors,
                fluidModels(null),
                McSectionLightSnapshot.uniform(key, 13, 5)
        );

        McSectionSnapshotCompilation compilation = new McSectionSnapshotAssembler().compile(source);
        SectionVoxelSnapshot snapshot = compilation.snapshot();
        require(snapshot.hasFluid() && !snapshot.hasOnlyAir(), "center occupancy must be exact");
        require(snapshot.mediumAmountAt(0, 0, 0) > 0, "water amount must survive assembly");
        require(snapshot.voxelTypeIdAt(0, 0, 0) == Block.getId(Blocks.WATER.defaultBlockState()),
                "host block state id must remain distinct and stable");
        require(SectionVoxelSnapshot.mapColorRgb(snapshot.fluidMapColorAt(0, 0, 0)) == 0xFFFFFF,
                "no-tint fluid must not inherit host map color");
        require(SectionVoxelSnapshot.packedLight(snapshot.mapColorAt(1, 0, 0)) == 0xD5,
                "frozen sky/block light nibbles must retain channel ordering");
        require(snapshot.blockTintLayerColorAt(1, 0, 0, 0) == 0x336699,
                "block tint source must be evaluated for the exact world position");
        require(snapshot.capturedBoundary() != null
                        && snapshot.capturedBoundary().voxelTypeIdAt(-1, 0, 0)
                        == Block.getId(Blocks.AIR.defaultBlockState()),
                "compiled-region geometry shell must be present");
        McSectionSnapshotDiagnostics diagnostics = compilation.diagnostics();
        require(diagnostics.missingSkyPages() == 0 && diagnostics.missingBlockPages() == 0,
                "uniform frozen test pages must not report missing light");
        require(diagnostics.skyFallbackSamples() == 0 && diagnostics.blockFallbackSamples() == 0,
                "frozen light must avoid live worker fallback");
        require(diagnostics.fluidVoxels() == 1, "center fluid count must be causal evidence");
    }

    private static void preservesStageAndCoordinateOnFailure() {
        SectionKey key = new SectionKey(2, 3, 4);
        SparseView view = new SparseView();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;
        view.put(originX, originY, originZ, Blocks.STONE.defaultBlockState());
        BlockColors colors = new BlockColors();
        colors.register(List.of((BlockTintSource) ignored -> {
            throw new IllegalStateException("intentional tint failure");
        }), Blocks.STONE);
        McSectionSnapshotSource source = McSectionSnapshotSource.forTesting(
                key,
                view,
                colors,
                fluidModels(null),
                McSectionLightSnapshot.uniform(key, 15, 0)
        );
        try {
            new McSectionSnapshotAssembler().compile(source);
            throw new AssertionError("tint failure must not be replaced by a default color");
        } catch (McSectionSnapshotException expected) {
            require(expected.stage() == McSectionSnapshotStage.CENTER_MATERIAL,
                    "failure must identify the material stage");
            require(expected.blockX() == originX
                            && expected.blockY() == originY
                            && expected.blockZ() == originZ,
                    "failure must retain the exact world coordinate");
        }
    }

    private static FluidStateModelSet fluidModels(BlockTintSource tint) {
        FluidModel model = new FluidModel(
                ChunkSectionLayer.TRANSLUCENT, null, null, null, tint
        );
        return new FluidStateModelSet(
                Map.of(Fluids.WATER, model, Fluids.FLOWING_WATER, model),
                model
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class SparseView implements BlockAndTintGetter {
        private final Map<Long, BlockState> states = new java.util.HashMap<>();

        void put(int x, int y, int z, BlockState state) {
            states.put(BlockPos.asLong(x, y, z), state);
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
        public BlockState getBlockState(BlockPos pos) {
            return states.getOrDefault(pos.asLong(), Blocks.AIR.defaultBlockState());
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }
}
