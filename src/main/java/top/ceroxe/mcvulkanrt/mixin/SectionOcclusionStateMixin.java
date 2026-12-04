package top.ceroxe.mcvulkanrt.mixin;

import java.util.concurrent.Future;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.terrain.TerrainVisibility;

@Mixin(SectionOcclusionGraph.class)
abstract class SectionOcclusionStateMixin implements TerrainVisibility {
    @Shadow private boolean needsFullUpdate;
    @Shadow private Future<?> fullUpdateTask;
    @Shadow private boolean lastSmartCull;
    @Shadow private double prevCamX;
    @Shadow private double prevCamY;
    @Shadow private double prevCamZ;

    @Override public boolean mcvulkanrt$matchesCamera(double x, double y, double z) {
        // The graph invalidates on the same eight-block camera grid.
        return lastSmartCull && !needsFullUpdate && fullUpdateTask != null && fullUpdateTask.isDone()
                && !fullUpdateTask.isCancelled() && prevCamX == Math.floor(x / 8)
                && prevCamY == Math.floor(y / 8) && prevCamZ == Math.floor(z / 8);
    }
}
