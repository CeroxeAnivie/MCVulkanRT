package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotAuthority;

import java.util.Objects;

/**
 * G3 single-writer authority registry.
 *
 * <p>Only stable primitive keys cross the G2 boundary. Lossy Chunk/Section/BE hints are
 * reconciled against the current Minecraft owner state before mutating records. Entity
 * tracking callbacks are already owner boundaries and carry UUID bits to reject same-ID
 * stale end/move events without relying on Java object identity.</p>
 */
public final class RtAuthorityRegistry
        implements McAuthorityEventConsumer, RtAuthorityReconciliationQueue.Handler,
        RtMembershipLifecycle, RtSnapshotAuthority {
    static final int MAX_RECONCILIATION_WORK_PER_TICK = 1 << 12;
    static final long MAX_RECONCILIATION_NANOS_PER_TICK = 500_000L;
    static final int MAX_CONTENT_WORK_PER_TICK = 1 << 12;
    static final long MAX_CONTENT_NANOS_PER_TICK = 500_000L;
    static final int MAX_RETIREMENT_MAINTENANCE_PER_TICK = 1 << 14;
    private static final long UNBOUND_THREAD = 0L;
    private static final long NO_SEQUENCE = -1L;

    private final RtAuthorityGenerationClock generations = new RtAuthorityGenerationClock();
    private final RtAuthorityRegistryHealth health = new RtAuthorityRegistryHealth();
    private final boolean contentEnabled;
    private final RtAuthorityLatencyHistogram reconciliationLatency =
            new RtAuthorityLatencyHistogram();
    private final RtChunkMembershipIndex chunks;
    private final RtEntityMembershipIndex entities;
    private final RtAuthorityReconciliationQueue reconciliation;
    private final RtContentEventBuffer contentEvents;
    private final RtPendingContentOwnerLedger pendingContentOwners;
    private final RtReadySectionQueue readySections;
    private final RtContentDependencyTracker content;
    private RtSectionRetirementGate sectionRetirementGate = RtSectionRetirementGate.IMMEDIATE;
    private RtActorStateLifecycle actorStateLifecycle = RtActorStateLifecycle.NOOP;
    private long ownerThreadId = UNBOUND_THREAD;
    private long lastEventSequence = NO_SEQUENCE;
    private long levelEpoch;
    private long acceptedMembershipEvents;
    private long ignoredNonMembershipEvents;
    private long worldTransitions;
    private long reconciliationPasses;
    private long reconciliationWork;
    private long maximumReconciliationWork;
    private long maximumReconciliationNanos;
    private long secondMaximumReconciliationNanos;
    private int maximumContentDebt;
    private int maximumRetirementReclamationDebt;
    private boolean levelActive;

    RtAuthorityRegistry(RtAuthorityWorldView worldView) {
        this(worldView, RtAuthorityRegistryLimits.PRODUCTION, true);
    }

    RtAuthorityRegistry(RtAuthorityWorldView worldView, RtAuthorityRegistryLimits limits) {
        this(worldView, limits, true);
    }

    static RtAuthorityRegistry membershipOnly(RtAuthorityWorldView worldView) {
        return new RtAuthorityRegistry(worldView, RtAuthorityRegistryLimits.PRODUCTION, false);
    }

    private RtAuthorityRegistry(
            RtAuthorityWorldView worldView,
            RtAuthorityRegistryLimits limits,
            boolean contentEnabled
    ) {
        Objects.requireNonNull(worldView, "worldView");
        Objects.requireNonNull(limits, "limits");
        this.contentEnabled = contentEnabled;
        this.chunks = new RtChunkMembershipIndex(generations, health, worldView, this, limits);
        this.entities = new RtEntityMembershipIndex(generations, health, this, limits.entities());
        this.reconciliation = new RtAuthorityReconciliationQueue(health, limits);
        this.readySections = contentEnabled ? new RtReadySectionQueue(limits.sections()) : null;
        this.content = contentEnabled
                ? new RtContentDependencyTracker(chunks, health, readySections)
                : null;
        this.contentEvents = contentEnabled ? new RtContentEventBuffer() : null;
        this.pendingContentOwners = contentEnabled ? new RtPendingContentOwnerLedger() : null;
    }

    void installSectionRetirementGate(RtSectionRetirementGate gate) {
        Objects.requireNonNull(gate, "gate");
        if (sectionRetirementGate != RtSectionRetirementGate.IMMEDIATE) {
            throw new IllegalStateException("Section retirement gate was installed twice");
        }
        sectionRetirementGate = gate;
    }

    void installActorStateLifecycle(RtActorStateLifecycle lifecycle) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        if (actorStateLifecycle != RtActorStateLifecycle.NOOP) {
            throw new IllegalStateException("Actor state lifecycle was installed twice");
        }
        actorStateLifecycle = lifecycle;
    }

    @Override
    public void accept(
            long sequence,
            long monotonicNanos,
            long producerThreadId,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        long currentThreadId = Thread.currentThread().threadId();
        if (ownerThreadId == UNBOUND_THREAD) ownerThreadId = currentThreadId;
        if (ownerThreadId != currentThreadId) {
            health.failWrongThread(
                    ownerThreadId, currentThreadId, sequence, eventType, subject, levelEpoch
            );
            return;
        }
        health.beginEvent(sequence, eventType, subject, levelEpoch);
        if (sequence <= lastEventSequence) {
            health.stale(RtAuthorityStaleReason.NON_MONOTONIC_SEQUENCE);
            return;
        }
        lastEventSequence = sequence;

        McAuthorityEventType type = McAuthorityEventType.fromId(eventType);
        if (type == null) {
            health.failInvalid();
            return;
        }
        if (type == McAuthorityEventType.LEVEL_CHANGED) {
            transitionLevel(flags);
            return;
        }
        boolean membershipEvent = RtAuthorityEventRouting.isMembership(type);
        boolean contentEvent = RtAuthorityEventRouting.isContent(type);
        if (!membershipEvent && !contentEvent) {
            ignoredNonMembershipEvents++;
            return;
        }
        boolean processGlobalEvent = type == McAuthorityEventType.MODEL_RESOURCES_RELOADED
                || type == McAuthorityEventType.RENDER_CONFIG_INVALIDATED;
        if (!levelActive && !processGlobalEvent) {
            // Correctly ordered callbacks from the retired world are stale, not malformed.
            health.stale(RtAuthorityStaleReason.INACTIVE_LEVEL);
            return;
        }

        try {
            if (membershipEvent) {
                acceptedMembershipEvents++;
                switch (type) {
                    case CHUNK_ADD_HINT, CHUNK_REMOVED, CHUNK_PACKET_APPLIED ->
                            reconciliation.stageChunk(type, subject, sequence);
                    case SECTION_EMPTINESS_HINT ->
                            reconciliation.stageSection(subject, sequence);
                    case ENTITY_TRACKING_STARTED -> entities.trackingStarted(
                            exactEntityId(subject), exactTypeId(payload0), secondary,
                            payload1, payload2, levelEpoch, sequence
                    );
                    case ENTITY_TRACKING_ENDED -> entities.trackingEnded(
                            exactEntityId(subject), payload1, payload2, levelEpoch, sequence
                    );
                    case ENTITY_SECTION_CHANGED -> entities.sectionChanged(
                            exactEntityId(subject), secondary, payload0, payload1, levelEpoch, sequence
                    );
                    case BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED ->
                            reconciliation.stageBlockEntity(type, subject, sequence);
                    default -> health.failInvalid();
                }
            }
            if (contentEvent && contentEnabled) {
                long capturedGeneration = RtAuthorityEventRouting.captureGeneration(
                        type, subject, chunks, reconciliation, levelEpoch
                );
                if (type == McAuthorityEventType.SECTION_LIGHT_DIRTY) {
                    content.stageSectionLightDirty(sequence, subject, capturedGeneration);
                    pendingContentOwners.offerSectionLight(subject);
                } else if (!contentEvents.offer(
                        sequence, eventType, flags, subject, secondary, payload0, payload1,
                        capturedGeneration
                )) {
                    health.failCapacity(
                            RtContentEventBuffer.DEFAULT_CAPACITY,
                            (long) RtContentEventBuffer.DEFAULT_CAPACITY + 1L
                    );
                } else {
                    pendingContentOwners.offer(type, subject);
                }
                updateMaximumContentDebt();
            } else if (contentEvent) {
                // G3 owns membership only. A later-stage content event is intentionally ignored
                // here so it cannot allocate or mutate a hidden G4 ledger.
                ignoredNonMembershipEvents++;
            }
        } catch (RuntimeException reconciliationFailure) {
            // An owner query or packed-coordinate decode failure must not crash Minecraft or
            // silently mutate a partial record set. The permanent gate failure is observable.
            health.failReconciliation();
        }
    }

    int reconcilePending(int workLimit) {
        return reconcilePending(workLimit, Long.MAX_VALUE);
    }

    int reconcilePending(int workLimit, long timeLimitNanos) {
        if (workLimit < 0) {
            throw new IllegalArgumentException("reconciliation work limit must be non-negative");
        }
        if (reconciliation.totalDebt() == 0 || workLimit == 0) return 0;
        long started = System.nanoTime();
        int work = 0;
        try {
            work = reconciliation.drain(this, workLimit, started, timeLimitNanos);
            return work;
        } catch (RuntimeException reconciliationFailure) {
            // The pending entry is already detached, so no debt or live object is leaked.
            // Remaining keys stay queued and the first structured failure remains available.
            health.failReconciliation();
            return work;
        } finally {
            long elapsed = System.nanoTime() - started;
            reconciliationLatency.record(elapsed);
            reconciliationPasses++;
            reconciliationWork += work;
            if (work > maximumReconciliationWork) maximumReconciliationWork = work;
            if (elapsed >= maximumReconciliationNanos) {
                secondMaximumReconciliationNanos = maximumReconciliationNanos;
                maximumReconciliationNanos = elapsed;
            } else if (elapsed > secondMaximumReconciliationNanos) {
                secondMaximumReconciliationNanos = elapsed;
            }
        }
    }

    int pendingReconciliations() {
        return reconciliation.totalDebt();
    }

    int pendingLifecycleDebt() {
        return chunks.retiringCount() + entities.retiringCount()
                + chunks.tombstoneCount() + entities.tombstoneCount()
                + chunks.reclamationDebt() + entities.reclamationDebt();
    }

    int processPendingContentEvents(int workLimit, long timeLimitNanos) {
        if (!contentEnabled) return 0;
        if (workLimit < 0) throw new IllegalArgumentException("content work limit must be non-negative");
        if (timeLimitNanos <= 0L) throw new IllegalArgumentException("content time limit must be positive");
        // G4 may consume only generations produced by a complete G3 reconciliation frontier.
        if (reconciliation.totalDebt() != 0 || workLimit == 0) return 0;
        long started = System.nanoTime();
        boolean fanoutCommitted = false;
        content.beginFanoutBatch();
        try {
            // Give already committed Section-light work bounded first service. A continuously
            // populated content FIFO must not starve an older vanilla light boundary.
            int work = content.flushCommittedSectionLights(
                    pendingContentOwners,
                    workLimit,
                    started,
                    timeLimitNanos
            );
            work += contentEvents.depth() == 0 || work >= workLimit
                    ? 0
                    : contentEvents.drain(this::acceptPendingContentEvent,
                    workLimit - work, started, timeLimitNanos);
            // A commit boundary is the ordering proof for all dirty Sections before it; the
            // FIFO may still contain later events, so requiring the whole queue to become empty
            // would strand an otherwise committed cold-start light set behind unrelated work.
            // flushCommittedSectionLights() still compares the boundary and latest staged
            // sequence, so a later dirty event remains deferred until its own boundary.
            work += content.flushCommittedSectionLights(
                    pendingContentOwners,
                    workLimit - work,
                    started,
                    timeLimitNanos
            );
            if (work < workLimit) work += content.processResourceInvalidations(workLimit - work);
            content.commitFanoutBatch();
            fanoutCommitted = true;
            return work;
        } catch (RuntimeException contentFailure) {
            health.failReconciliation();
            return 0;
        } finally {
            if (!fanoutCommitted) content.discardFanoutBatch();
        }
    }

    private void acceptPendingContentEvent(
            long sequence,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long capturedGeneration
    ) {
        McAuthorityEventType type = McAuthorityEventType.fromId(eventType);
        if (type == null) {
            health.failInvalid();
            return;
        }
        try {
            content.accept(
                    sequence, eventType, flags, subject, secondary,
                    payload0, payload1, capturedGeneration
            );
        } finally {
            pendingContentOwners.complete(type, subject);
        }
    }

    int pendingContentEvents() {
        if (!contentEnabled) return 0;
        return contentEvents.depth() + content.pendingSectionLights()
                + (content.resourceInvalidationPending() ? 1 : 0);
    }

    /** Exact owner-local G4 barrier used by G7 preflight/capture validation. */
    boolean snapshotAdmissionBlocked(long sectionKey) {
        if (!contentEnabled) return true;
        return reconciliation.hasChunkDebt(ChunkPos.pack(
                        SectionPos.x(sectionKey), SectionPos.z(sectionKey)
                ))
                || pendingContentOwners.blocks(sectionKey)
                || !sectionContentReady(sectionKey);
    }

    boolean sectionPresent(long sectionKey) {
        return chunks.activeSection(sectionKey, levelEpoch) != null;
    }

    private boolean sectionContentReady(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        return section != null && RtContentReadiness.ready(section, chunks, levelEpoch);
    }

    long pollReadySection() {
        return readySections == null ? 0L : readySections.poll();
    }

    long pollReadySectionSkippingAuthorityBlocked(int scanLimit) {
        return readySections == null ? RtReadySectionQueue.EMPTY
                : readySections.pollSkippingAuthorityBlocked(this, scanLimit);
    }

    long pollPreferredReadySection(long sectionKey) {
        return readySections == null ? 0L : readySections.pollPreferred(sectionKey);
    }

    boolean requeueReadySection(long sectionKey) {
        return readySections != null && readySections.offer(sectionKey);
    }

    int readySectionDebt() {
        return readySections == null ? 0 : readySections.size();
    }

    int maximumReadySectionDebt() {
        return readySections == null ? 0 : readySections.maximumSize();
    }

    long readySectionBackpressure() {
        return readySections == null ? 0L : readySections.backpressure();
    }

    int readySectionCapacity() {
        return readySections == null ? 0 : readySections.capacity();
    }

    boolean matchesActiveSectionGeneration(
            long sectionKey,
            long expectedLevelEpoch,
            long expectedGeneration
    ) {
        RtSectionRecord section = chunks.activeSection(sectionKey, expectedLevelEpoch);
        return section != null && section.generation == expectedGeneration;
    }

    boolean matchesBlockedSectionRevision(
            long sectionKey,
            long expectedLevelEpoch,
            long expectedRecordGeneration,
            long expectedGeometryInputRevision,
            long expectedAssetResourceGeneration,
            long expectedRenderConfigEpoch
    ) {
        return contentEnabled && content.matchesBlockedSectionRevision(
                sectionKey, expectedLevelEpoch, expectedRecordGeneration,
                expectedGeometryInputRevision, expectedAssetResourceGeneration,
                expectedRenderConfigEpoch
        );
    }

    boolean matchesAssetBuild(
            long sectionKey,
            long expectedLevelEpoch,
            long expectedRecordGeneration,
            long expectedOwnerGeneration,
            long expectedLastMutationSequence,
            RtDependencyStamp dependencyStamp
    ) {
        // Validation is exact per Section (27-neighbor vector plus resource epochs). A different
        // Section may still have queued G3/G4 work; that unrelated global debt must not invalidate
        // an otherwise current build or starve camera-priority cold-start admission.
        return contentEnabled && !snapshotAdmissionBlocked(sectionKey)
                && content.matchesAssetBuild(
                sectionKey, expectedLevelEpoch, expectedRecordGeneration,
                expectedOwnerGeneration, expectedLastMutationSequence, dependencyStamp
        );
    }

    int confirmPendingRetirements(int limit) {
        if (limit < 0) throw new IllegalArgumentException("retirement limit must be non-negative");
        if (ownerThreadId == UNBOUND_THREAD) return 0;
        if (!onOwnerThread()) {
            health.failWrongThread(
                    ownerThreadId, Thread.currentThread().threadId(), lastEventSequence,
                    -101, 0L, levelEpoch
            );
            return 0;
        }
        // Confirmation is a global ownership barrier: no G3 reconciliation entry or G4 content
        // entry may still refer to the retiring generation. Checking only content events loses
        // retirement debt when a replacement arrives while an older Chunk reconciliation is
        // queued, which is the ABA/resource-leak failure this gate is meant to prevent.
        if (limit == 0 || reconciliation.totalDebt() != 0 || pendingContentEvents() != 0
                || (contentEnabled && content.pendingPacketFrontiers() != 0)) return 0;
        int confirmed = chunks.confirmRetirements(limit);
        if (confirmed < limit) confirmed += entities.confirmRetirements(limit - confirmed);
        health.retirementAcknowledgements += confirmed;
        updateMaximumRetirementReclamationDebt();
        return confirmed;
    }

    int reclaimAcknowledgedRetirements(int limit) {
        if (limit < 0) throw new IllegalArgumentException("reclamation limit must be non-negative");
        if (ownerThreadId == UNBOUND_THREAD) return 0;
        if (!onOwnerThread()) {
            health.failWrongThread(
                    ownerThreadId, Thread.currentThread().threadId(), lastEventSequence,
                    -102, 0L, levelEpoch
            );
            return 0;
        }
        if (limit == 0) return 0;
        int tombstonesBefore = chunks.tombstoneCount() + entities.tombstoneCount();
        int processed = chunks.reclaimAcknowledgedTombstones(limit);
        if (processed < limit) {
            processed += entities.reclaimAcknowledgedTombstones(limit - processed);
        }
        int tombstonesAfter = chunks.tombstoneCount() + entities.tombstoneCount();
        health.retirementReclamationTokens += processed;
        health.retirementReclaimedRecords += tombstonesBefore - tombstonesAfter;
        return processed;
    }

    @Override
    public int reconcileChunk(long key, byte flags, int packetCount, long sequence) {
        int work = 1;
        int packetFrontierReservation = -1;
        boolean packetFrontierCommitted = false;
        if (contentEnabled && packetCount > 0) {
            health.beginEvent(sequence, McAuthorityEventType.CHUNK_PACKET_APPLIED.id(), key, levelEpoch);
            packetFrontierReservation = content.reservePacketFrontier();
            if (packetFrontierReservation < 0) return work;
        }
        try {
            if ((flags & RtAuthorityReconciliationQueue.SAW_REMOVE) != 0) {
                health.beginEvent(sequence, McAuthorityEventType.CHUNK_REMOVED.id(), key, levelEpoch);
                work = Math.max(work, chunks.reconcileChunk(
                        McAuthorityEventType.CHUNK_REMOVED, key, levelEpoch, sequence
                ));
            }
            if ((flags & RtAuthorityReconciliationQueue.SAW_ADD) != 0) {
                health.beginEvent(sequence, McAuthorityEventType.CHUNK_ADD_HINT.id(), key, levelEpoch);
                work = Math.max(work, chunks.reconcileChunk(
                        McAuthorityEventType.CHUNK_ADD_HINT, key, levelEpoch, sequence
                ));
            }
            if (packetCount > 0) {
                health.beginEvent(sequence, McAuthorityEventType.CHUNK_PACKET_APPLIED.id(), key, levelEpoch);
                for (int packet = 0; packet < packetCount; packet++) {
                    work = Math.max(work, chunks.reconcileChunk(
                            McAuthorityEventType.CHUNK_PACKET_APPLIED, key, levelEpoch, sequence
                    ));
                }
                RtChunkRecord current = chunks.activeChunk(key, levelEpoch);
                if (contentEnabled) {
                    content.commitPacketFrontier(
                            packetFrontierReservation,
                            key,
                            packetCount,
                            current == null ? 0L : current.generation
                    );
                }
                packetFrontierCommitted = true;
                if (packetCount > 1) health.coalescedChunkPacketEvents += packetCount - 1L;
            }
            return work;
        } finally {
            if (contentEnabled && packetFrontierReservation >= 0 && !packetFrontierCommitted) {
                content.cancelPacketFrontier(packetFrontierReservation);
            }
        }
    }

    @Override
    public void reconcileSection(long key, long sequence) {
        health.beginEvent(sequence, McAuthorityEventType.SECTION_EMPTINESS_HINT.id(), key, levelEpoch);
        chunks.reconcileSection(key, levelEpoch, sequence);
    }

    @Override
    public boolean reconcileBlockEntity(long key, byte flags, long sequence) {
        boolean sawAdd = (flags & RtAuthorityReconciliationQueue.SAW_ADD) != 0;
        if (!chunks.hasActiveBlockEntityOwner(key, levelEpoch)) {
            // Fabric LOAD is allowed to lead CHUNK_LOAD. Keep only ADD-bearing work in the
            // original bounded/coalescing owner. A later REMOVE cancels a not-yet-published
            // admission, while a standalone remove without an owner remains precisely stale.
            if ((flags & RtAuthorityReconciliationQueue.LATEST_ADD) != 0) return false;
            if (sawAdd && (flags & RtAuthorityReconciliationQueue.SAW_REMOVE) != 0) return true;
            health.beginEvent(sequence, McAuthorityEventType.BLOCK_ENTITY_REMOVED.id(), key, levelEpoch);
            health.stale(RtAuthorityStaleReason.BLOCK_ENTITY_WITHOUT_CHUNK);
            return true;
        }
        if ((flags & RtAuthorityReconciliationQueue.SAW_REMOVE) != 0) {
            health.beginEvent(sequence, McAuthorityEventType.BLOCK_ENTITY_REMOVED.id(), key, levelEpoch);
            chunks.reconcileBlockEntity(
                    McAuthorityEventType.BLOCK_ENTITY_REMOVED, key, levelEpoch, sequence
            );
        }
        if ((flags & RtAuthorityReconciliationQueue.SAW_ADD) != 0) {
            health.beginEvent(sequence, McAuthorityEventType.BLOCK_ENTITY_ADDED.id(), key, levelEpoch);
            chunks.reconcileBlockEntity(
                    McAuthorityEventType.BLOCK_ENTITY_ADDED, key, levelEpoch, sequence
            );
        }
        return true;
    }

    @Override
    public void expireBlockEntityWithoutChunk(long key, byte flags, long sequence) {
        int eventType = (flags & RtAuthorityReconciliationQueue.SAW_ADD) != 0
                ? McAuthorityEventType.BLOCK_ENTITY_ADDED.id()
                : McAuthorityEventType.BLOCK_ENTITY_REMOVED.id();
        health.beginEvent(sequence, eventType, key, levelEpoch);
        health.stale(RtAuthorityStaleReason.BLOCK_ENTITY_WITHOUT_CHUNK);
    }

    /**
     * Completes host retirement only for the exact epoch/generation still awaiting it.
     * Re-add before acknowledgement makes the old acknowledgement stale by construction.
     */
    public boolean completeRetirement(
            RtAuthorityRecordKind kind,
            long key,
            long expectedLevelEpoch,
            long expectedGeneration
    ) {
        Objects.requireNonNull(kind, "kind");
        if (!onOwnerThread()) {
            health.failWrongThread(
                    ownerThreadId,
                    Thread.currentThread().threadId(),
                    lastEventSequence,
                    -kind.ordinal() - 1,
                    key,
                    levelEpoch
            );
            health.staleRetirementAcknowledgements++;
            return false;
        }
        if (expectedLevelEpoch != levelEpoch) {
            health.staleRetirementAcknowledgements++;
            return false;
        }
        boolean completed = kind == RtAuthorityRecordKind.ENTITY
                ? entities.acknowledge(key, expectedLevelEpoch, expectedGeneration)
                : chunks.acknowledge(kind, key, expectedLevelEpoch, expectedGeneration);
        if (completed) {
            health.retirementAcknowledgements++;
            updateMaximumRetirementReclamationDebt();
        } else {
            health.staleRetirementAcknowledgements++;
        }
        return completed;
    }

    @Override
    public void generationSuperseded(
            RtAuthorityRecordKind kind,
            long key,
            long expectedLevelEpoch,
            long generation
    ) {
        if (contentEnabled && !content.releaseMembership(
                kind, key, expectedLevelEpoch, generation, pendingContentOwners
        )) {
            health.failReconciliation();
        }
        actorStateLifecycle.generationSuperseded(kind, key, expectedLevelEpoch, generation);
    }

    @Override
    public boolean releaseRetirement(
            RtAuthorityRecordKind kind,
            long key,
            long expectedLevelEpoch,
            long retiredGeneration,
            long retirementGeneration
    ) {
        if (retirementGeneration <= retiredGeneration) {
            health.failReconciliation();
            return false;
        }
        if (kind == RtAuthorityRecordKind.SECTION
                && !sectionRetirementGate.release(key, expectedLevelEpoch, retiredGeneration)) {
            return false;
        }
        if (contentEnabled && !content.releaseMembership(
                kind, key, expectedLevelEpoch, retiredGeneration, pendingContentOwners
        )) {
            health.failReconciliation();
            return false;
        }
        return true;
    }

    /** Cold-path lookup used by G4 task-stamp validation and host tests. */
    public RtAuthorityRecordView recordView(RtAuthorityRecordKind kind, long key) {
        Objects.requireNonNull(kind, "kind");
        return kind == RtAuthorityRecordKind.ENTITY
                ? entities.view(key)
                : chunks.view(kind, key);
    }

    public boolean isCurrent(
            RtAuthorityRecordKind kind,
            long key,
            long expectedLevelEpoch,
            long expectedGeneration
    ) {
        RtAuthorityRecordView view = recordView(kind, key);
        return view != null && view.state() == RtAuthorityRecordState.ACTIVE
                && view.levelEpoch() == expectedLevelEpoch
                && view.generation() == expectedGeneration;
    }

    /** Allocation-free G11 lookup; identity mismatch is treated as no active generation. */
    long activeActorGeneration(
            RtAuthorityRecordKind kind,
            long key,
            int typeId,
            long uuidMost,
            long uuidLeast
    ) {
        Objects.requireNonNull(kind, "kind");
        return switch (kind) {
            case ENTITY -> key >= 0L && key <= Integer.MAX_VALUE
                    ? entities.activeGeneration((int) key, typeId, uuidMost, uuidLeast) : 0L;
            case BLOCK_ENTITY -> chunks.activeBlockEntityGeneration(key, typeId);
            default -> 0L;
        };
    }

    public RtChunkContentView chunkContentView(long chunkKey) {
        return contentEnabled ? content.chunkView(chunkKey) : null;
    }

    public RtSectionContentView sectionContentView(long sectionKey) {
        return contentEnabled ? content.sectionView(sectionKey) : null;
    }

    /** Allocation-free state read used by the bounded G12 camera-region readiness probe. */
    boolean readSectionRegionState(
            long sectionKey,
            long expectedLevelEpoch,
            RtSectionRegionState target
    ) {
        Objects.requireNonNull(target, "target");
        RtSectionRecord section = chunks.activeSection(sectionKey, expectedLevelEpoch);
        if (section == null) {
            target.clear();
            return false;
        }
        target.present = true;
        target.empty = section.empty;
        target.ready = RtContentReadiness.ready(section, chunks, expectedLevelEpoch);
        target.levelEpoch = section.levelEpoch;
        target.recordGeneration = section.generation;
        target.chunkGeneration = section.chunkGeneration;
        target.geometryInputRevision = section.geometryInputRevision;
        target.shadingInputRevision = section.shadingInputRevision;
        target.lightRevision = section.lightRevision;
        target.biomeTintRevision = section.biomeTintRevision;
        return true;
    }

    @Override
    public void preflightSectionAuthority(
            long sectionKey,
            top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight result
    ) {
        Objects.requireNonNull(result, "result");
        result.reset(sectionKey);
        // The preflight predicate is Section-local. Outstanding G3/G4 events for other Sections
        // are handled by the immutable dependency stamp and the exact completion validation.
        if (contentEnabled) {
            content.preflightSection(sectionKey, snapshotAdmissionBlocked(sectionKey), result);
        }
    }

    public RtDependencyStamp captureDependencyStamp(long centerSectionKey) {
        if (snapshotAdmissionBlocked(centerSectionKey)) {
            if (contentEnabled) content.rejectStampCapture();
            return null;
        }
        return contentEnabled ? content.captureStamp(centerSectionKey) : null;
    }

    @Override
    public boolean snapshotAdmissionBlocked() {
        return !contentEnabled || reconciliation.totalDebt() != 0 || pendingContentEvents() != 0
                || content.pendingPacketFrontiers() != 0;
    }

    public boolean validateDependencyStamp(RtDependencyStamp stamp) {
        return contentEnabled && content.validateStamp(stamp);
    }

    public RtContentTrackerSnapshot contentSnapshot() {
        if (!contentEnabled) return null;
        return content.snapshot(
                pendingContentEvents(),
                maximumContentDebt,
                contentEvents.depth(),
                contentEvents.maximumDepth()
        );
    }

    public RtAuthorityRegistrySnapshot snapshot() {
        int retiring = chunks.retiringCount() + entities.retiringCount();
        int tombstones = chunks.tombstoneCount() + entities.tombstoneCount();
        return new RtAuthorityRegistrySnapshot(
                levelEpoch,
                levelActive,
                ownerThreadId,
                lastEventSequence,
                generations.last(),
                acceptedMembershipEvents,
                ignoredNonMembershipEvents,
                health.staleEvents,
                health.nonMonotonicSequenceStaleEvents,
                health.inactiveLevelStaleEvents,
                health.entityTrackingEndStaleEvents,
                health.entitySectionStaleEvents,
                health.blockEntityWithoutChunkStaleEvents,
                health.firstStaleReason,
                health.firstStaleSequence,
                health.firstStaleEventType,
                health.firstStaleSubject,
                health.invalidEvents,
                health.wrongThreadEvents.getAcquire(),
                health.capacityRejections,
                health.reconciliationFailures,
                health.retirementAcknowledgements,
                health.staleRetirementAcknowledgements,
                health.retirementReclamationTokens,
                health.retirementReclaimedRecords,
                worldTransitions,
                health.chunkRefreshes,
                health.chunkReplacements,
                health.entityReplacements,
                health.entitySectionMoves,
                health.blockEntityReplacements,
                health.coalescedChunkPacketEvents,
                reconciliationPasses,
                reconciliationWork,
                maximumReconciliationWork,
                maximumReconciliationNanos,
                secondMaximumReconciliationNanos,
                reconciliationLatency.percentileUpperBoundNanos(95),
                reconciliation.chunkDebt(),
                reconciliation.sectionDebt(),
                reconciliation.blockEntityDebt(),
                reconciliation.maximumChunkDebt(),
                reconciliation.maximumSectionDebt(),
                reconciliation.maximumBlockEntityDebt(),
                reconciliation.maximumTotalDebt(),
                reconciliation.blockEntityOwnerWaitAttempts(),
                reconciliation.blockEntityOwnerRecoveries(),
                reconciliation.blockEntityOwnerExpirations(),
                reconciliation.maximumBlockEntityOwnerDeferrals(),
                chunks.chunkSize(),
                chunks.activeChunks(),
                chunks.sectionSize(),
                chunks.activeSections(),
                entities.size(),
                entities.activeCount(),
                chunks.blockEntitySize(),
                chunks.activeBlockEntities(),
                retiring,
                tombstones,
                chunks.reclamationDebt() + entities.reclamationDebt(),
                maximumRetirementReclamationDebt,
                health.firstFailure.getAcquire(),
                health.failed()
        );
    }

    boolean gateFailed() {
        return health.failed();
    }

    long levelEpoch() {
        return levelEpoch;
    }

    boolean levelActive() {
        return levelActive;
    }

    long worldTransitions() {
        return worldTransitions;
    }

    void shutdown() {
        if (ownerThreadId == UNBOUND_THREAD) ownerThreadId = Thread.currentThread().threadId();
        if (!onOwnerThread()) {
            health.failWrongThread(
                    ownerThreadId, Thread.currentThread().threadId(), lastEventSequence,
                    -103, 0L, levelEpoch
            );
            return;
        }
        transitionLevel(0);
    }

    /**
     * Clears registry-owned storage after the JVM has stopped Minecraft event producers. This is
     * deliberately separate from {@link #shutdown()}: no event is reconciled or admitted on the
     * shutdown-hook thread, so the normal single-owner contract remains strict during runtime.
     */
    void shutdownFromShutdownHook() {
        transitionLevel(0);
    }

    private void transitionLevel(int flags) {
        if (flags != 0 && flags != 1) {
            health.failInvalid();
            return;
        }
        if (levelEpoch == Long.MAX_VALUE) {
            health.failInvalid();
            return;
        }
        levelEpoch++;
        levelActive = flags == 1;
        worldTransitions++;
        // Old records need no cross-epoch tombstone retention: every consumer stamp includes
        // levelEpoch, while clearing here bounds memory across repeated server/dimension joins.
        chunks.reset();
        entities.reset();
        reconciliation.clear();
        if (!contentEnabled) return;
        contentEvents.clear();
        pendingContentOwners.clear();
        content.reset(levelEpoch);
    }

    private boolean onOwnerThread() {
        return ownerThreadId != UNBOUND_THREAD && ownerThreadId == Thread.currentThread().threadId();
    }

    private void updateMaximumContentDebt() {
        int debt = pendingContentEvents();
        if (debt > maximumContentDebt) maximumContentDebt = debt;
    }

    private void updateMaximumRetirementReclamationDebt() {
        int debt = chunks.reclamationDebt() + entities.reclamationDebt();
        if (debt > maximumRetirementReclamationDebt) maximumRetirementReclamationDebt = debt;
    }

    private static int exactEntityId(long value) {
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("entity id outside non-negative int range");
        }
        return (int) value;
    }

    private static int exactTypeId(long value) {
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("registry type id outside non-negative int range");
        }
        return (int) value;
    }

}
