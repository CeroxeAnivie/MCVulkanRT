package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Dependency-free adversarial checks for the authoritative world reducer. */
public final class McWorldLedgerSelfTest {
    private McWorldLedgerSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        publishesOneAtomicMembershipAndRevisionChange();
        rejectsLateAndSupersededCompileResults();
        keepsResourceEpochLocalToMaterialDependencies();
        resourceReloadDiscardsOnlyAdmittedMaterialDependencies();
        preservesSuccessorFactsUntilTheirOwnAcknowledge();
        worldTransitionRevokesAnOldLease();
        coalescesMembershipRelativeToBatchStart();
        tracksSectionEmptinessWithoutChangingChunkAuthority();
        preservesIncarnationReplacementWithinOneBatch();
        preservesAcceptedRequestsForIndependentLanes();
        discardsAcceptedPayloadsInvalidatedBeforePublication();
        preventsCoordinateReuseFromAcceptingAnOldIncarnation();
        rejectsNonOwnerThreadMutation();
        System.out.println("McWorldLedgerSelfTest passed");
    }

    private static void publishesOneAtomicMembershipAndRevisionChange() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        McWorldVersion world = ledger.attachWorld();
        ChunkKey chunk = new ChunkKey(3, -4);
        SectionKey section = new SectionKey(3, 5, -4);
        ledger.enterChunk(chunk, Set.of(section));
        McSectionRevision changed = ledger.invalidateSection(
                section,
                McSectionDependency.ALL,
                McDirtyReason.BLOCK_MUTATION
        );

        McWorldChangeSet publication = requirePublication(ledger.beginPublication());
        require(publication.worldVersion().equals(world), "membership must use the attached world identity");
        require(publication.worldReset(), "first publication must carry the world reset boundary");
        require(publication.residentChunks().equals(Set.of(chunk)), "chunk authority must be complete");
        require(publication.residentSections().equals(Set.of(section)), "section authority must be complete");
        require(publication.sectionDeltas().size() == 1, "enter and mutation must coalesce by section");
        McWorldChangeSet.SectionDelta delta = publication.sectionDeltas().getFirst();
        require(delta.entered() && delta.after().equals(changed), "coalesced enter must retain newest revision");
        require((delta.dirtyReasonMask() & McDirtyReason.CHUNK_ENTER.bit()) != 0,
                "coalesced delta must retain chunk-entry cause");
        require((delta.dirtyReasonMask() & McDirtyReason.BLOCK_MUTATION.bit()) != 0,
                "coalesced delta must retain mutation cause");
    }

    private static void rejectsLateAndSupersededCompileResults() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(1, 2, 3);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket old = ledger.issueCompileTicket(
                key, McCompileLane.FULL_SECTION, McDirtyReason.CHUNK_ENTER.bit(), 10L
        );
        McSectionCompileTicket newerSameRevision = ledger.issueCompileTicket(
                key, McCompileLane.FULL_SECTION, McDirtyReason.CHUNK_ENTER.bit(), 11L
        );
        require(ledger.acceptCompileCompletion(old) == McCompileAcceptance.SUPERSEDED_REQUEST,
                "newer same-lane work must supersede the predecessor");
        ledger.invalidateSection(key, McSectionDependency.SOURCE.bit(), McDirtyReason.BLOCK_MUTATION);
        require(ledger.acceptCompileCompletion(newerSameRevision) == McCompileAcceptance.STALE_SOURCE,
                "mutation must retire a compile ticket built from old source");
        McSectionCompileTicket current = ledger.issueCompileTicket(
                key, McCompileLane.FULL_SECTION, McDirtyReason.BLOCK_MUTATION.bit(), 12L
        );
        require(ledger.acceptCompileCompletion(current) == McCompileAcceptance.ACCEPTED,
                "current ticket must be accepted");
        require(ledger.acceptCompileCompletion(current) == McCompileAcceptance.DUPLICATE_COMPLETION,
                "same completion must never commit twice");
    }

    private static void keepsResourceEpochLocalToMaterialDependencies() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(4, 5, 6);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket geometry = ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 20L
        );
        McSectionCompileTicket material = ledger.issueCompileTicket(
                key, McCompileLane.MATERIAL, McDirtyReason.CHUNK_ENTER.bit(), 21L
        );
        ledger.resourceReloadCompleted();
        require(ledger.acceptCompileCompletion(geometry) == McCompileAcceptance.ACCEPTED,
                "resource reload must not form a global barrier for source-only geometry");
        require(ledger.acceptCompileCompletion(material) == McCompileAcceptance.STALE_MATERIAL,
                "material work from the old resource generation must retire deterministically");
    }

    private static void resourceReloadDiscardsOnlyAdmittedMaterialDependencies() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(6, 7, 8);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket geometry = ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 22L
        );
        McSectionCompileTicket material = ledger.issueCompileTicket(
                key, McCompileLane.MATERIAL, McDirtyReason.CHUNK_ENTER.bit(), 23L
        );
        require(ledger.acceptCompileCompletion(geometry) == McCompileAcceptance.ACCEPTED,
                "source-only payload must initially admit");
        require(ledger.acceptCompileCompletion(material) == McCompileAcceptance.ACCEPTED,
                "material payload must initially admit");
        ledger.resourceReloadCompleted();

        McWorldChangeSet publication = requirePublication(ledger.beginPublication());
        var accepted = publication.sectionDeltas().getFirst().acceptedCompileRequests();
        require(accepted.get(McCompileLane.SOURCE_GEOMETRY) == geometry.requestSequence(),
                "resource generation must not discard independent geometry payload");
        require(!accepted.containsKey(McCompileLane.MATERIAL),
                "old resource-generation material payload must not publish");
        require(publication.discardedCompileRequests().contains(material.requestSequence()),
                "resource reload must expose material payload retirement causality");
    }

    private static void preservesSuccessorFactsUntilTheirOwnAcknowledge() {
        McWorldLedger ledger = activeLedger();
        SectionKey first = new SectionKey(7, 2, 7);
        ledger.enterChunk(first.chunkKey(), Set.of(first));
        McWorldChangeSet predecessor = requirePublication(ledger.beginPublication());

        SectionKey successor = new SectionKey(8, 2, 7);
        ledger.enterChunk(successor.chunkKey(), Set.of(successor));
        require(ledger.beginPublication() == predecessor,
                "unacknowledged publication must retain the exact predecessor lease");
        ledger.acknowledge(predecessor.leaseId());
        McWorldChangeSet next = requirePublication(ledger.beginPublication());
        require(next.residentSections().equals(Set.of(first, successor)),
                "successor must publish complete authority after predecessor acknowledge");
        require(next.enteredChunks().equals(Set.of(successor.chunkKey())),
                "successor must retain only its own chunk delta");
    }

    private static void worldTransitionRevokesAnOldLease() {
        McWorldLedger ledger = activeLedger();
        SectionKey oldSection = new SectionKey(1, 1, 1);
        ledger.enterChunk(oldSection.chunkKey(), Set.of(oldSection));
        McWorldChangeSet oldLease = requirePublication(ledger.beginPublication());

        McWorldVersion nextWorld = ledger.attachWorld();
        McWorldChangeSet reset = requirePublication(ledger.beginPublication());
        require(reset != oldLease, "a new world must never retry the predecessor epoch lease");
        require(reset.worldVersion().equals(nextWorld), "reset must identify the new world");
        require(reset.worldReset() && reset.residentSections().isEmpty(),
                "new world publication must reset stale terrain before admitting successors");
    }

    private static void coalescesMembershipRelativeToBatchStart() {
        McWorldLedger ledger = activeLedger();
        SectionKey transientSection = new SectionKey(2, 2, 2);
        ledger.enterChunk(transientSection.chunkKey(), Set.of(transientSection));
        ledger.retireChunk(transientSection.chunkKey());
        McWorldChangeSet resetOnly = requirePublication(ledger.beginPublication());
        require(resetOnly.enteredChunks().isEmpty() && resetOnly.retiredChunks().isEmpty(),
                "enter then retire must publish no false membership delta");
        require(resetOnly.sectionDeltas().isEmpty(),
                "a never-published section must leave no tombstone");

        ledger.acknowledge(resetOnly.leaseId());
        ledger.enterChunk(transientSection.chunkKey(), Set.of(transientSection));
        McWorldChangeSet resident = requirePublication(ledger.beginPublication());
        ledger.acknowledge(resident.leaseId());
        ledger.retireChunk(transientSection.chunkKey());
        ledger.enterChunk(transientSection.chunkKey(), Set.of(transientSection));
        McWorldChangeSet replacement = requirePublication(ledger.beginPublication());
        require(replacement.enteredChunks().isEmpty() && replacement.retiredChunks().isEmpty(),
                "retire then re-enter of a resident coordinate has no net chunk delta");
    }

    private static void tracksSectionEmptinessWithoutChangingChunkAuthority() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(12, 6, -3);
        ledger.enterChunk(key.chunkKey(), Set.of());
        McSectionRevision entered = ledger.enterSection(key, McDirtyReason.VANILLA_RENDER_DIRTY);
        require(ledger.residentChunkCount() == 1 && ledger.residentSectionCount() == 1,
                "non-empty transition must add geometry without re-entering the chunk");
        require(ledger.retireSection(key, McDirtyReason.SECTION_BECAME_EMPTY),
                "empty transition must retire live geometry");
        require(!ledger.retireSection(key, McDirtyReason.SECTION_BECAME_EMPTY),
                "duplicate empty transition must be idempotent");
        require(ledger.residentChunkCount() == 1 && ledger.residentSectionCount() == 0,
                "empty geometry must not retire its resident chunk");
        McWorldChangeSet publication = requirePublication(ledger.beginPublication());
        require(publication.sectionDeltas().isEmpty(),
                "never-published non-empty then empty geometry must coalesce away");
        require(entered.sectionKey().equals(key), "section admission must preserve exact coordinate");
    }

    private static void preservesIncarnationReplacementWithinOneBatch() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(3, 3, 3);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McWorldChangeSet initial = requirePublication(ledger.beginPublication());
        long firstIncarnation = initial.sectionDeltas().getFirst().after().incarnation();
        ledger.acknowledge(initial.leaseId());

        ledger.retireChunk(key.chunkKey());
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McWorldChangeSet replacement = requirePublication(ledger.beginPublication());
        McWorldChangeSet.SectionDelta delta = replacement.sectionDeltas().getFirst();
        require(!delta.entered() && !delta.retired(),
                "same-coordinate replacement is neither a pure enter nor a pure retirement");
        require(delta.before().incarnation() == firstIncarnation,
                "replacement must retain the retired incarnation for deterministic disposal");
        require(delta.after().incarnation() != firstIncarnation,
                "replacement must expose the successor incarnation");
    }

    private static void preservesAcceptedRequestsForIndependentLanes() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(4, 4, 4);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket geometry = ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 40L
        );
        McSectionCompileTicket lighting = ledger.issueCompileTicket(
                key, McCompileLane.LIGHTING, McDirtyReason.LIGHT_CHANGE.bit(), 41L
        );
        require(ledger.acceptCompileCompletion(geometry) == McCompileAcceptance.ACCEPTED,
                "geometry lane must accept independently");
        require(ledger.acceptCompileCompletion(lighting) == McCompileAcceptance.ACCEPTED,
                "lighting lane must accept independently");
        McWorldChangeSet publication = requirePublication(ledger.beginPublication());
        var accepted = publication.sectionDeltas().getFirst().acceptedCompileRequests();
        require(accepted.get(McCompileLane.SOURCE_GEOMETRY) == geometry.requestSequence(),
                "geometry acceptance must retain its lane identity");
        require(accepted.get(McCompileLane.LIGHTING) == lighting.requestSequence(),
                "lighting acceptance must not overwrite geometry acceptance");
    }

    private static void discardsAcceptedPayloadsInvalidatedBeforePublication() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(5, 5, 5);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket geometry = ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 50L
        );
        McSectionCompileTicket material = ledger.issueCompileTicket(
                key, McCompileLane.MATERIAL, McDirtyReason.CHUNK_ENTER.bit(), 51L
        );
        require(ledger.acceptCompileCompletion(geometry) == McCompileAcceptance.ACCEPTED,
                "geometry payload must initially admit");
        require(ledger.acceptCompileCompletion(material) == McCompileAcceptance.ACCEPTED,
                "material payload must initially admit");

        ledger.invalidateSection(
                key,
                McSectionDependency.SOURCE.bit(),
                McDirtyReason.BLOCK_MUTATION
        );
        McWorldChangeSet publication = requirePublication(ledger.beginPublication());
        var accepted = publication.sectionDeltas().getFirst().acceptedCompileRequests();
        require(!accepted.containsKey(McCompileLane.SOURCE_GEOMETRY),
                "payload invalidated before publication must never escape as current");
        require(accepted.get(McCompileLane.MATERIAL) == material.requestSequence(),
                "independent material payload must survive a source-only mutation");
        require(publication.discardedCompileRequests().contains(geometry.requestSequence()),
                "publication must explicitly retire the now-stale admitted payload");
    }

    private static void preventsCoordinateReuseFromAcceptingAnOldIncarnation() {
        McWorldLedger ledger = activeLedger();
        SectionKey key = new SectionKey(-2, 3, 9);
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        McSectionCompileTicket old = ledger.issueCompileTicket(
                key, McCompileLane.SOURCE_GEOMETRY, McDirtyReason.CHUNK_ENTER.bit(), 30L
        );
        ledger.retireChunk(key.chunkKey());
        ledger.enterChunk(key.chunkKey(), Set.of(key));
        require(ledger.acceptCompileCompletion(old) == McCompileAcceptance.REPLACED_SECTION,
                "coordinate reuse must not let an old incarnation match the replacement");
    }

    private static void rejectsNonOwnerThreadMutation() throws Exception {
        McWorldLedger ledger = activeLedger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                ledger.resourceReloadCompleted();
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "mc-world-ledger-non-owner-test");
        worker.start();
        worker.join(5_000L);
        require(!worker.isAlive(), "non-owner probe must terminate");
        require(failure.get() instanceof IllegalStateException,
                "non-owner mutation must fail before touching authoritative state");
    }

    private static McWorldLedger activeLedger() {
        McWorldLedger ledger = new McWorldLedger(Thread.currentThread());
        ledger.attachWorld();
        return ledger;
    }

    private static McWorldChangeSet requirePublication(McWorldChangeSet publication) {
        if (publication == null) {
            throw new AssertionError("expected a world change set");
        }
        return publication;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
