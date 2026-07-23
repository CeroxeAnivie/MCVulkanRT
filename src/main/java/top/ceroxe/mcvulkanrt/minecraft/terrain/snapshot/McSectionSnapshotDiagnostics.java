package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

/** Bounded evidence retained with a completed section snapshot. */
public record McSectionSnapshotDiagnostics(
        int missingSkyPages,
        int missingBlockPages,
        int skyFallbackSamples,
        int blockFallbackSamples,
        int fluidVoxels
) {
    static final class Accumulator {
        private int skyFallbackSamples;
        private int blockFallbackSamples;
        private int fluidVoxels;

        void observeLight(int sample) {
            if ((sample & McSectionLightSnapshot.SKY_FALLBACK) != 0) {
                skyFallbackSamples++;
            }
            if ((sample & McSectionLightSnapshot.BLOCK_FALLBACK) != 0) {
                blockFallbackSamples++;
            }
        }

        void observeFluid() {
            fluidVoxels++;
        }

        McSectionSnapshotDiagnostics finish(McSectionLightSnapshot light) {
            return new McSectionSnapshotDiagnostics(
                    light.missingSkyPages(),
                    light.missingBlockPages(),
                    skyFallbackSamples,
                    blockFallbackSamples,
                    fluidVoxels
            );
        }
    }
}
