package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

/** Owner-thread recovery work performed for one bounded failure drain. */
public record McSectionCompileFailureDrainReport(
        int drainedFailures,
        McSectionCompileFailureOverflow overflow,
        int remainingFailures
) {
    public McSectionCompileFailureDrainReport {
        if (drainedFailures < 0 || remainingFailures < 0) {
            throw new IllegalArgumentException("failure drain counts must not be negative");
        }
    }
}
