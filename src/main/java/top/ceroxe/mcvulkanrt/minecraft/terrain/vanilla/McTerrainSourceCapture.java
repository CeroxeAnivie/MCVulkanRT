package top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla;

import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceFact;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.Objects;

/** Freezes CFR SectionUpdateRenderState sources without retaining their frame container. */
public final class McTerrainSourceCapture {
    private McTerrainSourceCapture() {
    }

    public static McTerrainSourceCaptureResult capture(
            LevelRenderState renderState,
            BlockColors blockColors,
            FluidStateModelSet fluidModels,
            long capturedNanos
    ) {
        LevelRenderState checked = Objects.requireNonNull(renderState, "renderState");
        BlockColors checkedColors = Objects.requireNonNull(blockColors, "blockColors");
        FluidStateModelSet checkedModels = Objects.requireNonNull(fluidModels, "fluidModels");
        ArrayList<McTerrainSourceFact<McSectionSnapshotSource>> facts =
                new ArrayList<>(checked.sectionUpdateRenderStates.size());
        ArrayList<McTerrainSourceCaptureFailure> failures = new ArrayList<>();
        for (SectionUpdateRenderState state : checked.sectionUpdateRenderStates) {
            long node = state.sectionNode();
            SectionKey key = new SectionKey(
                    SectionPos.x(node), SectionPos.y(node), SectionPos.z(node)
            );
            RenderSectionRegion region = state.region();
            try {
                facts.add(new McTerrainSourceFact<>(
                        key,
                        state.playerChanged(),
                        McSectionSnapshotSource.capture(
                                key, region, checkedColors, checkedModels
                        )
                ));
            } catch (RuntimeException | LinkageError failure) {
                failures.add(McTerrainSourceCaptureFailure.from(
                        key, state.playerChanged(), failure
                ));
            }
        }
        return new McTerrainSourceCaptureResult(
                new McTerrainSourceBatch<>(capturedNanos, facts), failures
        );
    }
}
