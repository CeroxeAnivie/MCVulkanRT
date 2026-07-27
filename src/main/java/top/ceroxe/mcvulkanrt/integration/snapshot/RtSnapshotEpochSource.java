package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Supplies the current floating-origin epoch before and after synchronous capture. */
@FunctionalInterface
public interface RtSnapshotEpochSource {
    long originEpoch();

    static RtSnapshotEpochSource fixedZero() {
        return () -> 0L;
    }
}
