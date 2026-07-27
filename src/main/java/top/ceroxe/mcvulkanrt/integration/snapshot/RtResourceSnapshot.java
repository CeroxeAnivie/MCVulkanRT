package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Immutable resource/config/origin epoch tuple captured with one G5 task input. */
public record RtResourceSnapshot(
        long originEpoch,
        long geometryResourceEpoch,
        long materialResourceEpoch,
        long renderConfigEpoch
) {
    public RtResourceSnapshot {
        if (originEpoch < 0L || geometryResourceEpoch < 0L
                || materialResourceEpoch < 0L || renderConfigEpoch < 0L) {
            throw new IllegalArgumentException("snapshot epochs must be non-negative");
        }
    }
}
