package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;

/** Resolves vanilla camera-medium semantics without leaking Minecraft state into the renderer. */
final class CameraFluidMediumResolver {
    private CameraFluidMediumResolver() {
    }

    static CameraFluidMedium resolve(Vec3 cameraPos) {
        if (cameraPos == null) {
            return CameraFluidMedium.air();
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft == null ? null : minecraft.level;
            if (level == null) {
                return CameraFluidMedium.air();
            }
            BlockPos cameraBlock = BlockPos.containing(cameraPos.x, cameraPos.y, cameraPos.z);
            FluidState fluidState = level.getFluidState(cameraBlock);
            if (fluidState == null || fluidState.isEmpty()) {
                return CameraFluidMedium.air();
            }
            float fluidHeight = Math.max(fluidState.getHeight(level, cameraBlock), fluidState.getOwnHeight());
            double localCameraY = cameraPos.y - cameraBlock.getY();
            if (!(localCameraY < fluidHeight - 1.0e-4D)) {
                return CameraFluidMedium.air();
            }

            boolean lava = fluidState.is(FluidTags.LAVA);
            boolean water = fluidState.is(FluidTags.WATER);
            int rgb = fluidMediumRgb(level, cameraBlock, fluidState, water, lava);
            int alpha = lava ? 255 : (water ? 175 : 210);
            float amountScale = Math.max(0.25F, Math.min(1.0F, fluidState.getAmount() / 8.0F));
            float density = (lava ? 2.60F : (water ? 0.22F : 0.48F)) * amountScale;
            return CameraFluidMedium.fluid(rgb, alpha, density);
        } catch (RuntimeException | LinkageError ignored) {
            return CameraFluidMedium.air();
        }
    }

    private static int fluidMediumRgb(
            ClientLevel level,
            BlockPos pos,
            FluidState fluidState,
            boolean water,
            boolean lava
    ) {
        if (lava) {
            return 0xFF5A14;
        }
        int legacyColor = legacyFluidMapColor(level, pos, fluidState);
        if (legacyColor != -1) {
            return legacyColor;
        }
        return water ? 0x3F76E4 : 0x8EA6A0;
    }

    private static int legacyFluidMapColor(ClientLevel level, BlockPos pos, FluidState fluidState) {
        try {
            BlockState legacyBlock = fluidState.createLegacyBlock();
            if (legacyBlock == null) {
                return -1;
            }
            MapColor mapColor = legacyBlock.getMapColor(level, pos);
            return mapColor == null || mapColor == MapColor.NONE ? -1 : mapColor.col & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }
}
