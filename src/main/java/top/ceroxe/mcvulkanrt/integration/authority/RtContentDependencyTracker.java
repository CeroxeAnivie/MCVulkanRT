package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;

import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** Single-writer G4 event orchestrator; fanout, tickets, and stamp validation have separate owners. */
final class RtContentDependencyTracker {
    private static final int MAX_SECTION_LIGHT_SCAN_PER_FRAME = 1 << 5;
    private static final int MAX_SECTION_LIGHT_SCAN_PER_TICK = 1 << 7;

    private final RtChunkMembershipIndex chunks;
    private final RtAuthorityRegistryHealth health;
    private final RtLightTicketLedger lightTickets;
    private final RtPacketReconciliationFrontierLedger packetFrontiers;
    private final RtDependencyFanout fanout;
    private final RtDependencyStampFactory stamps;
    private final RtReadySectionQueue readySections;
    private final Long2LongLinkedOpenHashMap stagedSectionLightGenerations =
            new Long2LongLinkedOpenHashMap(1 << 17);
    /** Sequence of the latest coalesced dirty event for each staged Section. */
    private final Long2LongOpenHashMap stagedSectionLightSequences =
            new Long2LongOpenHashMap(1 << 17);

    private long geometryResourceEpoch;
    private long materialResourceEpoch;
    private long assetResourceGeneration;
    private long renderConfigEpoch;
    private long lightCommitSerial;
    private long processedEvents;
    private long fullPackets;
    private long supersededFullPackets;
    private long fullTicketsStaged;
    private long fullTicketsCommitted;
    private long incrementalTicketsQueued;
    private long incrementalTicketsCommitted;
    private long staleTickets;
    private long invalidContentEvents;
    private long missingPacketFrontierEvents;
    private long invalidPacketTickets;
    private long blockMutations;
    private long blockEntityMutations;
    private long biomeMutations;
    private long lightCommitBoundaries;
    private long membershipReleaseChecks;
    private long releasedPacketFrontiers;
    private long releasedLightTickets;
    private long releasedSectionLights;
    private long membershipReleaseFailures;
    private long lastProcessedBoundarySequence = -1L;
    private int maximumStagedSectionLights;
    private long levelEpoch;
    private RtSectionRecord resourceInvalidationCursor;
    private long resourceInvalidationMembershipSerial;
    private boolean resourceInvalidationPending;

    RtContentDependencyTracker(
            RtChunkMembershipIndex chunks,
            RtAuthorityRegistryHealth health,
            RtReadySectionQueue readySections
    ) {
        this.chunks = chunks;
        this.health = health;
        this.lightTickets = new RtLightTicketLedger(health);
        this.packetFrontiers = new RtPacketReconciliationFrontierLedger(
                health, RtContentEventBuffer.DEFAULT_CAPACITY
        );
        this.readySections = readySections;
        this.fanout = new RtDependencyFanout(chunks, health, readySections);
        this.stamps = new RtDependencyStampFactory(chunks);
    }

    int reservePacketFrontier() {
        return packetFrontiers.reserve();
    }

    void commitPacketFrontier(int reservation, long chunkKey, int count, long finalGeneration) {
        packetFrontiers.commit(reservation, chunkKey, count, finalGeneration);
    }

    void cancelPacketFrontier(int reservation) {
        packetFrontiers.cancel(reservation);
    }

    void accept(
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
            failInvalid();
            return;
        }
        processedEvents++;
        switch (type) {
            case CHUNK_PACKET_APPLIED -> contentPacket(subject, payload0);
            case BLOCK_STATE_CHANGED -> {
                if (fanout.blockChanged(subject, capturedGeneration, levelEpoch)) blockMutations++;
                else staleTickets++;
            }
            case BLOCK_ENTITY_ADDED, BLOCK_ENTITY_REMOVED, BLOCK_ENTITY_CONTENT_CHANGED -> {
                if (fanout.blockEntityChanged(subject, capturedGeneration, levelEpoch)) {
                    blockEntityMutations++;
                } else staleTickets++;
            }
            case BIOME_DATA_REPLACED -> {
                if (fanout.biomeChanged(subject, capturedGeneration, levelEpoch)) biomeMutations++;
                else staleTickets++;
            }
            case FULL_CHUNK_LIGHT_QUEUED -> lightQueued(
                    true, flags, subject, secondary, payload0, payload1, 0L
            );
            case LIGHT_PACKET_QUEUED -> lightQueued(
                    false, flags, subject, secondary, payload0, payload1, capturedGeneration
            );
            case LIGHT_DATA_APPLIED -> lightStaged(flags, subject, secondary);
            case LIGHT_COMMIT_BOUNDARY -> commitLightBoundary(sequence);
            case SECTION_LIGHT_DIRTY -> stageSectionLightDirty(
                    sequence, subject, capturedGeneration
            );
            case MODEL_RESOURCES_RELOADED -> {
                if (payload0 <= 0L || payload0 <= assetResourceGeneration) {
                    failInvalid();
                    break;
                }
                assetResourceGeneration = payload0;
                geometryResourceEpoch = nextEpoch(geometryResourceEpoch);
                materialResourceEpoch = nextEpoch(materialResourceEpoch);
                beginResourceInvalidation();
            }
            case RENDER_CONFIG_INVALIDATED -> renderConfigEpoch = nextEpoch(renderConfigEpoch);
            default -> failInvalid();
        }
    }

    void reset(long levelEpoch) {
        this.levelEpoch = levelEpoch;
        packetFrontiers.clear();
        stagedSectionLightGenerations.clear();
        stagedSectionLightSequences.clear();
        lightTickets.clear();
        fanout.reset();
        readySections.clear();
        resourceInvalidationCursor = null;
        resourceInvalidationPending = false;
        lightCommitSerial = 0L;
        lastProcessedBoundarySequence = -1L;
    }

    void beginFanoutBatch() {
        fanout.beginBatch();
    }

    void commitFanoutBatch() {
        fanout.commitBatch(levelEpoch);
    }

    void discardFanoutBatch() {
        fanout.discardBatch();
    }

    /** Releases only state that names the exact superseded membership generation. */
    boolean releaseMembership(
            RtAuthorityRecordKind kind,
            long key,
            long expectedLevelEpoch,
            long generation,
            RtPendingContentOwnerLedger pendingContentOwners
    ) {
        membershipReleaseChecks++;
        if (expectedLevelEpoch != levelEpoch || generation <= 0L) {
            membershipReleaseFailures++;
            return false;
        }
        switch (kind) {
            case CHUNK -> {
                if (!packetFrontiers.isEmpty()) {
                    releasedPacketFrontiers += packetFrontiers.supersedeGeneration(key, generation);
                }
                if (!lightTickets.isEmpty()) {
                    releasedLightTickets += lightTickets.discardGeneration(key, generation);
                }
            }
            case SECTION -> {
                if (!stagedSectionLightGenerations.isEmpty()) {
                    long staged = stagedSectionLightGenerations.getOrDefault(key, Long.MIN_VALUE);
                    // Zero is an unresolved final-state hint. A membership boundary makes it
                    // ambiguous, so dropping it is safer than applying it to the replacement.
                    if (staged == 0L || staged == generation) {
                        stagedSectionLightGenerations.remove(key);
                        stagedSectionLightSequences.remove(key);
                        pendingContentOwners.completeSectionLight(key);
                        releasedSectionLights++;
                    }
                }
            }
            case ENTITY, BLOCK_ENTITY -> {
                // G4 does not retain per-entity or per-BE generation state yet.
            }
        }
        boolean released = switch (kind) {
            case CHUNK -> (packetFrontiers.isEmpty()
                    || !packetFrontiers.retainsGeneration(key, generation))
                    && (lightTickets.isEmpty()
                    || !lightTickets.retainsGeneration(key, generation));
            case SECTION -> stagedSectionLightGenerations.isEmpty()
                    || stagedSectionLightGenerations.getOrDefault(key, Long.MIN_VALUE) != generation;
            case ENTITY, BLOCK_ENTITY -> true;
        };
        if (!released) membershipReleaseFailures++;
        return released;
    }

    RtChunkContentView chunkView(long chunkKey) {
        RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
        if (chunk == null) return null;
        return new RtChunkContentView(
                chunk.chunkKey, chunk.levelEpoch, chunk.generation,
                chunk.expectedLightTicket, chunk.stagedLightTicket,
                chunk.committedLightTicket, chunk.lightCommitSerial,
                RtContentReadiness.ready(chunk)
        );
    }

    RtSectionContentView sectionView(long sectionKey) {
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        if (section == null) return null;
        return new RtSectionContentView(
                section.sectionKey, section.levelEpoch, section.generation, section.chunkGeneration,
                section.geometryInputRevision, section.shadingInputRevision,
                section.lightRevision, section.biomeTintRevision,
                RtContentReadiness.ready(section, chunks, levelEpoch)
        );
    }

    void preflightSection(
            long sectionKey,
            boolean admissionBlocked,
            RtSectionCapturePreflight result
    ) {
        RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
        if (section == null || !RtContentReadiness.ready(section, chunks, levelEpoch)) return;
        result.set(
                admissionBlocked
                        ? RtSectionCaptureAdmission.AWAITING_AUTHORITY_DRAIN
                        : section.empty
                        ? RtSectionCaptureAdmission.EMPTY_SECTION
                        : RtSectionCaptureAdmission.CAPTURE_REQUIRED,
                sectionKey, section.levelEpoch, section.generation,
                section.geometryInputRevision, assetResourceGeneration, renderConfigEpoch
        );
    }

    boolean matchesBlockedSectionRevision(
            long sectionKey,
            long expectedLevelEpoch,
            long expectedRecordGeneration,
            long expectedGeometryInputRevision,
            long expectedAssetResourceGeneration,
            long expectedRenderConfigEpoch
    ) {
        if (expectedLevelEpoch != levelEpoch
                || expectedAssetResourceGeneration != assetResourceGeneration
                || expectedRenderConfigEpoch != renderConfigEpoch) return false;
        RtSectionRecord section = chunks.activeSection(sectionKey, expectedLevelEpoch);
        return section != null
                && section.generation == expectedRecordGeneration
                && section.geometryInputRevision == expectedGeometryInputRevision;
    }

    /**
     * Allocation-free G7 completion validation on the registry owner thread.
     *
     * <p>The worker must never read the mutable membership maps. Validation therefore happens
     * only when the client thread polls a completed immutable build, immediately before its ID
     * reservation becomes observable. Keeping the record/readiness/vector checks together also
     * prevents a caller from accidentally validating only part of the captured authority.</p>
     */
    boolean matchesAssetBuild(
            long sectionKey,
            long expectedLevelEpoch,
            long expectedRecordGeneration,
            long expectedChunkGeneration,
            long expectedLastMutationSequence,
            RtDependencyStamp dependencyStamp
    ) {
        if (dependencyStamp == null || expectedLevelEpoch != levelEpoch) return false;
        RtSectionRecord section = chunks.activeSection(sectionKey, expectedLevelEpoch);
        return section != null
                && section.generation == expectedRecordGeneration
                && section.chunkGeneration == expectedChunkGeneration
                && section.lastMutationSequence == expectedLastMutationSequence
                && RtContentReadiness.ready(section, chunks, expectedLevelEpoch)
                && validateStamp(dependencyStamp);
    }

    RtDependencyStamp captureStamp(long centerSectionKey) {
        return stamps.capture(
                centerSectionKey, levelEpoch,
                geometryResourceEpoch, materialResourceEpoch, assetResourceGeneration,
                renderConfigEpoch
        );
    }

    int processResourceInvalidations(int limit) {
        if (!resourceInvalidationPending || limit <= 0) return 0;
        long currentSerial = chunks.activeSectionMutationSerial();
        if (currentSerial != resourceInvalidationMembershipSerial) {
            resourceInvalidationCursor = chunks.firstActiveSection();
            resourceInvalidationMembershipSerial = currentSerial;
        }
        int processed = 0;
        while (resourceInvalidationCursor != null && processed < limit) {
            RtSectionRecord current = resourceInvalidationCursor;
            resourceInvalidationCursor = current.nextActive;
            fanout.resourceChanged(current);
            processed++;
        }
        if (resourceInvalidationCursor == null
                && resourceInvalidationMembershipSerial == chunks.activeSectionMutationSerial()) {
            resourceInvalidationPending = false;
        }
        return processed;
    }

    boolean resourceInvalidationPending() {
        return resourceInvalidationPending;
    }

    private void beginResourceInvalidation() {
        resourceInvalidationPending = true;
        resourceInvalidationMembershipSerial = chunks.activeSectionMutationSerial();
        resourceInvalidationCursor = chunks.firstActiveSection();
    }

    void rejectStampCapture() {
        stamps.rejectCapture();
    }

    void stageSectionLightDirty(long sequence, long sectionKey, long capturedGeneration) {
        if (!stagedSectionLightGenerations.containsKey(sectionKey)
                && stagedSectionLightGenerations.size() >= RtSectionMembershipIndex.MAX_RECORDS) {
            health.failCapacity(
                    RtSectionMembershipIndex.MAX_RECORDS,
                    (long) stagedSectionLightGenerations.size() + 1L
            );
            return;
        }
        // The accepted event sequence is globally monotonic. Moving every update to the tail
        // keeps this coalesced set ordered by each Section's latest dirty event, so a boundary
        // consumes one exact prefix and never rescans future work.
        stagedSectionLightGenerations.putAndMoveToLast(sectionKey, capturedGeneration);
        stagedSectionLightSequences.put(sectionKey, sequence);
        if (stagedSectionLightGenerations.size() > maximumStagedSectionLights) {
            maximumStagedSectionLights = stagedSectionLightGenerations.size();
        }
    }

    int flushCommittedSectionLights(
            RtPendingContentOwnerLedger pendingContentOwners,
            int workLimit,
            long startedNanos,
            long timeLimitNanos
    ) {
        if (stagedSectionLightGenerations.isEmpty() || lastProcessedBoundarySequence < 0L
                || workLimit <= 0 || System.nanoTime() - startedNanos >= timeLimitNanos) return 0;
        int passLimit = timeLimitNanos >= RtAuthorityRegistry.MAX_CONTENT_NANOS_PER_TICK
                ? MAX_SECTION_LIGHT_SCAN_PER_TICK
                : MAX_SECTION_LIGHT_SCAN_PER_FRAME;
        int scanLimit = Math.min(
                Math.min(workLimit, passLimit),
                stagedSectionLightGenerations.size()
        );
        if (scanLimit == 0) return 0;
        LongOpenHashSet sources = fanout.beginLightSources();
        int scanned = 0;
        while (scanned < scanLimit
                && (scanned == 0 || System.nanoTime() - startedNanos < timeLimitNanos)) {
            long sectionKey = stagedSectionLightGenerations.firstLongKey();
            long capturedGeneration = stagedSectionLightGenerations.removeFirstLong();
            long stagedSequence = stagedSectionLightSequences.get(sectionKey);
            if (stagedSequence > lastProcessedBoundarySequence) {
                // The remaining keys are at least this new. Restore the head and stop in O(1).
                stagedSectionLightGenerations.putAndMoveToFirst(sectionKey, capturedGeneration);
                break;
            }
            scanned++;
            RtSectionRecord section = chunks.activeSection(sectionKey, levelEpoch);
            if (section != null && capturedGeneration >= 0L
                    && (capturedGeneration == 0L || section.generation == capturedGeneration)) {
                sources.add(section.sectionKey);
            } else staleTickets++;
            stagedSectionLightSequences.remove(sectionKey);
            pendingContentOwners.completeSectionLight(sectionKey);
        }
        fanout.commitLightSources(sources, levelEpoch);
        return scanned;
    }

    int pendingSectionLights() {
        return stagedSectionLightGenerations.size();
    }

    int pendingPacketFrontiers() {
        return packetFrontiers.size();
    }

    int maximumPendingSectionLights() {
        return maximumStagedSectionLights;
    }

    boolean validateStamp(RtDependencyStamp stamp) {
        return stamps.validate(
                stamp, levelEpoch,
                geometryResourceEpoch, materialResourceEpoch, assetResourceGeneration,
                renderConfigEpoch
        );
    }

    RtContentTrackerSnapshot snapshot(
            int pendingEvents,
            int maximumPendingEvents,
            int pendingQueueEvents,
            int maximumPendingQueueEvents
    ) {
        return new RtContentTrackerSnapshot(
                fanout.lastRevision(), geometryResourceEpoch, materialResourceEpoch,
                assetResourceGeneration, renderConfigEpoch,
                processedEvents, fullPackets, supersededFullPackets,
                fullTicketsStaged, fullTicketsCommitted,
                incrementalTicketsQueued, incrementalTicketsCommitted,
                staleTickets, invalidContentEvents,
                missingPacketFrontierEvents, invalidPacketTickets,
                blockMutations, blockEntityMutations, biomeMutations, lightCommitBoundaries,
                fanout.geometryFanoutSections(), fanout.shadingFanoutSections(),
                fanout.lightFanoutSections(), fanout.maximumFanoutSections(),
                fanout.readyAdmissions(), fanout.notReadyAdmissionsFiltered(),
                fanout.neverNonEmptyAdmissionsFiltered(),
                stamps.readyCaptures(), stamps.rejectedCaptures(),
                stamps.validations(), stamps.staleRejections(),
                membershipReleaseChecks, releasedPacketFrontiers,
                releasedLightTickets, releasedSectionLights, membershipReleaseFailures,
                pendingEvents, maximumPendingEvents,
                pendingQueueEvents, maximumPendingQueueEvents,
                pendingSectionLights(), maximumPendingSectionLights(),
                packetFrontiers.size(), packetFrontiers.maximumSize(),
                packetFrontiers.maximumChunkDepth(),
                lightTickets.outstanding(), lightTickets.maximumOutstanding(),
                health.failed() || invalidContentEvents != 0L
        );
    }

    private void contentPacket(long chunkKey, long ticket) {
        if (ticket <= 0L) {
            invalidPacketTickets++;
            failInvalid();
            return;
        }
        long generation = packetFrontiers.consume(chunkKey);
        if (generation == RtPacketReconciliationFrontierLedger.MISSING) {
            missingPacketFrontierEvents++;
            failInvalid();
            return;
        }
        if (generation == RtPacketReconciliationFrontierLedger.SUPERSEDED) {
            supersededFullPackets++;
            return;
        }
        RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
        if (chunk == null || generation <= 0L || chunk.generation != generation) {
            staleTickets++;
            return;
        }
        if (chunk.expectedLightTicket > 0L) lightTickets.discard(chunk.expectedLightTicket);
        if (lightTickets.expectFull(ticket, chunkKey, generation) == null) {
            failInvalid();
            return;
        }
        chunk.expectedLightTicket = ticket;
        chunk.stagedLightTicket = 0L;
        chunk.committedLightTicket = 0L;
        chunk.lightCommitSerial = 0L;
        fanout.initializeFullChunk(chunk, levelEpoch);
        fullPackets++;
    }

    private void lightQueued(
            boolean full,
            int flags,
            long chunkKey,
            long ticket,
            long minimumLightSection,
            long sectionMask,
            long capturedGeneration
    ) {
        if ((flags & McAuthorityLightTickets.FLAG_MASK_OVERFLOW) != 0
                || minimumLightSection < Integer.MIN_VALUE
                || minimumLightSection > Integer.MAX_VALUE
                || ticket <= 0L) {
            failInvalid();
            return;
        }
        RtLightTicketLedger.Entry entry;
        if (full) {
            if ((flags & McAuthorityLightTickets.FLAG_FULL_CHUNK) == 0) {
                failInvalid();
                return;
            }
            entry = lightTickets.queueFull(ticket, chunkKey, (int) minimumLightSection, sectionMask);
        } else {
            if ((flags & McAuthorityLightTickets.FLAG_FULL_CHUNK) != 0) {
                failInvalid();
                return;
            }
            RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
            if (chunk == null || capturedGeneration < 0L
                    || capturedGeneration > 0L && chunk.generation != capturedGeneration) {
                staleTickets++;
                return;
            }
            entry = lightTickets.queueIncremental(
                    ticket, chunkKey, chunk.generation, (int) minimumLightSection, sectionMask
            );
            if (entry != null) incrementalTicketsQueued++;
        }
        if (entry == null) staleTickets++;
    }

    private void lightStaged(int flags, long chunkKey, long ticket) {
        RtLightTicketLedger.Entry entry = lightTickets.stage(ticket, chunkKey);
        if (entry == null) {
            staleTickets++;
            return;
        }
        RtChunkRecord chunk = chunks.activeChunk(chunkKey, levelEpoch);
        if (chunk == null || chunk.generation != entry.chunkGeneration
                || entry.full && chunk.expectedLightTicket != ticket
                || entry.full != ((flags & McAuthorityLightTickets.FLAG_FULL_CHUNK) != 0)) {
            lightTickets.discard(ticket);
            staleTickets++;
            return;
        }
        chunk.stagedLightTicket = ticket;
        if (entry.full) fullTicketsStaged++;
    }

    private void commitLightBoundary(long sequence) {
        if (lightCommitSerial == Long.MAX_VALUE) {
            failInvalid();
            return;
        }
        lightCommitSerial++;
        lightCommitBoundaries++;
        lastProcessedBoundarySequence = sequence;
        LongOpenHashSet sources = fanout.beginLightSources();
        lightTickets.drainStaged(entry -> commitTicket(entry, sources));
        fanout.commitLightSources(sources, levelEpoch);
    }

    private void commitTicket(RtLightTicketLedger.Entry entry, LongOpenHashSet sources) {
        RtChunkRecord chunk = chunks.activeChunk(entry.chunkKey, levelEpoch);
        if (chunk == null || chunk.generation != entry.chunkGeneration
                || entry.full && (chunk.expectedLightTicket != entry.ticket
                || chunk.stagedLightTicket != entry.ticket)) {
            staleTickets++;
            return;
        }
        if (entry.full) {
            fanout.addChunkLightSources(chunk, sources);
            chunk.committedLightTicket = entry.ticket;
            chunk.lightCommitSerial = lightCommitSerial;
            fullTicketsCommitted++;
        } else {
            fanout.addMaskedLightSources(entry, sources);
            chunk.committedLightTicket = entry.ticket;
            chunk.lightCommitSerial = lightCommitSerial;
            incrementalTicketsCommitted++;
        }
    }

    private long nextEpoch(long current) {
        if (current == Long.MAX_VALUE) {
            failInvalid();
            return current;
        }
        return current + 1L;
    }

    private void failInvalid() {
        invalidContentEvents++;
        health.failInvalid();
    }
}
