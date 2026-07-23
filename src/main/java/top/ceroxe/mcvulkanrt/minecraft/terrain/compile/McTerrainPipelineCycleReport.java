package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.world.McCompletionDrainReport;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.Objects;

/** Bounded owner-cycle evidence retained without Minecraft source or exception objects. */
public record McTerrainPipelineCycleReport(
        int capturedSources,
        int captureFailures,
        int skippedNonResidentSources,
        McSectionCompileDispatchReport dispatch,
        McCompletionDrainReport completions,
        McSectionCompileFailureDrainReport workerFailures,
        RendererWorldPublication publication
) {
    public McTerrainPipelineCycleReport {
        if (capturedSources < 0 || captureFailures < 0 || skippedNonResidentSources < 0) {
            throw new IllegalArgumentException("terrain cycle counts must not be negative");
        }
        dispatch = Objects.requireNonNull(dispatch, "dispatch");
        completions = Objects.requireNonNull(completions, "completions");
        workerFailures = Objects.requireNonNull(workerFailures, "workerFailures");
    }
}
