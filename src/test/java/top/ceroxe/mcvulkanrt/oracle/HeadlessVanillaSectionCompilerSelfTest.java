package top.ceroxe.mcvulkanrt.oracle;

import java.util.Map;
import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;

/** Ensures the no-window host reaches real vanilla MeshData and trace output. */
public final class HeadlessVanillaSectionCompilerSelfTest {
    private HeadlessVanillaSectionCompilerSelfTest() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();

        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            SectionRenderTrace trace = HeadlessVanillaSectionOracle.compile(
                    models,
                    new SectionKey(0, 0, 0),
                    Map.of(new BlockPos(1, 1, 1), Blocks.STONE.defaultBlockState()),
                    0,
                    0,
                    false);
            if (trace.quads().size() != 6) {
                throw new AssertionError("expected six decoded stone quads, got " + trace.quads().size());
            }
            HeadlessVanillaSectionOracle.OwnedTrace owned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                    models,
                    new SectionKey(0, 0, 0),
                    Map.of(new BlockPos(1, 1, 1), Blocks.STONE.defaultBlockState()),
                    (layer, position) -> 0,
                    false,
                    position -> -1);
            int stoneStateId = Block.getId(Blocks.STONE.defaultBlockState());
            if (owned.quads().size() != 6
                    || owned.quads().stream().anyMatch(quad -> quad.trace().voxelTypeId() != stoneStateId)) {
                throw new AssertionError("owned trace must retain all six stone quad owners");
            }
            if (owned.canonical().quads().stream().anyMatch(quad -> quad.tintIndex() != -1
                    || Arrays.stream(quad.shadeFactors())
                    .anyMatch(value -> value == SectionRenderTrace.UNKNOWN))) {
                throw new AssertionError("headless block trace must split known untinted shade from final color");
            }
            assertCanonicalUv(owned, "stone");
            HeadlessVanillaSectionOracle.OwnedTrace waterOwned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                    models,
                    new SectionKey(0, 0, 0),
                    Map.of(new BlockPos(1, 1, 1), Blocks.WATER.defaultBlockState()),
                    (layer, position) -> layer == net.minecraft.world.level.LightLayer.SKY ? 15 : 0,
                    true,
                    position -> 0xff3f76e4);
            int waterStateId = Block.getId(Blocks.WATER.defaultBlockState());
            if (waterOwned.quads().isEmpty()
                    || waterOwned.quads().stream().anyMatch(quad -> quad.trace().voxelTypeId() != waterStateId)) {
                throw new AssertionError("owned trace must retain every water quad owner");
            }
            if (waterOwned.authoritative().quads().size() != 11
                    || waterOwned.enriched().quads().size() != 11
                    || waterOwned.canonical().quads().size() != 6) {
                throw new AssertionError("fluid Oracle must retain 11 raster quads but canonicalize them to six RT surfaces");
            }
            if (waterOwned.canonical().quads().stream().anyMatch(quad ->
                    quad.mediumTypeId() == SectionRenderTrace.UNKNOWN
                            || quad.mediumAmount() <= 0
                            || quad.fluidFlowX() == SectionRenderTrace.UNKNOWN
                            || quad.fluidFlowZ() == SectionRenderTrace.UNKNOWN
                            || quad.fluidOverlay() == SectionRenderTrace.UNKNOWN
                            || quad.faceDirection() == SectionRenderTrace.UNKNOWN
                            || Arrays.stream(quad.fluidHeights())
                            .anyMatch(value -> value == SectionRenderTrace.UNKNOWN))) {
                throw new AssertionError("headless fluid trace must retain type/amount/flow/overlay/heights/face");
            }
            assertCanonicalUv(waterOwned, "water");
            HeadlessVanillaSectionOracle.OwnedTrace glassOwned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                    models,
                    new SectionKey(0, 0, 0),
                    Map.of(new BlockPos(1, 1, 1), Blocks.GLASS.defaultBlockState()),
                    (layer, position) -> layer == net.minecraft.world.level.LightLayer.SKY ? 15 : 0,
                    true,
                    position -> -1);
            if (glassOwned.canonical().quads().isEmpty()
                    || glassOwned.canonical().quads().stream().anyMatch(quad -> quad.layer() != 2)) {
                throw new AssertionError("target-Jar glass quads must retain the TRANSLUCENT chunk layer");
            }
            RtGBufferSnapshot semanticFrame = HeadlessVanillaSectionOracle.rasterizeOwnedBlocks(
                    owned,
                    new HeadlessVanillaSemanticRasterizer.Camera(
                            1.5, 1.5, 4.0,
                            0.0, 0.0, -1.0,
                            1.0, 0.0, 0.0,
                            0.0, 1.0, 0.0,
                            Math.toRadians(70.0),
                            0.01),
                    64,
                    64,
                    1L,
                    0,
                    0);
            int center = 32 * 64 + 32;
            if (Math.abs(semanticFrame.depth()[center] - 2.0F) > 0.001F
                    || semanticFrame.materialIds()[center] != stoneStateId
                    || semanticFrame.normalOct16()[center] != 0
                    || (semanticFrame.albedoRgba8()[center] & 0x00ff_ffff) == 0) {
                throw new AssertionError("headless semantic frame did not preserve the center stone surface");
            }
            SectionRenderTrace replayedSnapshot = HeadlessVanillaSectionOracle.compileSnapshot(
                    models, snapshotWithStone(), false);
            if (replayedSnapshot.quads().size() != 6) {
                throw new AssertionError("snapshot replay expected six decoded stone quads, got "
                        + replayedSnapshot.quads().size());
            }
            System.out.println("headless vanilla SectionCompiler passed: traceQuads=" + trace.quads().size());
        }
    }

    private static void assertCanonicalUv(HeadlessVanillaSectionOracle.OwnedTrace owned, String scenario) {
        if (owned.canonical().quads().isEmpty()
                || owned.canonical().quads().size() > owned.enriched().quads().size()) {
            throw new AssertionError(scenario + " canonical trace invented or removed every owned surface");
        }
        java.util.Set<Integer> enrichedOwners = owned.enriched().quads().stream()
                .map(SectionRenderTrace.Quad::sourceBlockIndex)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (owned.canonical().quads().stream()
                .map(SectionRenderTrace.Quad::sourceBlockIndex)
                .anyMatch(owner -> !enrichedOwners.contains(owner))) {
            throw new AssertionError(scenario + " canonical trace invented a quad owner");
        }
        boolean spansSprite = false;
        for (SectionRenderTrace.Quad quad : owned.canonical().quads()) {
            int minimumU = 65535;
            int maximumU = 0;
            int minimumV = 65535;
            int maximumV = 0;
            int[] uv = quad.uv0();
            for (int vertex = 0; vertex < 4; vertex++) {
                minimumU = Math.min(minimumU, uv[vertex * 2]);
                maximumU = Math.max(maximumU, uv[vertex * 2]);
                minimumV = Math.min(minimumV, uv[vertex * 2 + 1]);
                maximumV = Math.max(maximumV, uv[vertex * 2 + 1]);
            }
            spansSprite |= maximumU - minimumU > 60_000 || maximumV - minimumV > 60_000;
        }
        if (!spansSprite) {
            throw new AssertionError(scenario + " canonical UVs did not expand atlas coordinates to sprite-local space");
        }
    }

    private static SectionVoxelSnapshot snapshotWithStone() {
        int[] blockStates = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(blockStates, Block.getId(Blocks.AIR.defaultBlockState()));
        blockStates[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = Block.getId(Blocks.STONE.defaultBlockState());
        byte[] mediumAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] emissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        return new SectionVoxelSnapshot(
                new SectionKey(0, 0, 0),
                blockStates,
                mediumAmounts,
                mapColors,
                emissions,
                materialFlags,
                false,
                false
        );
    }
}
