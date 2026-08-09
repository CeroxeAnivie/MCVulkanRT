package top.ceroxe.mcvulkanrt.integration.authority;

/** Generates correctly ordered primitive events without bypassing the G2 schema. */
final class RtAuthorityRegistryTestDriver {
    private final RtAuthorityRegistry registry;
    private long sequence;

    RtAuthorityRegistryTestDriver(RtAuthorityRegistry registry) {
        this.registry = registry;
    }

    void level(boolean active) {
        event(McAuthorityEventType.LEVEL_CHANGED, active ? 1 : 0, 0L, 0L, 0L, 0L, 0L);
    }

    void chunk(McAuthorityEventType type, long chunkKey) {
        event(type, 0, chunkKey, 0L,
                type == McAuthorityEventType.CHUNK_PACKET_APPLIED ? ++ticket : 0L,
                0L, 0L);
    }

    void section(long sectionKey, boolean claimedEmpty) {
        event(
                McAuthorityEventType.SECTION_EMPTINESS_HINT,
                0,
                sectionKey,
                claimedEmpty ? 1L : 0L,
                0L, 0L, 0L
        );
    }

    void entityStart(int id, int typeId, long sectionKey, long uuidMost, long uuidLeast) {
        event(
                McAuthorityEventType.ENTITY_TRACKING_STARTED,
                0,
                id,
                sectionKey,
                typeId,
                uuidMost,
                uuidLeast
        );
    }

    void entityEnd(int id, long sectionKey, long uuidMost, long uuidLeast) {
        event(
                McAuthorityEventType.ENTITY_TRACKING_ENDED,
                0,
                id,
                sectionKey,
                0L,
                uuidMost,
                uuidLeast
        );
    }

    void entityMove(int id, long sectionKey, long uuidMost, long uuidLeast) {
        event(
                McAuthorityEventType.ENTITY_SECTION_CHANGED,
                0,
                id,
                sectionKey,
                uuidMost,
                uuidLeast,
                0L
        );
    }

    void blockEntity(McAuthorityEventType type, long blockPos, int typeId) {
        event(type, 0, blockPos, typeId, 0L, 0L, 0L);
    }

    void stageChunk(McAuthorityEventType type, long chunkKey) {
        emit(type, 0, chunkKey, 0L,
                type == McAuthorityEventType.CHUNK_PACKET_APPLIED ? ++ticket : 0L,
                0L, 0L);
    }

    void stageBlockEntity(McAuthorityEventType type, long blockPos, int typeId) {
        emit(type, 0, blockPos, typeId, 0L, 0L, 0L);
    }

    void reconcileAll() {
        while (registry.pendingReconciliations() != 0) {
            registry.reconcilePending(Integer.MAX_VALUE);
        }
        while (registry.pendingContentEvents() != 0) {
            registry.processPendingContentEvents(Integer.MAX_VALUE, Long.MAX_VALUE);
        }
    }

    long nextSequence() {
        return sequence;
    }

    private long ticket;

    private void event(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2
    ) {
        emit(type, flags, subject, secondary, payload0, payload1, payload2);
        reconcileAll();
    }

    private void emit(
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2
    ) {
        registry.accept(
                sequence++,
                System.nanoTime(),
                Thread.currentThread().threadId(),
                type.id(),
                flags,
                subject,
                secondary,
                payload0,
                payload1,
                payload2,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
