package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Objects;

/** The four tint layers representable by the isolated renderer contract. */
public record McBlockTintFacts(int layer0, int layer1, int layer2, int layer3) {
    private static final McBlockTintFacts NONE = new McBlockTintFacts(
            SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
            SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
            SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
            SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR
    );

    public static McBlockTintFacts none() {
        return NONE;
    }

    public static McBlockTintFacts capture(
            BlockState state,
            BlockAndTintGetter level,
            BlockPos pos,
            BlockColors colors
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");
        List<BlockTintSource> sources = Objects.requireNonNull(colors, "colors").getTintSources(state);
        if (sources.isEmpty()) {
            return NONE;
        }
        return new McBlockTintFacts(
                colorAt(sources, 0, state, level, pos),
                colorAt(sources, 1, state, level, pos),
                colorAt(sources, 2, state, level, pos),
                colorAt(sources, 3, state, level, pos)
        );
    }

    private static int colorAt(
            List<BlockTintSource> sources,
            int layer,
            BlockState state,
            BlockAndTintGetter level,
            BlockPos pos
    ) {
        if (layer >= sources.size()) {
            return SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        }
        int color = sources.get(layer).colorInWorld(state, level, pos);
        return color == -1
                ? SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR
                : color & SectionVoxelSnapshot.MAP_COLOR_RGB_MASK;
    }
}
