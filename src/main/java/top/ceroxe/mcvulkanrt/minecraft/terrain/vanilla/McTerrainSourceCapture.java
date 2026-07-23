package top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla;

import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceFact;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.Objects;

/** Copies CFR SectionUpdateRenderState records without compiling or retaining LevelRenderState. */
public final class McTerrainSourceCapture {
    private McTerrainSourceCapture() {
    }

    public static McTerrainSourceBatch<RenderSectionRegion> capture(
            LevelRenderState renderState,
            long capturedNanos
    ) {
        LevelRenderState checked = Objects.requireNonNull(renderState, "renderState");
        ArrayList<McTerrainSourceFact<RenderSectionRegion>> facts =
                new ArrayList<>(checked.sectionUpdateRenderStates.size());
        for (SectionUpdateRenderState state : checked.sectionUpdateRenderStates) {
            long node = state.sectionNode();
            facts.add(new McTerrainSourceFact<>(
                    new SectionKey(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node)),
                    state.playerChanged(),
                    state.region()
            ));
        }
        return new McTerrainSourceBatch<>(capturedNanos, facts);
    }
}
