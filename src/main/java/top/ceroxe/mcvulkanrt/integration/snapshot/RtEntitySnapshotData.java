package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Primitive-only entity values copied from the live owner during synchronous capture. */
public record RtEntitySnapshotData(
        int typeId,
        long uuidMost,
        long uuidLeast,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        double boundsMinX,
        double boundsMinY,
        double boundsMinZ,
        double boundsMaxX,
        double boundsMaxY,
        double boundsMaxZ,
        int packedLight
) {
}
