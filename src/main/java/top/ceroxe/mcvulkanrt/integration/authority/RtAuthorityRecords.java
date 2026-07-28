package top.ceroxe.mcvulkanrt.integration.authority;

/** Package-private mutable records; no record retains a live Minecraft object. */
final class RtChunkRecord {
    final long chunkKey;
    long levelEpoch;
    long generation;
    long lastMutationSequence;
    int minimumSectionY;
    int sectionCount;
    boolean awaitingInitialPacket;
    long expectedLightTicket;
    long stagedLightTicket;
    long committedLightTicket;
    long lightCommitSerial;
    long retiredGeneration;
    RtChunkRecord previousRetiring;
    RtChunkRecord nextRetiring;
    RtAuthorityRecordState state;
    RtChunkRecord(long chunkKey) {
        this.chunkKey = chunkKey;
    }
}

final class RtSectionRecord {
    final long sectionKey;
    long levelEpoch;
    long generation;
    long chunkGeneration;
    long lastMutationSequence;
    long geometryInputRevision;
    long shadingInputRevision;
    long lightRevision;
    long biomeTintRevision;
    long retiredGeneration;
    RtSectionRecord previousRetiring;
    RtSectionRecord nextRetiring;
    RtSectionRecord previousActive;
    RtSectionRecord nextActive;
    boolean empty;
    /** Sticky only within one membership generation; protects non-empty-to-empty removals. */
    boolean everNonEmpty;
    RtAuthorityRecordState state;

    RtSectionRecord(long sectionKey) {
        this.sectionKey = sectionKey;
    }
}

final class RtEntityRecord {
    final int entityId;
    long levelEpoch;
    long generation;
    long sectionKey;
    long uuidMost;
    long uuidLeast;
    long lastMutationSequence;
    int typeId;
    long retiredGeneration;
    RtEntityRecord previousRetiring;
    RtEntityRecord nextRetiring;
    RtAuthorityRecordState state;

    RtEntityRecord(int entityId) {
        this.entityId = entityId;
    }
}

final class RtBlockEntityRecord {
    final long blockPos;
    long levelEpoch;
    long generation;
    long chunkGeneration;
    long lastMutationSequence;
    int typeId;
    boolean awaitingAddConfirmation;
    long retiredGeneration;
    RtBlockEntityRecord previousRetiring;
    RtBlockEntityRecord nextRetiring;
    RtAuthorityRecordState state;

    RtBlockEntityRecord(long blockPos) {
        this.blockPos = blockPos;
    }
}
