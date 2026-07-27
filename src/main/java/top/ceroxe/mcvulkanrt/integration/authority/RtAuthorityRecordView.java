package top.ceroxe.mcvulkanrt.integration.authority;

/**
 * Immutable cold-path view of one registry record.
 *
 * @param ownerGeneration Chunk generation for Section/BE records, otherwise zero
 * @param spatialKey current entity Section key, otherwise the record key
 * @param typeId entity/BE registry type, otherwise {@code -1}
 * @param uuidMost entity UUID high bits, otherwise zero
 * @param uuidLeast entity UUID low bits, otherwise zero
 */
public record RtAuthorityRecordView(
        RtAuthorityRecordKind kind,
        long key,
        long levelEpoch,
        long generation,
        RtAuthorityRecordState state,
        long ownerGeneration,
        long spatialKey,
        int typeId,
        long uuidMost,
        long uuidLeast,
        boolean empty,
        long lastMutationSequence
) {
}
