package top.ceroxe.mcvulkanrt.oracle;

import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Batch semantic-frame coverage for solid, cutout, emissive, and fluid Vanilla paths. */
public final class HeadlessVanillaSemanticGBufferSelfTest {
    private HeadlessVanillaSemanticGBufferSelfTest() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();
        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            for (Scenario scenario : scenarios()) {
                HeadlessVanillaSectionOracle.OwnedTrace owned = HeadlessVanillaSectionOracle.compileOwnedBlocks(
                        models,
                        new SectionKey(0, 0, 0),
                        Map.of(new BlockPos(1, 1, 1), scenario.state()),
                        (layer, position) -> layer == LightLayer.SKY ? scenario.skyLight() : scenario.blockLight(),
                        true,
                        position -> scenario.tintArgb());
                double cameraY = scenario.name().contains("water") || scenario.name().equals("lava")
                        ? fluidSideProbeY(owned)
                        : 1.5;
                RtGBufferSnapshot frame = HeadlessVanillaSectionOracle.rasterizeOwnedBlocks(
                        owned,
                        new HeadlessVanillaSemanticRasterizer.Camera(
                                1.5, cameraY, 4.0,
                                0.0, 0.0, -1.0,
                                1.0, 0.0, 0.0,
                                0.0, 1.0, 0.0,
                                Math.toRadians(70.0), 0.001),
                        64, 64, 1L, scenario.mediumId(), 0);
                assertScenario(scenario, frame);
                ForwardColorSnapshot forward = HeadlessVanillaSectionOracle.rasterizeForwardColor(
                        owned,
                        new HeadlessVanillaSemanticRasterizer.Camera(
                                1.5, cameraY, 4.0,
                                0.0, 0.0, -1.0,
                                1.0, 0.0, 0.0,
                                0.0, 1.0, 0.0,
                                Math.toRadians(70.0), 0.001),
                        64, 64, 1L, 0, 0xff10_0804);
                assertForwardScenario(scenario, forward);
            }
        }
        System.out.println("headless Vanilla semantic G-buffer scenarios passed: " + scenarios().size());
    }

    private static double fluidSideProbeY(HeadlessVanillaSectionOracle.OwnedTrace owned) {
        int minimum = Integer.MAX_VALUE;
        int maximum = Integer.MIN_VALUE;
        for (HeadlessVanillaSectionOracle.OwnedQuad quad : owned.quads()) {
            int[] positions = quad.trace().positions();
            for (int vertex = 0; vertex < 4; vertex++) {
                minimum = Math.min(minimum, positions[vertex * 3 + 1]);
                maximum = Math.max(maximum, positions[vertex * 3 + 1]);
            }
        }
        if (maximum <= minimum) {
            throw new AssertionError("fluid fixture did not expose a vertical surface");
        }
        return (minimum + maximum) * 0.5 / 1024.0;
    }

    private static void assertScenario(Scenario scenario, RtGBufferSnapshot frame) {
        int center = 32 * 64 + 32;
        if (!Float.isFinite(frame.depth()[center])
                || frame.materialIds()[center] != Block.getId(scenario.state())
                || scenario.requiresNonzeroAlbedo()
                        && (frame.albedoRgba8()[center] & 0x00ff_ffff) == 0
                || Byte.toUnsignedInt(frame.cameraMediumIds()[center]) != scenario.mediumId()) {
            throw new AssertionError(scenario.name() + " semantic center surface mismatch: depth="
                    + frame.depth()[center]
                    + ", material=" + Integer.toUnsignedString(frame.materialIds()[center])
                    + ", expectedMaterial=" + Integer.toUnsignedString(Block.getId(scenario.state()))
                    + ", albedo=0x" + Integer.toHexString(frame.albedoRgba8()[center])
                    + ", medium=" + Byte.toUnsignedInt(frame.cameraMediumIds()[center]));
        }
        int emissiveRgb = frame.emissiveRgba8()[center] & 0x00ff_ffff;
        if (scenario.emissive() != (emissiveRgb != 0)) {
            throw new AssertionError(scenario.name() + " emissive classification mismatch");
        }
    }

    private static void assertForwardScenario(Scenario scenario, ForwardColorSnapshot frame) {
        int clear = 0xff10_0804;
        int changed = 0;
        int nonzeroRgb = 0;
        for (int rgba8 : frame.rgba8()) {
            if (rgba8 != clear) {
                changed++;
            }
            if ((rgba8 & 0x00ff_ffff) != 0) {
                nonzeroRgb++;
            }
        }
        if (changed == 0 || scenario.requiresNonzeroAlbedo() && nonzeroRgb == 0) {
            throw new AssertionError(scenario.name() + " forward surface coverage mismatch: changed="
                    + changed + ", nonzeroRgb=" + nonzeroRgb);
        }
        int center = frame.rgba8()[32 * 64 + 32];
        if ((scenario.name().contains("water") || scenario.name().equals("lava"))
                && (center >>> 24 & 0xff) != 255) {
            throw new AssertionError(scenario.name() + " must blend over the opaque clear target");
        }
    }

    private static List<Scenario> scenarios() {
        return List.of(
                new Scenario("stone", Blocks.STONE.defaultBlockState(), 0, 15, 0xffff_ffff, 0, false, true),
                new Scenario("leaves", Blocks.OAK_LEAVES.defaultBlockState(), 0, 15, 0xff55aa44, 0, false, false),
                new Scenario("torch", Blocks.TORCH.defaultBlockState(), 0, 0, 0xffff_ffff, 0, true, true),
                new Scenario("water", Blocks.WATER.defaultBlockState(), 0, 15, 0xff3f76e4, 1, false, true),
                new Scenario("flowing-water", Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3),
                        0, 15, 0xff3f76e4, 1, false, true),
                new Scenario("lava", Blocks.LAVA.defaultBlockState(), 0, 0, 0xffff_ffff, 2, true, true)
        );
    }

    private record Scenario(
            String name,
            BlockState state,
            int blockLight,
            int skyLight,
            int tintArgb,
            int mediumId,
            boolean emissive,
            boolean requiresNonzeroAlbedo
    ) {
    }
}
