package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;

/** Flow orientation and FluidModel tint used by Vanilla's fluid surface renderer. */
public record McFluidSurfaceFacts(byte flowX, byte flowZ, int tintRgb) {
    static McFluidSurfaceFacts capture(
            FluidState fluidState,
            BlockState hostState,
            BlockAndTintGetter level,
            BlockPos pos,
            FluidStateModelSet models
    ) {
        Objects.requireNonNull(fluidState, "fluidState");
        Objects.requireNonNull(hostState, "hostState");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");
        FluidModel model = Objects.requireNonNull(models, "models").get(fluidState);
        if (model == null) {
            throw new IllegalStateException("FluidStateModelSet returned null for " + fluidState);
        }

        Vec3 flow = Objects.requireNonNull(fluidState.getFlow(level, pos), "fluid flow");
        BlockTintSource tintSource = model.tintSource();
        int tint = tintSource == null ? -1 : tintSource.colorInWorld(hostState, level, pos);
        // FluidRenderer uses -1 as opaque white modulation. Encoding white explicitly
        // avoids the renderer's NO_MAP_COLOR fallback to an unrelated host block color.
        int tintRgb = tint == -1
                ? SectionVoxelSnapshot.MAP_COLOR_RGB_MASK
                : tint & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK;
        return new McFluidSurfaceFacts(quantize(flow.x), quantize(flow.z), tintRgb);
    }

    static byte quantize(double component) {
        if (!Double.isFinite(component)) {
            throw new IllegalStateException("non-finite Vanilla fluid flow component: " + component);
        }
        return (byte) Math.round(Math.max(-1.0D, Math.min(1.0D, component)) * Byte.MAX_VALUE);
    }
}
