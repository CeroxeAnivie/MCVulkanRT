package top.ceroxe.mcvulkanrt.integration.actor;

/** Cold immutable copy of one generation-stamped entity state record. */
public record RtEntityFrameStateSnapshot(
        int entityId,
        int typeId,
        long uuidMost,
        long uuidLeast,
        long levelEpoch,
        long generation,
        long revision,
        long lastTickFrame,
        long lastVisibleFrame,
        long sectionKey,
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
        float ageInTicks,
        float boundingBoxWidth,
        float boundingBoxHeight,
        float eyeHeight,
        double distanceToCameraSq,
        int packedLight,
        int outlineColor,
        int renderFlags,
        int leashCount,
        int shadowPieceCount,
        int renderStateClassId
) {
}
