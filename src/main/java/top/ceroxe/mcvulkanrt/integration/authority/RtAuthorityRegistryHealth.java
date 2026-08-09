package top.ceroxe.mcvulkanrt.integration.authority;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Shared fail-closed counters. Mutated only by the registry owner thread. */
final class RtAuthorityRegistryHealth {
    long staleEvents;
    long nonMonotonicSequenceStaleEvents;
    long inactiveLevelStaleEvents;
    long entityTrackingEndStaleEvents;
    long entitySectionStaleEvents;
    long blockEntityWithoutChunkStaleEvents;
    long invalidEvents;
    final AtomicLong wrongThreadEvents = new AtomicLong();
    final AtomicReference<RtAuthorityFailure> firstFailure = new AtomicReference<>();
    long capacityRejections;
    long reconciliationFailures;
    long retirementAcknowledgements;
    long staleRetirementAcknowledgements;
    long retirementReclamationTokens;
    long retirementReclaimedRecords;
    long chunkRefreshes;
    long chunkReplacements;
    long entityReplacements;
    long entitySectionMoves;
    long blockEntityReplacements;
    long coalescedChunkPacketEvents;
    private long currentSequence = -1L;
    private int currentEventType;
    private long currentSubject;
    private long currentLevelEpoch;
    RtAuthorityStaleReason firstStaleReason = RtAuthorityStaleReason.NONE;
    long firstStaleSequence = -1L;
    int firstStaleEventType;
    long firstStaleSubject;

    void beginEvent(long sequence, int eventType, long subject, long levelEpoch) {
        currentSequence = sequence;
        currentEventType = eventType;
        currentSubject = subject;
        currentLevelEpoch = levelEpoch;
    }

    void stale(RtAuthorityStaleReason reason) {
        if (reason == null || reason == RtAuthorityStaleReason.NONE) {
            throw new IllegalArgumentException("stale reason must identify a mismatch");
        }
        staleEvents++;
        switch (reason) {
            case NON_MONOTONIC_SEQUENCE -> nonMonotonicSequenceStaleEvents++;
            case INACTIVE_LEVEL -> inactiveLevelStaleEvents++;
            case ENTITY_TRACKING_END_MISMATCH -> entityTrackingEndStaleEvents++;
            case ENTITY_SECTION_MISMATCH -> entitySectionStaleEvents++;
            case BLOCK_ENTITY_WITHOUT_CHUNK -> blockEntityWithoutChunkStaleEvents++;
            case NONE -> throw new IllegalArgumentException("stale reason must not be NONE");
        }
        if (firstStaleReason == RtAuthorityStaleReason.NONE) {
            firstStaleReason = reason;
            firstStaleSequence = currentSequence;
            firstStaleEventType = currentEventType;
            firstStaleSubject = currentSubject;
        }
    }

    void failInvalid() {
        invalidEvents++;
        capture(RtAuthorityFailureCode.INVALID_EVENT, 0L, 0L);
    }

    void failWrongThread(
            long expectedThread,
            long actualThread,
            long sequence,
            int eventType,
            long subject,
            long levelEpoch
    ) {
        wrongThreadEvents.incrementAndGet();
        firstFailure.compareAndSet(null, new RtAuthorityFailure(
                RtAuthorityFailureCode.WRONG_THREAD,
                sequence,
                eventType,
                subject,
                levelEpoch,
                expectedThread,
                actualThread
        ));
    }

    void failCapacity(long maximum, long attemptedSize) {
        capacityRejections++;
        capture(RtAuthorityFailureCode.CAPACITY_EXHAUSTED, maximum, attemptedSize);
    }

    void failReconciliation() {
        reconciliationFailures++;
        capture(RtAuthorityFailureCode.FINAL_STATE_RECONCILIATION, 0L, 0L);
    }

    boolean failed() {
        return invalidEvents != 0L || wrongThreadEvents.getAcquire() != 0L
                || capacityRejections != 0L || reconciliationFailures != 0L;
    }

    private void capture(RtAuthorityFailureCode code, long expected, long actual) {
        firstFailure.compareAndSet(null, new RtAuthorityFailure(
                code,
                currentSequence,
                currentEventType,
                currentSubject,
                currentLevelEpoch,
                expected,
                actual
        ));
    }
}
