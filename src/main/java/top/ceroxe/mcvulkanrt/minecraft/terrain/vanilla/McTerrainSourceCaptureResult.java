package top.ceroxe.mcvulkanrt.minecraft.terrain.vanilla;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainSourceBatch;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;

import java.util.List;
import java.util.Objects;

/** One owner-thread CFR capture split into worker-ready sources and exact recovery evidence. */
public record McTerrainSourceCaptureResult(
        McTerrainSourceBatch<McSectionSnapshotSource> sources,
        List<McTerrainSourceCaptureFailure> failures
) {
    public McTerrainSourceCaptureResult {
        sources = Objects.requireNonNull(sources, "sources");
        failures = List.copyOf(Objects.requireNonNull(failures, "failures"));
        for (McTerrainSourceCaptureFailure failure : failures) {
            Objects.requireNonNull(failure, "capture failure");
        }
    }
}
