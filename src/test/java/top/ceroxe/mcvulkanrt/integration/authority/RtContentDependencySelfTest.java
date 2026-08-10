package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

/** Host-only G4 causal, ABA, dependency-vector, classification, and performance gate. */
public final class RtContentDependencySelfTest {
    private RtContentDependencySelfTest() {
    }

    public static void main(String[] args) {
        long started = System.nanoTime();
        fullTicketLifecycleAndClassification();
        consecutiveFullPacketsRejectOldTicket();
        backloggedReconciliationFrontiersRemainOrdered();
        contentDebtDiagnosticsSeparateQueueAndStagedLights();
        boundedMaintainBatchCoalescesFanout();
        readyAdmissionFiltersIncompleteActiveNeighbors();
        neverNonEmptyFastPathPreservesRemovalAndGenerationBoundaries();
        unloadReplacementRejectsOldIncrementalTicket();
        boundaryAndExactDependencyInvalidation();
        RtPacketReconciliationFrontierSelfTestCases.run();
        RtRetirementLifecycleSelfTestCases.runContentCases();
        RtContentDependencyPerformanceSelfTestCases.PerformanceSample performance =
                RtContentDependencyPerformanceSelfTestCases.run();
        System.out.printf(
                "G4_HOST_PASS events=%d elapsedNanos=%d eventsPerSecond=%d allocatedBytes=%d p95BatchNanos=%d maxBatchNanos=%d totalNanos=%d%n",
                performance.events(),
                performance.elapsedNanos(),
                performance.eventsPerSecond(),
                performance.allocatedBytes(),
                performance.p95BatchNanos(),
                performance.maximumBatchNanos(),
                System.nanoTime() - started
        );
    }

    private static void boundedMaintainBatchCoalescesFanout() {
        Fixture fixture = readySingleChunk();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtContentTrackerSnapshot before = fixture.registry.contentSnapshot();

        // All positions are interior to one Section. They are distinct G2/G4 owner keys but have
        // one externally observable final dependency state at the end of this maintain call.
        for (int y = 2; y < 10; y++) {
            for (int x = 2; x < 10; x++) {
                fixture.blockChanged(new BlockPos(x, y, 8));
            }
        }
        fixture.reconcileOnly();
        int firstWork = fixture.registry.processPendingContentEvents(
                Integer.MAX_VALUE, Long.MAX_VALUE
        );
        RtContentTrackerSnapshot first = fixture.registry.contentSnapshot();
        RtSectionContentView firstView = requiredSection(fixture, sectionKey);
        check(firstWork == 64, "bounded fanout batch did not consume every distinct input");
        check(first.geometryFanoutSections() - before.geometryFanoutSections() == 1L
                        && first.shadingFanoutSections() - before.shadingFanoutSections() == 1L,
                "same-batch inputs published duplicate Section revisions: " + first);

        fixture.blockChanged(new BlockPos(8, 8, 8));
        fixture.flush();
        RtContentTrackerSnapshot second = fixture.registry.contentSnapshot();
        RtSectionContentView secondView = requiredSection(fixture, sectionKey);
        check(second.geometryFanoutSections() - first.geometryFanoutSections() == 1L
                        && second.shadingFanoutSections() - first.shadingFanoutSections() == 1L,
                "a later maintain call was incorrectly coalesced with an earlier batch: " + second);
        check(secondView.geometryInputRevision() > firstView.geometryInputRevision()
                        && secondView.shadingInputRevision() > firstView.shadingInputRevision(),
                "a later batch did not publish fresh monotonic revisions");
        check(second.pendingContentEvents() == 0 && !second.gateFailed(),
                "fanout batching leaked debt or failed the G4 gate: " + second);
    }

    private static void readyAdmissionFiltersIncompleteActiveNeighbors() {
        Fixture fixture = new Fixture();
        fixture.activateLevel();
        long centerChunk = ChunkPos.pack(0, 0);
        long neighborChunk = ChunkPos.pack(1, 0);
        long centerSection = SectionPos.asLong(0, 0, 0);
        fixture.world.putChunk(centerChunk, -2, 5);
        fixture.world.putChunk(neighborChunk, -2, 5);
        fixture.world.setSectionEmpty(centerSection, false);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, centerChunk, 0L, 0L, 0L);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, neighborChunk, 0L, 0L, 0L);

        long centerTicket = fixture.nextTicket();
        fixture.fullPacket(centerChunk, centerTicket);
        fixture.fullQueued(centerChunk, centerTicket, -3, 0b111_1111L);
        fixture.lightApplied(centerChunk, centerTicket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.sectionContentView(centerSection).ready(),
                "center Section did not reach local readiness");
        check(fixture.registry.readySectionDebt() == 0
                        && fixture.registry.contentSnapshot().notReadyAdmissionsFiltered() > 0L,
                "active but incomplete neighbor entered the hot ready FIFO");

        long neighborTicket = fixture.nextTicket();
        fixture.fullPacket(neighborChunk, neighborTicket);
        fixture.fullQueued(neighborChunk, neighborTicket, -3, 0b111_1111L);
        fixture.lightApplied(neighborChunk, neighborTicket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.readySectionDebt() > 0
                        && fixture.registry.contentSnapshot().readyAdmissions() > 0L,
                "neighbor completion did not re-admit the previously filtered Section");
        check(fixture.registry.captureDependencyStamp(centerSection) != null,
                "re-admitted center Section still lacked an exact dependency stamp");
    }

    private static void neverNonEmptyFastPathPreservesRemovalAndGenerationBoundaries() {
        Fixture fixture = new Fixture();
        fixture.activateLevel();
        long chunkKey = ChunkPos.pack(0, 0);
        long sectionKey = SectionPos.asLong(0, 0, 0);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long initialTicket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, initialTicket);
        fixture.fullQueued(chunkKey, initialTicket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, initialTicket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.readySectionDebt() == 0
                        && fixture.registry.contentSnapshot().neverNonEmptyAdmissionsFiltered() > 0L,
                "initial all-air generation entered G7 ready debt");

        fixture.world.setSectionEmpty(sectionKey, false);
        fixture.event(McAuthorityEventType.SECTION_EMPTINESS_HINT, 0, sectionKey, 0L, 0L, 0L);
        fixture.blockChanged(new BlockPos(1, 1, 1));
        fixture.flush();
        check(fixture.registry.readySectionDebt() > 0,
                "first non-empty observation did not admit the Section generation");
        fixture.clearReadySections();

        fixture.world.setSectionEmpty(sectionKey, true);
        fixture.event(McAuthorityEventType.SECTION_EMPTINESS_HINT, 0, sectionKey, 0L, 0L, 0L);
        fixture.blockChanged(new BlockPos(1, 1, 1));
        fixture.flush();
        check(fixture.registry.readySectionDebt() > 0,
                "non-empty-to-empty transition was filtered before G7/G8 removal");
        fixture.clearReadySections();

        long replacementTicket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, replacementTicket);
        fixture.fullQueued(chunkKey, replacementTicket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, replacementTicket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.readySectionDebt() == 0,
                "replacement all-air generation inherited prior generation publication history");
    }

    private static void fullTicketLifecycleAndClassification() {
        Fixture fixture = new Fixture();
        long chunkKey = ChunkPos.pack(0, 0);
        long sectionKey = SectionPos.asLong(0, 0, 0);
        fixture.activateLevel();
        fixture.world.putChunk(chunkKey, -2, 5);
        // This lifecycle asserts first full-ticket publication for a real Section identity.
        // Keep the explicit non-empty source separate from the all-air lazy-admission cases.
        fixture.world.setSectionEmpty(sectionKey, false);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.flush();

        RtChunkContentView staged = fixture.registry.chunkContentView(chunkKey);
        check(staged != null && staged.expectedLightTicket() == ticket,
                "full packet did not bind expected ticket: chunk=" + staged
                        + ", content=" + fixture.registry.contentSnapshot()
                        + ", authority=" + fixture.registry.snapshot());
        check(staged.stagedLightTicket() == ticket && staged.committedLightTicket() == 0L,
                "full ticket became committed before runLightUpdates boundary");
        check(!staged.ready(), "staged full ticket admitted Chunk early");
        check(fixture.registry.captureDependencyStamp(sectionKey) == null,
                "Section admitted before full light commit");

        fixture.commitBoundary();
        fixture.flush();
        RtSectionContentView initial = requiredSection(fixture, sectionKey);
        check(initial.ready(), "committed full ticket did not admit Section");
        check(initial.geometryInputRevision() > 0L && initial.shadingInputRevision() > 0L
                        && initial.lightRevision() > 0L && initial.biomeTintRevision() > 0L,
                "full packet did not initialize every G4 revision domain");
        RtDependencyStamp initialStamp = fixture.registry.captureDependencyStamp(sectionKey);
        check(initialStamp != null && fixture.registry.validateDependencyStamp(initialStamp),
                "fresh dependency stamp was not valid");

        long geometryBeforeLight = initial.geometryInputRevision();
        long shadingBeforeLight = initial.shadingInputRevision();
        long lightBefore = initial.lightRevision();
        long incremental = fixture.nextTicket();
        fixture.incrementalQueued(chunkKey, incremental, -3, 1L << 3);
        fixture.lightApplied(chunkKey, incremental, false);
        fixture.flush();
        RtSectionContentView beforeBoundary = requiredSection(fixture, sectionKey);
        check(beforeBoundary.lightRevision() == lightBefore,
                "incremental light changed revision before commit boundary");
        fixture.commitBoundary();
        fixture.flush();
        RtSectionContentView afterLight = requiredSection(fixture, sectionKey);
        check(afterLight.geometryInputRevision() == geometryBeforeLight,
                "light-only update was misclassified as geometry");
        check(afterLight.shadingInputRevision() > shadingBeforeLight
                        && afterLight.lightRevision() > lightBefore,
                "committed incremental light did not advance shading/light revisions");

        long geometryBeforeBiome = afterLight.geometryInputRevision();
        long biomeBefore = afterLight.biomeTintRevision();
        fixture.event(McAuthorityEventType.BIOME_DATA_REPLACED, 0, chunkKey, 0L, 0L, 0L);
        fixture.flush();
        RtSectionContentView afterBiome = requiredSection(fixture, sectionKey);
        check(afterBiome.geometryInputRevision() == geometryBeforeBiome,
                "biome/tint update was misclassified as geometry");
        check(afterBiome.biomeTintRevision() > biomeBefore,
                "biome replacement did not advance tint revision");
        check(!fixture.registry.validateDependencyStamp(initialStamp),
                "old stamp survived light/biome changes");

        RtDependencyStamp resourceStamp = fixture.registry.captureDependencyStamp(sectionKey);
        fixture.event(McAuthorityEventType.MODEL_RESOURCES_RELOADED, 0, 0L, 0L, 1L, 0L);
        fixture.event(McAuthorityEventType.RENDER_CONFIG_INVALIDATED, 0, 0L, 0L, 0L, 0L);
        fixture.flush();
        check(!fixture.registry.validateDependencyStamp(resourceStamp),
                "resource/config epoch did not invalidate exact stamp");
        check(!fixture.registry.contentSnapshot().gateFailed(),
                "valid lifecycle failed G4 gate");
    }

    private static void consecutiveFullPacketsRejectOldTicket() {
        Fixture fixture = readySingleChunk();
        long chunkKey = ChunkPos.pack(0, 0);
        long oldGeneration = fixture.registry.chunkContentView(chunkKey).chunkGeneration();
        long oldTicket = fixture.nextTicket();
        long currentTicket = fixture.nextTicket();

        fixture.fullPacket(chunkKey, oldTicket);
        fixture.fullQueued(chunkKey, oldTicket, -3, 0b111_1111L);
        fixture.fullPacket(chunkKey, currentTicket);
        fixture.fullQueued(chunkKey, currentTicket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, oldTicket, true);
        fixture.commitBoundary();
        fixture.lightApplied(chunkKey, currentTicket, true);
        fixture.commitBoundary();
        fixture.flush();

        RtChunkContentView chunk = fixture.registry.chunkContentView(chunkKey);
        check(chunk != null && chunk.chunkGeneration() > oldGeneration,
                "coalesced full packets did not advance Chunk generation");
        check(chunk.expectedLightTicket() == currentTicket
                        && chunk.committedLightTicket() == currentTicket && chunk.ready(),
                "old full ticket satisfied the newest content generation");
        RtContentTrackerSnapshot snapshot = fixture.registry.contentSnapshot();
        check(snapshot.supersededFullPackets() == 1L && snapshot.staleTickets() >= 2L,
                "superseded ticket path was not observable");
        check(!snapshot.gateFailed(), "expected stale ticket incorrectly failed G4");
    }

    private static void backloggedReconciliationFrontiersRemainOrdered() {
        Fixture fixture = readySingleChunk();
        long chunkKey = ChunkPos.pack(0, 0);
        long firstTicket = fixture.nextTicket();
        long secondTicket = fixture.nextTicket();

        fixture.fullPacket(chunkKey, firstTicket);
        fixture.reconcileOnly();
        fixture.fullQueued(chunkKey, firstTicket, -3, 0b111_1111L);
        fixture.fullPacket(chunkKey, secondTicket);
        fixture.reconcileOnly();

        RtContentTrackerSnapshot backlogged = fixture.registry.contentSnapshot();
        check(backlogged.pendingPacketFrontiers() == 2,
                "same-Chunk reconciliation backlog did not retain both frontiers");
        check(backlogged.maximumPacketFrontiersPerChunk() >= 2,
                "same-Chunk frontier backlog was not observable");
        check(backlogged.invalidContentEvents() == 0L,
                "a legal second reconciliation frontier failed G4");

        fixture.fullQueued(chunkKey, secondTicket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, firstTicket, true);
        fixture.lightApplied(chunkKey, secondTicket, true);
        fixture.commitBoundary();
        fixture.drainContentOnly();

        RtChunkContentView chunk = fixture.registry.chunkContentView(chunkKey);
        check(chunk != null && chunk.expectedLightTicket() == secondTicket
                        && chunk.committedLightTicket() == secondTicket && chunk.ready(),
                "backlogged frontier allowed the old packet ticket to satisfy the new generation");
        RtContentTrackerSnapshot drained = fixture.registry.contentSnapshot();
        check(drained.pendingPacketFrontiers() == 0,
                "same-Chunk frontier backlog did not drain to zero");
        check(drained.invalidContentEvents() == 0L
                        && drained.missingPacketFrontierEvents() == 0L
                        && drained.invalidPacketTickets() == 0L,
                "valid same-Chunk frontier backlog produced invalid diagnostics");
        check(!drained.gateFailed(), "valid same-Chunk frontier backlog failed G4");
    }

    private static void unloadReplacementRejectsOldIncrementalTicket() {
        Fixture fixture = readySingleChunk();
        long chunkKey = ChunkPos.pack(0, 0);
        long oldGeneration = fixture.registry.chunkContentView(chunkKey).chunkGeneration();
        long delayedTicket = fixture.nextTicket();

        // This event has no membership debt before it, so G3 captures the old generation now.
        fixture.incrementalQueued(chunkKey, delayedTicket, -3, 1L << 3);
        fixture.world.removeChunk(chunkKey);
        fixture.event(McAuthorityEventType.CHUNK_REMOVED, 0, chunkKey, 0L, 0L, 0L);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long replacementTicket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, replacementTicket);
        fixture.fullQueued(chunkKey, replacementTicket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, delayedTicket, false);
        fixture.commitBoundary();
        fixture.lightApplied(chunkKey, replacementTicket, true);
        fixture.commitBoundary();
        fixture.flush();

        RtChunkContentView chunk = fixture.registry.chunkContentView(chunkKey);
        check(chunk != null && chunk.chunkGeneration() != oldGeneration,
                "unload/re-add did not create a replacement generation");
        check(chunk.expectedLightTicket() == replacementTicket
                        && chunk.committedLightTicket() == replacementTicket && chunk.ready(),
                "delayed old-generation light ticket activated replacement Chunk");
        check(fixture.registry.contentSnapshot().staleTickets() > 0L,
                "old-generation light rejection was not counted");
    }

    private static void contentDebtDiagnosticsSeparateQueueAndStagedLights() {
        Fixture fixture = readySingleChunk();
        long chunkKey = ChunkPos.pack(0, 0);
        long sectionKey = SectionPos.asLong(0, 0, 0);

        fixture.event(McAuthorityEventType.BIOME_DATA_REPLACED, 0, chunkKey, 0L, 0L, 0L);
        RtContentTrackerSnapshot queued = fixture.registry.contentSnapshot();
        check(queued.pendingContentEvents() == 1
                        && queued.pendingContentQueueEvents() == 1
                        && queued.pendingSectionLights() == 0,
                "content FIFO debt was not reported independently: " + queued);
        fixture.drainContentOnly();

        fixture.event(McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, sectionKey, 0L, 0L, 0L);
        RtContentTrackerSnapshot staged = fixture.registry.contentSnapshot();
        check(staged.pendingContentEvents() == 1
                        && staged.pendingContentQueueEvents() == 0
                        && staged.pendingSectionLights() == 1,
                "staged Section-light debt was conflated with FIFO depth: " + staged);
        check(staged.maximumPendingContentQueueEvents() >= 1
                        && staged.maximumPendingSectionLights() >= 1,
                "independent content debt peaks were not retained: " + staged);

        fixture.commitBoundary();
        fixture.drainContentOnly();
        RtContentTrackerSnapshot cleared = fixture.registry.contentSnapshot();
        check(cleared.pendingContentEvents() == 0
                        && cleared.pendingContentQueueEvents() == 0
                        && cleared.pendingSectionLights() == 0,
                "content debt did not clear after its matching boundary: " + cleared);

        // The boundary proves all preceding dirty events even when unrelated FIFO work remains.
        // This is the cold-start shape that previously stranded the coalesced Section-light set.
        fixture.event(McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, sectionKey, 0L, 0L, 0L);
        fixture.commitBoundary();
        fixture.event(McAuthorityEventType.BIOME_DATA_REPLACED, 0, chunkKey, 0L, 0L, 0L);
        fixture.reconcileOnly();
        int firstBatch = fixture.registry.processPendingContentEvents(1, Long.MAX_VALUE);
        int secondBatch = fixture.registry.processPendingContentEvents(1, Long.MAX_VALUE);
        RtContentTrackerSnapshot boundaryWithTail = fixture.registry.contentSnapshot();
        check(firstBatch == 1 && secondBatch == 1
                        && boundaryWithTail.pendingSectionLights() == 0
                        && boundaryWithTail.pendingContentQueueEvents() == 1,
                "committed Section-light debt remained blocked by FIFO tail: " + boundaryWithTail);

        long committedSectionKey = SectionPos.asLong(0, 1, 0);
        fixture.event(McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, committedSectionKey, 0L, 0L, 0L);
        fixture.commitBoundary();
        fixture.event(McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, sectionKey, 0L, 0L, 0L);
        fixture.reconcileOnly();
        fixture.registry.processPendingContentEvents(Integer.MAX_VALUE, Long.MAX_VALUE);
        RtContentTrackerSnapshot partial = fixture.registry.contentSnapshot();
        check(partial.pendingSectionLights() == 1
                        && partial.pendingContentQueueEvents() == 0
                        && !fixture.registry.snapshotAdmissionBlocked(committedSectionKey)
                        && fixture.registry.snapshotAdmissionBlocked(sectionKey),
                "partial Section-light commit released or retained the wrong owner: " + partial);
    }

    private static void boundaryAndExactDependencyInvalidation() {
        Fixture fixture = new Fixture();
        fixture.activateLevel();
        long ticket = 1L;
        for (int z = -1; z <= 1; z++) {
            for (int x = -1; x <= 1; x++) {
                long chunkKey = ChunkPos.pack(x, z);
                fixture.world.putChunk(chunkKey, -2, 5);
                fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
                fixture.fullPacket(chunkKey, ticket);
                fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
                fixture.lightApplied(chunkKey, ticket, true);
                ticket++;
            }
        }
        fixture.ensureNextTicketAtLeast(ticket);
        fixture.commitBoundary();
        fixture.flush();

        long center = SectionPos.asLong(0, 0, 0);
        RtDependencyStamp stamp = fixture.registry.captureDependencyStamp(center);
        check(stamp != null && fixture.registry.validateDependencyStamp(stamp),
                "complete 27-neighbor stamp was not admitted");
        long diagonal = SectionPos.asLong(1, 1, 1);
        long diagonalGeometry = requiredSection(fixture, diagonal).geometryInputRevision();
        fixture.blockChanged(new BlockPos(24, 24, 24));
        fixture.flush();
        check(requiredSection(fixture, diagonal).geometryInputRevision() > diagonalGeometry,
                "diagonal dependency Section did not receive block revision");
        check(!fixture.registry.validateDependencyStamp(stamp),
                "27-neighbor change did not reject old dependency stamp");

        long left = SectionPos.asLong(0, 0, 0);
        long right = SectionPos.asLong(1, 0, 0);
        long leftBefore = requiredSection(fixture, left).geometryInputRevision();
        long rightBefore = requiredSection(fixture, right).geometryInputRevision();
        fixture.blockChanged(new BlockPos(15, 8, 8));
        fixture.flush();
        check(requiredSection(fixture, left).geometryInputRevision() > leftBefore,
                "boundary block missed owning Section");
        check(requiredSection(fixture, right).geometryInputRevision() > rightBefore,
                "boundary block missed adjacent reader Section");

        long biomeBefore = requiredSection(fixture, SectionPos.asLong(1, 0, 1)).biomeTintRevision();
        fixture.event(McAuthorityEventType.BIOME_DATA_REPLACED, 0, ChunkPos.pack(0, 0), 0L, 0L, 0L);
        fixture.flush();
        check(requiredSection(fixture, SectionPos.asLong(1, 0, 1)).biomeTintRevision() > biomeBefore,
                "biome replacement missed 3x3 Chunk-column fanout");
    }

    private static Fixture readySingleChunk() {
        Fixture fixture = new Fixture();
        fixture.activateLevel();
        long chunkKey = ChunkPos.pack(0, 0);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.chunkContentView(chunkKey).ready(), "fixture Chunk was not ready");
        return fixture;
    }

    private static RtSectionContentView requiredSection(Fixture fixture, long sectionKey) {
        RtSectionContentView view = fixture.registry.sectionContentView(sectionKey);
        check(view != null, "missing Section content view " + sectionKey);
        return view;
    }

    static final class Fixture {
        final FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        final RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        private long sequence;
        private long ticket;

        void activateLevel() {
            event(McAuthorityEventType.LEVEL_CHANGED, 1, 0L, 0L, 0L, 0L);
        }

        long nextTicket() {
            return ++ticket;
        }

        void ensureNextTicketAtLeast(long next) {
            ticket = Math.max(ticket, next - 1L);
        }

        void fullPacket(long chunkKey, long lightTicket) {
            event(McAuthorityEventType.CHUNK_PACKET_APPLIED, 0, chunkKey, 0L, lightTicket, 0L);
        }

        void fullQueued(long chunkKey, long lightTicket, int minimumLightSection, long mask) {
            event(
                    McAuthorityEventType.FULL_CHUNK_LIGHT_QUEUED,
                    McAuthorityLightTickets.FLAG_FULL_CHUNK,
                    chunkKey,
                    lightTicket,
                    minimumLightSection,
                    mask
            );
        }

        void incrementalQueued(long chunkKey, long lightTicket, int minimumLightSection, long mask) {
            event(
                    McAuthorityEventType.LIGHT_PACKET_QUEUED,
                    0,
                    chunkKey,
                    lightTicket,
                    minimumLightSection,
                    mask
            );
        }

        void lightApplied(long chunkKey, long lightTicket, boolean full) {
            event(
                    McAuthorityEventType.LIGHT_DATA_APPLIED,
                    full ? McAuthorityLightTickets.FLAG_FULL_CHUNK : 0,
                    chunkKey,
                    lightTicket,
                    0L,
                    0L
            );
        }

        void commitBoundary() {
            event(McAuthorityEventType.LIGHT_COMMIT_BOUNDARY, 0, 0L, 0L, 0L, 0L);
        }

        void blockChanged(BlockPos pos) {
            event(McAuthorityEventType.BLOCK_STATE_CHANGED, 0, pos.asLong(), 1L, 2L, 0L);
        }

        void event(
                McAuthorityEventType type,
                int flags,
                long subject,
                long secondary,
                long payload0,
                long payload1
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
                    McAuthorityObservers.UNUSED,
                    McAuthorityObservers.UNUSED,
                    McAuthorityObservers.UNUSED,
                    McAuthorityObservers.UNUSED
            );
        }

        void flush() {
            reconcileOnly();
            drainContentOnly();
        }

        void reconcileOnly() {
            while (registry.pendingReconciliations() != 0) {
                registry.reconcilePending(Integer.MAX_VALUE, Long.MAX_VALUE);
            }
        }

        void drainContentOnly() {
            while (registry.pendingContentEvents() != 0) {
                registry.processPendingContentEvents(Integer.MAX_VALUE, Long.MAX_VALUE);
            }
        }

        void clearReadySections() {
            while (registry.pollReadySection() != RtReadySectionQueue.EMPTY) {
                // Test-only acknowledgement of the coalescing queue; no downstream owner exists.
            }
        }
    }
}
