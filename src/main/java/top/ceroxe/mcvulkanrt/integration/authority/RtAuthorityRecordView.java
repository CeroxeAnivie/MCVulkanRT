package top.ceroxe.mcvulkanrt.integration.authority;

/**
 * Immutable cold-path view of one registry record.
 *
 * @param ownerGeneration Chunk generation for Section/BE records, otherwise zero
 * @param spatialKey current entity Section key, otherwise the record key
 * @param typeId entity/BE registry type, otherwise {@code -1}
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
        boolean empty,
        long lastMutationSequence
) {
}
