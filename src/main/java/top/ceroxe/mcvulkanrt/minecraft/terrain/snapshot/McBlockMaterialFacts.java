package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;

/** Position-dependent Vanilla material and AO facts for one block state. */
public record McBlockMaterialFacts(
        int blockStateId,
        int mapColorRgb,
        byte lightEmission,
        byte materialFlags,
        byte shadeBrightness
) {
    private static final McBlockMaterialFacts AIR = new McBlockMaterialFacts(
            0,
            0,
            (byte) 0,
            (byte) (SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                    | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN
                    | SectionVoxelSnapshot.FLAG_AIR
                    | SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT),
            (byte) 255
    );

    public static McBlockMaterialFacts air() {
        return AIR;
    }

    public static McBlockMaterialFacts capture(
            BlockState state,
            BlockAndTintGetter level,
            BlockPos pos
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");

        int emission = state.getLightEmission();
        if (emission < 0 || emission > 15) {
            throw new IllegalStateException("Vanilla block light emission outside [0,15]: " + emission);
        }
        float shade = state.getShadeBrightness(level, pos);
        if (!Float.isFinite(shade)) {
            throw new IllegalStateException("non-finite Vanilla shade brightness: " + shade);
        }

        int flags = SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        // SectionCompiler submits static block geometry only for MODEL. In particular,
        // ENTITYBLOCK_ANIMATED belongs to the dynamic block-entity path.
        if (state.getRenderShape() == RenderShape.MODEL) {
            flags |= SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        }
        if (state.isAir()) {
            flags |= SectionVoxelSnapshot.FLAG_AIR;
        }
        @SuppressWarnings("deprecation")
        boolean liquidBlock = state.liquid();
        if (liquidBlock) {
            flags |= SectionVoxelSnapshot.FLAG_LIQUID;
        }
        if (state.canOcclude()) {
            flags |= SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS;
        }
        // This is the exact corner-selection predicate used by BlockModelLighter.
        if (!state.isViewBlocking(level, pos) || state.getLightDampening() == 0) {
            flags |= SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT;
        }
        @SuppressWarnings("deprecation")
        boolean fluidHeightSolid = state.isSolid();
        if (fluidHeightSolid) {
            flags |= SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID;
        }

        return new McBlockMaterialFacts(
                Block.getId(state),
                state.getMapColor(level, pos).col & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK,
                (byte) emission,
                (byte) flags,
                (byte) Math.round(Math.max(0.0F, Math.min(1.0F, shade)) * 255.0F)
        );
    }
}
