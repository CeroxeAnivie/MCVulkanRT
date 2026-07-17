package top.ceroxe.mcvulkanrt.oracle;

import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBootstrap;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

/** Ensures model baking reaches real vanilla block and fluid dispatches without a window. */
public final class HeadlessVanillaModelOracleSelfTest {
    private HeadlessVanillaModelOracleSelfTest() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ClientBootstrap.bootstrap();
        Bootstrap.validate();

        try (HeadlessVanillaModelOracle.BakedModels models = HeadlessVanillaModelOracle.load(
                HeadlessVanillaModelOracle.AtlasConfiguration.deterministicDefaults())) {
            BlockStateModel stone = models.blockStateModels().get(Blocks.STONE.defaultBlockState());
            BlockStateModel oakLeaves = models.blockStateModels().get(Blocks.OAK_LEAVES.defaultBlockState());
            if (stone == models.blockStateModels().missingModel()) {
                throw new AssertionError("vanilla stone model baked as missing");
            }
            if (oakLeaves == models.blockStateModels().missingModel()) {
                throw new AssertionError("vanilla leaves model baked as missing");
            }
            if (models.fluidStateModels().get(Blocks.WATER.defaultBlockState().getFluidState())
                    == models.fluidStateModels().get(net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState())) {
                throw new AssertionError("vanilla water model baked as missing");
            }
            System.out.println("headless vanilla model oracle passed: blockAtlas="
                    + models.blockAtlas().width() + "x" + models.blockAtlas().height()
                    + ", mip=" + models.blockAtlas().mipLevel());
        }
    }
}
