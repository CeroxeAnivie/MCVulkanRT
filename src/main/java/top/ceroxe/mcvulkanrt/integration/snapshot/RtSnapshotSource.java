package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Live Minecraft read boundary. Every method is invoked synchronously on the G5 owner thread;
 * source objects and target handles are never passed to workers.
 */
public interface RtSnapshotSource {
    void captureSection(long sectionKey, RtSectionCaptureTarget target);

    RtEntitySnapshotData captureEntity(int entityId);

    RtBlockEntitySnapshotData captureBlockEntity(long blockPos);
}
