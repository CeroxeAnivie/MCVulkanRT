package top.ceroxe.mcvulkanrt.oracle;

import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometrySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshBuilder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMesher;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionNeighborhood;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceComparator;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

/**
 * Strict target-Jar-vs-RT terrain parity matrix.
 *
 * <p>Unlike the format self-tests, this executes both real producers from the
 * same controlled world input: Vanilla owns model emission and final vertex
 * attributes, while the renderer owns extraction, meshing, material
 * resolution, and the pre-upload trace. Any known field mismatch is a real
 * renderer divergence and fails on its first block/face/vertex.</p>
 */
public final class HeadlessVanillaRtSectionParitySelfTest {
    private HeadlessVanillaRtSectionParitySelfTest() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        VanillaMaterialExtractor.install();

        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults());
             VanillaMaterialExtractor.MaterialModelSourceScope ignored =
                     VanillaMaterialExtractor.installMaterialModelSource(
                             new VanillaMaterialExtractor.MaterialModelSource() {
                                 @Override
                                 public net.minecraft.client.renderer.block.dispatch.BlockStateModel blockModel(
                                         BlockState state
                                 ) {
                                     return models.blockStateModels().get(state);
                                 }

                                 @Override
                                 public net.minecraft.client.renderer.block.FluidModel fluidModel(
                                         net.minecraft.world.level.material.FluidState state
                                 ) {
                                     return models.fluidStateModels().get(state);
                                 }
                             })) {
            for (Scenario scenario : scenarios()) {
                compareScenario(models, scenario);
            }
        }
        System.out.println("strict headless Vanilla/RT section parity passed: scenarios=" + scenarios().size());
    }

    private static void compareScenario(
            HeadlessVanillaModelOracle.BakedModels models,
            Scenario scenario
    ) {
        SectionKey key = new SectionKey(scenario.sectionX(), 0, 0);
        BlockPos owner = new BlockPos((key.x() << 4) + 1, 1, 1);
        Map<BlockPos, BlockState> blocks = Map.of(owner, scenario.state());
        HeadlessVanillaSectionOracle.BrightnessQuery brightness = (layer, ignored) ->
                layer == LightLayer.SKY ? scenario.skyLight() : scenario.blockLight();
        SectionVoxelSnapshot snapshot = HeadlessVanillaSectionOracle.extractSnapshot(
                key, blocks, brightness, ignored -> scenario.tintArgb());
        HeadlessVanillaSectionOracle.OwnedTrace vanilla = HeadlessVanillaSectionOracle.compileOwnedSnapshot(
                models, snapshot, scenario.ambientOcclusion(), scenario.cutoutLeaves());

        SectionNeighborhood neighborhood = SectionNeighborhood.fromSnapshots(
                key, Map.of(), snapshot.capturedBoundary());
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 0, 0, neighborhood);
        SectionTriangleMesh mesh = new SectionMeshBuilder().build(geometry);
        SectionRenderTrace rt = SectionRenderTrace.rt(mesh, -1L);

        SectionRenderTraceComparator.Result geometryResult = SectionRenderTraceComparator.compare(
                vanilla.canonical(), rt, SectionRenderTraceComparator.Policy.geometryOnly());
        if (!geometryResult.matches()) {
            throw mismatch(scenario.name(), "geometry", geometryResult, vanilla.canonical(), rt);
        }
        SectionRenderTraceComparator.Result fullResult = SectionRenderTraceComparator.compare(
                vanilla.canonical(), rt, SectionRenderTraceComparator.Policy.full());
        if (!fullResult.matches()) {
            throw mismatch(scenario.name(), "full", fullResult, vanilla.canonical(), rt);
        }
    }

    private static AssertionError mismatch(
            String scenario,
            String policy,
            SectionRenderTraceComparator.Result result,
            SectionRenderTrace expected,
            SectionRenderTrace actual
    ) {
        return new AssertionError("Vanilla/RT " + policy + " mismatch in " + scenario + ": "
                + result.firstDifference() + ", expected=" + traceDistribution(expected)
                + ", actual=" + traceDistribution(actual));
    }

    private static String traceDistribution(SectionRenderTrace trace) {
        java.util.TreeMap<String, Integer> counts = new java.util.TreeMap<>();
        for (SectionRenderTrace.Quad quad : trace.quads()) {
            String key = "layer=" + quad.layer()
                    + "/face=" + quad.faceDirection()
                    + "/medium=" + (quad.mediumAmount() > 0)
                    + "/overlay=" + quad.fluidOverlay();
            counts.merge(key, 1, Integer::sum);
        }
        return counts.toString();
    }

    private static List<Scenario> scenarios() {
        return List.of(
                new Scenario("stone-flat", 0, Blocks.STONE.defaultBlockState(), 0, 15, 0xffff_ffff, false, false),
                new Scenario("stone-ao", 1, Blocks.STONE.defaultBlockState(), 3, 11, 0xffff_ffff, true, false),
                new Scenario("leaves-cutout", 2, Blocks.OAK_LEAVES.defaultBlockState(), 0, 15, 0xff55_aa44, true, true),
                new Scenario("glass-translucent", 3, Blocks.GLASS.defaultBlockState(), 0, 15, 0xffff_ffff, true, false),
                new Scenario("water-still", 4, Blocks.WATER.defaultBlockState(), 0, 15, 0xff3f_76e4, true, false),
                new Scenario("water-flowing", 5,
                        Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3),
                        0, 15, 0xff3f_76e4, true, false),
                new Scenario("lava-emissive", 6, Blocks.LAVA.defaultBlockState(), 0, 0, 0xffff_ffff, true, false),
                new Scenario("torch-emissive", 7, Blocks.TORCH.defaultBlockState(), 0, 0, 0xffff_ffff, false, false)
        );
    }

    private record Scenario(
            String name,
            int sectionX,
            BlockState state,
            int blockLight,
            int skyLight,
            int tintArgb,
            boolean ambientOcclusion,
            boolean cutoutLeaves
    ) {
    }
}
