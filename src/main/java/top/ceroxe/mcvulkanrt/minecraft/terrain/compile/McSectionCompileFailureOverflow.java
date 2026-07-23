package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

/** Aggregate evidence when exact worker-failure coordinates exceed fixed transport capacity. */
public record McSectionCompileFailureOverflow(long droppedFailures, int resyncCauseMask, int capacity) {
    public McSectionCompileFailureOverflow {
        if (droppedFailures <= 0L || resyncCauseMask <= 0 || capacity <= 0) {
            throw new IllegalArgumentException("failure overflow fields must be positive");
        }
    }
}
