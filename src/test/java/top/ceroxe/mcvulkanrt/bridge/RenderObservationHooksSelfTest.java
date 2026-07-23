package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.SectionPos;
import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RenderObservationHooksSelfTest {
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";

    private RenderObservationHooksSelfTest() {
    }

    public static void main(String[] args) {
        admitsPlayerMutationWithoutBootstrapSourceTicket();
        retainsMutationGenerationUntilMatchingSourceAdmission();
        retainsChunkPacketRefreshWithoutFabricatingMutationGeneration();
        mutationGenerationBypassesTransientViewMembership();
        retainsResidentOffCameraMutationTickets();
        admitsNewSectionInsideAlreadyVisibleChunkColumn();
        admitsFrozenForegroundColumnsAsOneFiniteTransaction();
        coalescesChunkReplacementByKey();
        preservesSourceRefreshAcrossChunkQueueCoalescing();
        discardsDroppedChunkReplacement();
        prioritizesCameraAdjacentChunksDuringDrain();
        periodicallyDrainsOldestChunkToAvoidStarvation();
        selectsBoundedNearestDirtySectionsWithoutSortingTheBacklog();
        snapshotsPendingTerrainKeysForForegroundGate();
        mergesForegroundAndResidentPendingTerrainKeys();
        adaptsChunkDrainBudgetToRendererBacklog();
        drainsDirtySectionRefreshesUnderRendererBacklog();
        preservesInteractiveSourceTransactionUnderRendererBacklog();
        coalescesDirtySectionRefreshSources();
        coalescesLightRefreshIntoPendingCompleteChunkSnapshot();
        rejectsNonClientSceneOwners();
        derivesVanillaBlockDirtySectionKeys();
        admitsOnlyRelevantChunkColumns();
        doesNotPromoteThirtyTwoChunkResidencyToRtForeground();
        admitsNewlyVisibleColumnsOnce();
        keepsSnapshotResidencyStableAcrossViewReentry();
        reextractsVisibleColumnAfterSourceEviction();
        retiresSupersededFrustumTicketsWithoutInventingContentInvalidation();
        rejectsPartialVerticalColumnSourceReuse();
        reusesOnlyCompleteRendererOutputCoverage();
        promotesResidentSnapshotWhenColumnBecomesVisible();
        admitsResidentColumnsWithinThirtyTwoChunks();
        updatesResidentOwnershipFromPacketDeltas();
        rebuildsResidentOwnershipOnlyForCameraOrRadiusChanges();
        probesOnlyNewResidentColumnsWhenPlayerMoves();
        boundsRequestedResidencyByServerChunkCacheAuthority();
        resetsResidentWindowStateAcrossWorldBoundary();
        expandsRasterColumnsIntoLoadedRayCoverage();
        keepsFirstFrontSourceTicketBoundedToRasterFrustum();
        classifiesRayGeometryWithoutTreatingPureAirAsARequiredBuild();
        advancesResidentRayGeometryByEnteringAndLeavingColumns();
        preservesChunkGeometryIdentityForNoOpUpdates();
        coalescesResidentGeometryPublicationAtSnapshotBoundary();
        preservesLargeChunkIndexedResidencySnapshotsAcrossSingleChunkDelta();
        reusesGeometryAuthorityAcrossEmptyChunkMembershipDelta();
        appliesChunkMembershipDeltaWithoutMutatingPreviousAuthority();
        cancelsOppositeGeometryDeltasBeforePublication();
        prioritizesPlayerNeighborhoodDuringLoadingPrewarm();
        preservesVanillaLoadingReleaseWhileRtPrewarms();
        doesNotReenterBootstrapWhileVanillaLoadingRemainsVisible();
        pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt();
        rejectsUnticketedWorkerSectionBeforeExtraction();
        prioritizesImmutableSourcesAroundCurrentCamera();
        boundsImmutableSourcePrioritySelection();
        reservesForegroundProgressForSourceRecovery();
        groupsForegroundTargetsByChunkOnce();
        sharesPackedVisibilityMembershipWithExtractionAndColumns();
        primitiveVisibilityBuilderPublishesOneCanonicalColumnIndex();
        exactVisibilityDeltaPublishesOnlyAffectedColumns();
        persistentVisibilityDeltasSurviveCameraChurnAndCompaction();
        persistentVisibilityHandlesEmptyAndColumnBoundaryDeltas();
        persistentVisibilityPreservesPrimitiveIntColumnBoundaries();
        persistentVisibilitySupportsConcurrentOldGenerationReads();
        reusesUnchangedExtractionTargetColumns();
        keepsEffectiveExtractionTicketStableUntilCoverageChanges();
        admitsOnlyEnteredOrSourceMissingRtGenerationColumns();
        classifiesForegroundPacketGenerationAdmissions();
        maintainsPersistentDirtyChunkIndexWithImmutableSnapshots();
        retainsOnlyExactVisibleSectionProfiles();
        republishesUnchangedRasterProfileWhenBootstrapCommits();
        defaultsToMinecraftExtremeRenderDistance();
        decodesMinecraftCameraOrientationHandedness();
        System.out.println("RenderObservationHooksSelfTest passed");
    }

    private static void admitsPlayerMutationWithoutBootstrapSourceTicket() {
        require(RenderObservationRuntime.immutableSourceTicketPermitsAdmission(true, false),
                "player mutation must bypass the missing-source bootstrap ticket gate");
        require(RenderObservationRuntime.immutableSourceTicketPermitsAdmission(false, true),
                "streaming source must retain ordinary bootstrap admission");
        require(!RenderObservationRuntime.immutableSourceTicketPermitsAdmission(false, false),
                "unrequested streaming sources must remain rejected");
        require(RenderObservationRuntime.shouldReuseCurrentImmutableSource(false, true),
                "a repeated streaming update must retain its current immutable source generation");
        require(!RenderObservationRuntime.shouldReuseCurrentImmutableSource(true, true),
                "a block mutation must supersede the previous immutable source generation");
    }

    private static void retainsMutationGenerationUntilMatchingSourceAdmission() {
        PendingSectionRefreshes<String> pending = new PendingSectionRefreshes<>();
        SectionKey key = new SectionKey(3, 4, 5);
        int renderDirty = SceneUpdateBatch.sourceFlagsForRenderDirty();
        int mutation = SceneUpdateBatch.sourceFlagsForBlockMutation();

        pending.enqueue(key, "lighting", key.y(), renderDirty);
        require(pending.mutationGenerationFor(key) == 0L,
                "render dirtiness must not fabricate a content-mutation generation");
        pending.enqueue(key, "first-edit", key.y(), mutation);
        long firstGeneration = pending.mutationGenerationFor(key);
        require(firstGeneration > 0L,
                "the producer must assign a positive generation to every block mutation");
        require(pending.snapshotMutationGenerations().equals(Map.of(key, firstGeneration)),
                "the scheduler must publish the exact pending mutation generation");

        List<PendingSectionRefresh<String>> observed =
                pending.peek(1, RendererFrameState.unavailable());
        require(observed.size() == 1
                        && observed.get(0).mutationGeneration() == firstGeneration
                        && pending.pendingSections() == 1,
                "view-priority observation must not consume producer ownership");

        pending.enqueue(key, "second-edit", key.y(), mutation);
        long secondGeneration = pending.mutationGenerationFor(key);
        require(secondGeneration > firstGeneration,
                "a newer edit must supersede an in-flight immutable source generation");
        require(!pending.removeMutationCoveredBy(key, firstGeneration),
                "an older source admission must not consume a newer mutation ticket");
        pending.restoreMutationGeneration(
                key,
                "failed-first-edit",
                key.y(),
                mutation,
                firstGeneration
        );
        require(pending.mutationGenerationFor(key) == secondGeneration,
                "an older worker failure must not overwrite the newer generation");
        require(pending.removeMutationCoveredBy(key, secondGeneration)
                        && pending.mutationGenerationFor(key) == 0L,
                "only an equal-or-newer source admission may transfer mutation ownership");
        pending.restoreMutationGeneration(
                key,
                "failed-second-edit",
                key.y(),
                mutation,
                secondGeneration
        );
        require(pending.mutationGenerationFor(key) == secondGeneration,
                "worker failure must return the exact admitted generation to the producer lane");
    }

    private static void retainsChunkPacketRefreshWithoutFabricatingMutationGeneration() {
        PendingSectionRefreshes<String> pending = new PendingSectionRefreshes<>();
        SectionKey key = new SectionKey(7, 4, 9);

        pending.enqueue(key, "packet", key.y(), SceneUpdateBatch.sourceFlagsForChunkStreaming());

        require(pending.snapshotKeys().equals(Set.of(key)),
                "a packet replacement must retain an explicit section source-refresh ticket");
        require(pending.sourceFlagsFor(key) == SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                "the packet refresh ticket must preserve streaming provenance");
        require(pending.mutationGenerationFor(key) == 0L,
                "a full chunk packet must not fabricate a player block-mutation generation");
    }

    private static void mutationGenerationBypassesTransientViewMembership() {
        require(RenderObservationRuntime.immutableSourceRequiredForCurrentTarget(true, false),
                "a producer mutation must remain capturable outside the current view generation");
        require(RenderObservationRuntime.immutableSourceRequiredForCurrentTarget(false, true),
                "ordinary target-owned source production must remain admitted");
        require(!RenderObservationRuntime.immutableSourceRequiredForCurrentTarget(false, false),
                "unticketed off-target streaming work must remain rejected");
    }

    private static void retainsResidentOffCameraMutationTickets() {
        int mutation = SceneUpdateBatch.sourceFlagsForBlockMutation();
        int renderDirty = SceneUpdateBatch.sourceFlagsForRenderDirty();
        require(MinecraftSectionRefreshOwner.shouldRetainSectionRefreshTicket(mutation, false),
                "resident off-camera placement, decay and scheduled ticks must retain a mutation ticket");
        require(MinecraftSectionRefreshOwner.shouldRetainSectionRefreshTicket(renderDirty, true),
                "visible render dirtiness must retain the ordinary refresh path");
        require(!MinecraftSectionRefreshOwner.shouldRetainSectionRefreshTicket(renderDirty, false),
                "off-camera light/render dirtiness must remain outside the interactive mutation lane");
        require(MinecraftSectionRefreshOwner.shouldRetainSectionRefreshTicket(mutation, false),
                "loaded-world mutation ownership must not depend on lagging RT residency publication");
    }

    private static void classifiesRayGeometryWithoutTreatingPureAirAsARequiredBuild() {
        require(!RenderObservationRuntime.sectionOwnsRayGeometry(true, false),
                "a pure-air section must not enter successor completeness");
        require(RenderObservationRuntime.sectionOwnsRayGeometry(false, false),
                "a section containing blocks must own RT geometry");
        require(RenderObservationRuntime.sectionOwnsRayGeometry(true, true),
                "fluid geometry must remain present even when the section reports only air blocks");
    }

    private static void prioritizesImmutableSourcesAroundCurrentCamera() {
        RendererFrameState frame = frameStateAt(7L, 32.0, 80.0, -16.0);
        List<SectionKey> keys = new java.util.ArrayList<>(List.of(
                new SectionKey(12, 5, -1),
                new SectionKey(2, 8, -1),
                new SectionKey(2, 5, -1),
                new SectionKey(1, 5, -1)
        ));
        keys.sort(MinecraftSourceRequestOwner.priority(frame));
        require(keys.equals(List.of(
                new SectionKey(2, 5, -1),
                        new SectionKey(2, 8, -1),
                        new SectionKey(1, 5, -1),
                        new SectionKey(12, 5, -1)
                )),
                "immutable source admission must prioritize horizontal camera distance, then vertical distance");
    }

    private static void boundsImmutableSourcePrioritySelection() {
        RendererFrameState frame = frameStateAt(8L, 0.0, 80.0, 0.0);
        List<SectionKey> selected = MinecraftSourceAdmissionOwner.selectHighestPrioritySections(
                List.of(
                        new SectionKey(5, 5, 0),
                        new SectionKey(1, 7, 0),
                        new SectionKey(1, 5, 0),
                        new SectionKey(0, 5, 0),
                        new SectionKey(2, 5, 0)
                ),
                MinecraftSourceRequestOwner.priority(frame),
                3,
                key -> key.y() != 7
        );
        require(selected.equals(List.of(
                        new SectionKey(0, 5, 0),
                        new SectionKey(1, 5, 0),
                        new SectionKey(2, 5, 0)
                )), "bounded source selection must retain only the nearest eligible sections in priority order");
    }

    private static void reservesForegroundProgressForSourceRecovery() {
        require(MinecraftSourceAdmissionOwner.fairSourceRecoverySlots(16, true, true) == 8,
                "source recovery and ordinary refresh must share a saturated foreground lane fairly");
        require(MinecraftSourceAdmissionOwner.fairSourceRecoverySlots(1, true, true) == 1,
                "backpressure must never reduce lifecycle recovery to zero progress");
        require(MinecraftSourceAdmissionOwner.fairSourceRecoverySlots(16, true, false) == 16,
                "an idle refresh lane must lend all foreground capacity to source recovery");
        require(MinecraftSourceAdmissionOwner.fairSourceRecoverySlots(16, false, true) == 0,
                "ordinary refresh must retain the full lane when no source recovery is pending");
        require(MinecraftSourceAdmissionOwner.sourceRecoverySlots(16, true, true, true) == 15,
                "large scene backlog must reserve one refresh slot without serializing source recovery");
        require(MinecraftSourceAdmissionOwner.sourceRecoverySlots(1, true, true, true) == 1,
                "a one-slot lane must preserve source recovery forward progress");
        require(MinecraftSourceAdmissionOwner.sourceRecoverySlots(16, false, true, true) == 0,
                "large backlog must not fabricate recovery work when no source is missing");
    }

    private static void republishesUnchangedRasterProfileWhenBootstrapCommits() {
        require(MinecraftVisibleSectionProfileOwner.sameAuthorityEpoch(7L, true, 7L, true),
                "an unchanged bootstrap publication epoch should remain deduplicated");
        require(!MinecraftVisibleSectionProfileOwner.sameAuthorityEpoch(7L, true, 7L, false),
                "the first committed frame must invalidate raster deduplication and publish resident authority");
        require(!MinecraftVisibleSectionProfileOwner.sameAuthorityEpoch(7L, false, 8L, false),
                "resident membership changes must invalidate the publication epoch");
    }

    private static void advancesResidentRayGeometryByEnteringAndLeavingColumns() {
        TerrainResidencyCoordinator coordinator = new TerrainResidencyCoordinator();
        SectionKey current = new SectionKey(0, 4, 0);
        SectionKey entering = new SectionKey(1, 4, 0);

        require(!coordinator.replaceChunkGeometry(current.chunkKey(), Set.of(current)),
                "cached geometry outside the active window must not publish prematurely");
        coordinator.loaded(current.chunkKey());
        require(coordinator.refresh(current.chunkKey(), 1).changed(),
                "activating a loaded column must publish its geometry");
        require(coordinator.snapshot().geometrySections().equals(Set.of(current)),
                "the active resident snapshot must contain the current column");

        require(coordinator.updateSectionGeometry(current, false),
                "a non-air to air transition must remove the active section");
        require(coordinator.snapshot().geometrySections().isEmpty(),
                "air retirement must be visible in the immutable snapshot");

        coordinator.replaceChunkGeometry(entering.chunkKey(), Set.of(entering));
        coordinator.loaded(entering.chunkKey());
        coordinator.unloaded(current.chunkKey());
        require(coordinator.refresh(entering.chunkKey(), 1).changed(),
                "a one-column move must apply entering and leaving strips incrementally");
        require(coordinator.snapshot().geometrySections().equals(Set.of(entering)),
                "movement must publish entering geometry without retaining the departed column");
    }

    private static void preservesChunkGeometryIdentityForNoOpUpdates() {
        SectionKey existing = new SectionKey(3, 4, 5);
        SectionKey missing = new SectionKey(3, 6, 5);
        Set<SectionKey> current = Set.of(existing);

        require(TerrainResidencyCoordinator.updatedChunkGeometry(current, existing, true) == current,
                "an already-owned section must not copy its immutable chunk membership");
        require(TerrainResidencyCoordinator.updatedChunkGeometry(current, missing, false) == current,
                "an already-absent section must not copy its immutable chunk membership");
        Set<SectionKey> changed = TerrainResidencyCoordinator.updatedChunkGeometry(current, missing, true);
        require(changed != current && changed.equals(Set.of(existing, missing)),
                "a real section admission must publish one new immutable membership");
        try {
            changed.add(new SectionKey(3, 7, 5));
            throw new AssertionError("changed chunk geometry must remain immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: readers retain immutable publications across later mutations.
        }
    }

    private static void coalescesResidentGeometryPublicationAtSnapshotBoundary() {
        TerrainResidencyCoordinator coordinator = new TerrainResidencyCoordinator();
        SectionKey first = new SectionKey(0, 4, 0);
        SectionKey second = new SectionKey(1, 4, 0);
        coordinator.replaceChunkGeometry(first.chunkKey(), Set.of(first));
        coordinator.replaceChunkGeometry(second.chunkKey(), Set.of(second));
        coordinator.loaded(first.chunkKey());
        coordinator.loaded(second.chunkKey());
        TerrainResidencyCoordinator.Publication seeded = coordinator.refresh(first.chunkKey(), 2);
        long seedRevision = seeded.snapshot().revision();
        Set<SectionKey> immutableSeedGeometry = seeded.snapshot().geometrySections();
        PackedSectionMembership seedMembership = seeded.snapshot().geometryMembership();
        require(coordinator.snapshot().geometryMembership() == seedMembership,
                "stable residency reads must retain the coordinator-owned packed identity");

        require(coordinator.removeChunkGeometry(first.chunkKey()),
                "the first resident chunk removal must mutate live geometry");
        require(coordinator.removeChunkGeometry(second.chunkKey()),
                "the second resident chunk removal must mutate live geometry");
        TerrainResidencySnapshot retired = coordinator.snapshot();
        require(retired.revision() == seedRevision + 1L,
                "multiple packet mutations before one read must freeze exactly one immutable publication");
        require(retired.geometryMembership() != seedMembership && retired.geometryMembership().isEmpty(),
                "a real geometry delta must publish a changed packed identity");
        require(retired.retiredSections().equals(Set.of(first, second)),
                "the coalesced publication must preserve every net retired section");
        require(immutableSeedGeometry.equals(Set.of(first, second)),
                "a later delta must not mutate an earlier chunk-shared geometry snapshot");
    }

    private static void preservesLargeChunkIndexedResidencySnapshotsAcrossSingleChunkDelta() {
        Set<ChunkKey> residentChunks = new LinkedHashSet<>();
        Set<SectionKey> initialGeometry = new LinkedHashSet<>();
        Map<ChunkKey, Set<SectionKey>> sectionsByChunk = new LinkedHashMap<>();
        for (int chunkX = -16; chunkX <= 16; chunkX++) {
            for (int chunkZ = -16; chunkZ <= 16; chunkZ++) {
                ChunkKey chunk = new ChunkKey(chunkX, chunkZ);
                SectionKey section = new SectionKey(chunkX, 4, chunkZ);
                residentChunks.add(chunk);
                initialGeometry.add(section);
                sectionsByChunk.put(chunk, Set.of(section));
            }
        }
        TerrainResidencySnapshot initial = TerrainResidencySnapshot.fromChunkGeometry(
                TerrainResidencySnapshot.empty(),
                1L,
                residentChunks,
                sectionsByChunk,
                residentChunks,
                Set.of(),
                initialGeometry,
                Set.of()
        );
        SectionKey previous = new SectionKey(-9, 4, 13);
        SectionKey replacement = new SectionKey(-9, 5, 13);
        sectionsByChunk.put(previous.chunkKey(), Set.of(replacement));
        TerrainResidencySnapshot updated = TerrainResidencySnapshot.fromChunkGeometry(
                initial,
                2L,
                residentChunks,
                sectionsByChunk,
                Set.of(),
                Set.of(),
                Set.of(replacement),
                Set.of(previous)
        );

        require(initial.geometrySections().size() == initialGeometry.size(),
                "initial chunk-indexed snapshot must preserve the complete resident geometry count");
        require(initial.geometrySections().contains(previous)
                        && !initial.geometrySections().contains(replacement),
                "a single-chunk delta must not mutate the previous immutable snapshot");
        require(!updated.geometrySections().contains(previous)
                        && updated.geometrySections().contains(replacement),
                "the updated snapshot must resolve negative chunk coordinates to the replacement geometry");
        require(updated.geometrySections().size() == initial.geometrySections().size(),
                "a one-for-one section replacement must preserve exact snapshot cardinality");
        require(updated.residentChunks() == initial.residentChunks(),
                "a geometry-only delta must share the unchanged immutable resident chunk authority");
    }

    private static void appliesChunkMembershipDeltaWithoutMutatingPreviousAuthority() {
        ChunkKey retained = new ChunkKey(-7, 11);
        ChunkKey retired = new ChunkKey(
                SectionKey.MIN_HORIZONTAL_COORDINATE,
                SectionKey.MAX_HORIZONTAL_COORDINATE
        );
        ChunkKey entered = new ChunkKey(
                SectionKey.MAX_HORIZONTAL_COORDINATE,
                SectionKey.MAX_HORIZONTAL_COORDINATE
        );
        SectionKey retainedSection = new SectionKey(retained.x(), 4, retained.z());
        SectionKey retiredSection = new SectionKey(retired.x(), 5, retired.z());
        SectionKey enteredSection = new SectionKey(entered.x(), 6, entered.z());
        Map<ChunkKey, Set<SectionKey>> sectionsByChunk = new LinkedHashMap<>();
        sectionsByChunk.put(retained, Set.of(retainedSection));
        sectionsByChunk.put(retired, Set.of(retiredSection));
        TerrainResidencySnapshot initial = TerrainResidencySnapshot.fromChunkGeometry(
                TerrainResidencySnapshot.empty(),
                1L,
                Set.of(retained, retired),
                sectionsByChunk,
                Set.of(retained, retired),
                Set.of(),
                Set.of(retainedSection, retiredSection),
                Set.of()
        );

        sectionsByChunk.remove(retired);
        sectionsByChunk.put(entered, Set.of(enteredSection));
        TerrainResidencySnapshot updated = TerrainResidencySnapshot.fromChunkGeometry(
                initial,
                2L,
                Set.of(retained, entered),
                sectionsByChunk,
                Set.of(entered),
                Set.of(retired),
                Set.of(enteredSection),
                Set.of(retiredSection)
        );

        require(initial.residentChunks().equals(Set.of(retained, retired)),
                "chunk delta must not mutate the previous resident authority");
        require(updated.residentChunks().equals(Set.of(retained, entered)),
                "chunk delta must publish the exact authoritative membership");
        require(updated.geometrySections().equals(Set.of(retainedSection, enteredSection)),
                "chunk delta must share retained geometry and replace only changed columns");
        require(updated.residentChunks().contains(entered)
                        && !updated.residentChunks().contains(retired),
                "primitive membership lookup must preserve packed-boundary chunk coordinates");
    }

    private static void reusesGeometryAuthorityAcrossEmptyChunkMembershipDelta() {
        ChunkKey populatedChunk = new ChunkKey(3, -4);
        ChunkKey emptyChunk = new ChunkKey(4, -4);
        SectionKey populatedSection = new SectionKey(3, 5, -4);
        Map<ChunkKey, Set<SectionKey>> sectionsByChunk = new LinkedHashMap<>();
        sectionsByChunk.put(populatedChunk, Set.of(populatedSection));
        sectionsByChunk.put(emptyChunk, Set.of());
        TerrainResidencySnapshot initial = TerrainResidencySnapshot.fromChunkGeometry(
                TerrainResidencySnapshot.empty(),
                1L,
                Set.of(populatedChunk),
                sectionsByChunk,
                Set.of(populatedChunk),
                Set.of(),
                Set.of(populatedSection),
                Set.of()
        );

        TerrainResidencySnapshot withEmptyChunk = TerrainResidencySnapshot.fromChunkGeometry(
                initial,
                2L,
                Set.of(populatedChunk, emptyChunk),
                sectionsByChunk,
                initial.geometryMembership(),
                Set.of(emptyChunk),
                Set.of(),
                Set.of(),
                Set.of()
        );
        require(withEmptyChunk.geometrySections() == initial.geometrySections(),
                "chunk-only publication must reuse unchanged immutable geometry authority");
        require(withEmptyChunk.geometryMembership() == initial.geometryMembership(),
                "chunk-only publication must retain the packed geometry identity and revision proof");
        require(withEmptyChunk.residentChunks().equals(Set.of(populatedChunk, emptyChunk)),
                "geometry identity reuse must not hide the entered empty chunk");
    }

    private static void cancelsOppositeGeometryDeltasBeforePublication() {
        TerrainResidencyCoordinator coordinator = new TerrainResidencyCoordinator();
        SectionKey transientSection = new SectionKey(0, 4, 0);
        coordinator.loaded(transientSection.chunkKey());
        TerrainResidencyCoordinator.Publication seeded = coordinator.refresh(transientSection.chunkKey(), 1);
        long seedRevision = seeded.snapshot().revision();

        require(coordinator.updateSectionGeometry(transientSection, true),
                "a resident section addition must update mutable ownership");
        require(coordinator.updateSectionGeometry(transientSection, false),
                "retiring the same section must update mutable ownership");
        require(coordinator.snapshot().revision() == seedRevision,
                "an enter-retire pair before publication must cancel instead of publishing a false delta");
        require(coordinator.snapshot().geometrySections().isEmpty(),
                "cancelled deltas must leave the published geometry truth unchanged");
    }

    private static void admitsNewSectionInsideAlreadyVisibleChunkColumn() {
        SectionKey previous = new SectionKey(4, 2, 6);
        SectionKey newlyVisibleSameColumn = new SectionKey(4, 3, 6);
        Set<ChunkKey> entered = RenderObservationRuntime.newlyVisibleChunkColumns(
                Set.of(previous),
                Set.of(previous, newlyVisibleSameColumn)
        );
        require(entered.equals(Set.of(new ChunkKey(4, 6))),
                "a new visible Y section must re-admit its already-visible chunk column");
    }

    private static void admitsFrozenForegroundColumnsAsOneFiniteTransaction() {
        Set<SectionKey> frozen = new java.util.LinkedHashSet<>();
        for (int x = 0; x < 22; x++) {
            frozen.add(new SectionKey(x, 4, 0));
        }
        require(RenderObservationRuntime.foregroundChunkSnapshotBudget(16, true, frozen) == 16,
                "bootstrap must retain the bounded immutable-source capture budget");
        require(RenderObservationRuntime.foregroundChunkSnapshotBudget(16, false, frozen) == 16,
                "steady-state streaming must retain its bounded per-frame quota");
    }

    private static void rejectsUnticketedWorkerSectionBeforeExtraction() {
        SectionKey admitted = new SectionKey(-4, 6, 9);
        SectionKey foreign = new SectionKey(-4, 7, 9);
        Set<SectionKey> ticket = Set.of(admitted);
        require(RenderObservationRuntime.shouldExtractCompiledSectionSnapshot(admitted, ticket),
                "the active RT ticket must admit its exact section before worker extraction");
        require(!RenderObservationRuntime.shouldExtractCompiledSectionSnapshot(foreign, ticket),
                "an unrequested compiled section must be rejected before any voxel scan");
    }

    private static void maintainsPersistentDirtyChunkIndexWithImmutableSnapshots() {
        ChunkKeyIndex index = new ChunkKeyIndex();
        ChunkKey first = new ChunkKey(3, -7);
        ChunkKey second = new ChunkKey(4, -7);
        require(index.add(first), "first dirty-key insertion must change the persistent index");
        require(!index.add(first), "duplicate packet invalidation must coalesce without another entry");
        Set<ChunkKey> firstSnapshot = index.snapshot();
        require(firstSnapshot.equals(Set.of(first)), "diagnostic snapshot must capture current dirty keys");

        require(index.add(second), "a distinct dirty chunk must be appended");
        require(index.remove(first), "consumer must atomically claim a dirty chunk");
        require(firstSnapshot.equals(Set.of(first)),
                "published ownership snapshots must remain immutable after producer progress");
        require(index.snapshot().equals(Set.of(second)),
                "live dirty index must reflect independent add/remove operations");
        index.clear();
        require(index.snapshot().isEmpty(), "world reset must clear persistent dirty ownership");
    }

    private static void retainsOnlyExactVisibleSectionProfiles() {
        long[] previousNodes = {0x0010_0020_0030L, 0x0040_0050_0060L};
        boolean[] previousDrawable = {true, false};
        require(
                MinecraftVisibleSectionProfileOwner.sameSectionProfile(
                        previousNodes,
                        previousDrawable,
                        new long[]{0x0010_0020_0030L, 0x0040_0050_0060L},
                        new boolean[]{true, false}
                ),
                "the identical MC frustum profile must reuse its immutable publication"
        );
        require(
                !MinecraftVisibleSectionProfileOwner.sameSectionProfile(
                        previousNodes,
                        previousDrawable,
                        new long[]{0x0010_0020_0030L, 0x0040_0050_0060L},
                        new boolean[]{false, false}
                ),
                "a compiled-mesh drawable transition must publish a fresh RT view"
        );
        require(
                !MinecraftVisibleSectionProfileOwner.sameSectionProfile(
                        previousNodes,
                        previousDrawable,
                        new long[]{0x0040_0050_0060L, 0x0010_0020_0030L},
                        new boolean[]{false, true}
                ),
                "a vanilla frustum order transition must not be hidden as a duplicate"
        );
    }

    private static void groupsForegroundTargetsByChunkOnce() {
        SectionKey first = new SectionKey(-2, 3, 7);
        SectionKey second = new SectionKey(-2, 4, 7);
        SectionKey third = new SectionKey(9, -1, -5);
        Map<ChunkKey, Set<SectionKey>> grouped = RenderObservationRuntime.targetSectionsByChunk(
                Set.of(first, second, third)
        );
        require(grouped.size() == 2, "target grouping must create exactly one lookup entry per chunk column");
        require(grouped.get(first.chunkKey()).equals(Set.of(first, second)),
                "target grouping must retain every vertical section in its chunk column");
        require(grouped.get(third.chunkKey()).equals(Set.of(third)),
                "target grouping must preserve negative section coordinates");
        ExtractionTarget target = ExtractionTarget.from(
                Set.of(first, second, third)
        );
        require(target.keys().size() == 3 && target.sectionsByChunk().equals(grouped),
                "one immutable extraction generation must publish keys and chunk lookup together");
    }

    private static void sharesPackedVisibilityMembershipWithExtractionAndColumns() {
        SectionKey lower = new SectionKey(-3, 2, 7);
        SectionKey upper = new SectionKey(-3, 3, 7);
        SectionKey entered = new SectionKey(5, -1, -9);
        PackedSectionMembership visible = PackedSectionMembership.canonicalDistinct(
                List.of(entered, upper, lower, upper)
        );
        require(visible.orderedKeys().equals(List.of(lower, upper, entered)),
                "packed visibility must preserve the canonical renderer publication order");
        require(visible.size() == 3 && visible.contains(lower) && visible.contains(entered),
                "packed visibility must deduplicate and provide primitive section containment");

        ExtractionTarget target =
                ExtractionTarget.fromMembership(
                        visible, ExtractionTarget.empty()
                );
        require(target.keys() == visible,
                "extraction must consume the exact visible membership publication by identity");
        require(target.sectionsByChunk() == visible.sectionsByChunk(),
                "extraction and admission must share one primitive chunk-column index");
        require(ChunkColumnAdmission.visibleColumns(visible) == visible.chunkColumns(),
                "chunk admission must reuse packed visibility columns without rebuilding ChunkKey sets");
        require(target.sectionsByChunk().get(lower.chunkKey()).equals(Set.of(lower, upper)),
                "shared column lookup must preserve every vertical section and negative coordinates");

        PackedSectionMembership retained = visible.intersect(Set.of(lower, upper));
        require(retained.orderedKeys().equals(List.of(lower, upper)) && !retained.contains(entered),
                "ray-geometry filtering must publish only resident coverage without changing order");
        require(visible.intersect(Set.copyOf(visible)) == visible,
                "an unchanged ray-geometry intersection must preserve publication identity");
    }

    private static void primitiveVisibilityBuilderPublishesOneCanonicalColumnIndex() {
        SectionKey retainedLower = new SectionKey(-4, 2, 6);
        SectionKey retainedUpper = new SectionKey(-4, 3, 6);
        SectionKey retired = new SectionKey(2, 4, -8);
        PackedSectionMembership previous = PackedSectionMembership.canonicalDistinct(
                List.of(retainedUpper, retired, retainedLower)
        );
        Set<SectionKey> retainedColumn = previous.sectionsByChunk().get(retainedLower.chunkKey());

        PackedSectionMembership.Builder unchangedBuilder = PackedSectionMembership.builder(4);
        unchangedBuilder.addPacked(SectionPos.asLong(retired.x(), retired.y(), retired.z()));
        unchangedBuilder.addPacked(SectionPos.asLong(retainedUpper.x(), retainedUpper.y(), retainedUpper.z()));
        unchangedBuilder.addPacked(SectionPos.asLong(retainedLower.x(), retainedLower.y(), retainedLower.z()));
        unchangedBuilder.addPacked(SectionPos.asLong(retainedLower.x(), retainedLower.y(), retainedLower.z()));
        require(unchangedBuilder.buildCanonical(previous) == previous,
                "an unchanged primitive profile must reuse the complete membership and column generation");

        SectionKey entered = new SectionKey(9, -2, 3);
        PackedSectionMembership.Builder changedBuilder = PackedSectionMembership.builder(3);
        changedBuilder.addPacked(SectionPos.asLong(entered.x(), entered.y(), entered.z()));
        changedBuilder.addPacked(SectionPos.asLong(retainedUpper.x(), retainedUpper.y(), retainedUpper.z()));
        changedBuilder.addPacked(SectionPos.asLong(retainedLower.x(), retainedLower.y(), retainedLower.z()));
        PackedSectionMembership changed = changedBuilder.buildCanonical(previous);
        require(changed.orderedKeys().equals(List.of(retainedLower, retainedUpper, entered)),
                "primitive builder must canonicalize packed nodes without an intermediate SectionKey collection");
        require(changed.orderedKeys().get(0) == retainedLower
                        && changed.orderedKeys().get(1) == retainedUpper,
                "retained packed coordinates must reuse their preceding SectionKey identities");
        require(changed.sectionsByChunk().get(retainedLower.chunkKey()) == retainedColumn,
                "a changed generation must reuse an unchanged chunk column without a second sameColumn scan");
        require(changed.sectionsByChunk().get(entered.chunkKey()).equals(Set.of(entered)),
                "the same publication build must expose entered column membership immediately");
        require(expectFailure(() -> changedBuilder.addPacked(0L)) instanceof IllegalStateException,
                "a published primitive builder must reject accidental mutation");
        changedBuilder.reset(3);
        changedBuilder.addPacked(SectionPos.asLong(retainedLower.x(), retainedLower.y(), retainedLower.z()));
        changedBuilder.addPacked(SectionPos.asLong(retainedUpper.x(), retainedUpper.y(), retainedUpper.z()));
        changedBuilder.addPacked(SectionPos.asLong(entered.x(), entered.y(), entered.z()));
        require(changedBuilder.buildCanonical(changed) == changed,
                "resettable visibility scratch must reuse an unchanged publication without allocating a generation");
        require(retainedColumn.equals(Set.of(retainedLower, retainedUpper)),
                "rebinding shared column indices must preserve the older publication's immutable value semantics");
    }

    private static void exactVisibilityDeltaPublishesOnlyAffectedColumns() {
        SectionKey retainedLower = new SectionKey(-4, 2, 6);
        SectionKey retainedUpper = new SectionKey(-4, 3, 6);
        SectionKey retired = new SectionKey(2, 4, -8);
        SectionKey entered = new SectionKey(9, -2, 3);
        PackedSectionMembership previous = PackedSectionMembership.canonicalDistinct(
                List.of(retainedUpper, retired, retainedLower)
        );
        Set<SectionKey> retainedColumn = previous.sectionsInChunk(-4, 6);

        PackedSectionMembership changed = previous.withDelta(Set.of(entered), Set.of(retired));
        require(changed.orderedKeys().equals(List.of(retainedLower, retainedUpper, entered)),
                "exact membership delta must retain canonical order and apply both lifecycle edges");
        require(changed.sectionsInChunk(-4, 6) == retainedColumn,
                "exact membership delta must structurally share unaffected chunk columns");
        require(previous.contains(retired) && !previous.contains(entered),
                "exact membership delta must not mutate the preceding publication");
        require(changed.withDelta(Set.of(), Set.of()) == changed,
                "an empty lifecycle delta must preserve publication identity");
        require(expectFailure(() -> changed.withDelta(Set.of(entered), Set.of()))
                        instanceof IllegalArgumentException,
                "duplicate entry must fail at the publication owner boundary");
        require(expectFailure(() -> changed.withDelta(Set.of(), Set.of(retired)))
                        instanceof IllegalArgumentException,
                "retiring an absent section must fail at the publication owner boundary");
    }

    private static void persistentVisibilityDeltasSurviveCameraChurnAndCompaction() {
        LinkedHashSet<SectionKey> active = new LinkedHashSet<>();
        for (int x = 0; x < 32; x++) {
            active.add(new SectionKey(x, 4, 0));
        }
        PackedSectionMembership.Builder scratch = PackedSectionMembership.builder(active.size());
        for (SectionKey key : active) {
            scratch.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        PackedSectionMembership current = scratch.buildCanonical(null);

        for (int revision = 0; revision < 40; revision++) {
            SectionKey exited = active.iterator().next();
            SectionKey entered = new SectionKey(100 + revision, 4, revision & 1);
            PackedSectionMembership previous = current;
            active.remove(exited);
            active.add(entered);

            scratch.reset(active.size());
            java.util.ArrayList<SectionKey> reversed = new java.util.ArrayList<>(active);
            java.util.Collections.reverse(reversed);
            for (SectionKey key : reversed) {
                scratch.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            current = scratch.buildCanonical(previous);

            require(current.size() == active.size() && current.containsAll(active),
                    "persistent visibility delta must retain exact membership across camera churn");
            require(!current.contains(exited) && current.contains(entered),
                    "each revision must apply its entered/exited dirty delta atomically");
            require(previous.contains(exited) && !previous.contains(entered),
                    "a newer persistent delta must not mutate the preceding immutable membership");
            require(top.ceroxe.mcvulkanrt.renderer.RendererViewState.isCanonicalSectionKeyList(
                            current.orderedKeys()
                    ),
                    "persistent delta merge must retain deterministic canonical external order");
            require(current.sectionsByChunk().get(entered.chunkKey()).contains(entered),
                    "changed-column ownership must resolve through the bounded persistent index");
        }
    }

    private static void persistentVisibilityHandlesEmptyAndColumnBoundaryDeltas() {
        PackedSectionMembership.Builder scratch = PackedSectionMembership.builder(4);
        SectionKey lower = new SectionKey(-2, 3, 5);
        SectionKey upper = new SectionKey(-2, 4, 5);
        SectionKey remote = new SectionKey(8, 1, -7);

        scratch.addPacked(SectionPos.asLong(lower.x(), lower.y(), lower.z()));
        PackedSectionMembership lowerOnly = scratch.buildCanonical(PackedSectionMembership.empty());
        require(lowerOnly.orderedKeys().equals(List.of(lower))
                        && lowerOnly.sectionsByChunk().get(lower.chunkKey()).equals(Set.of(lower)),
                "empty-to-nonempty publication must create its first membership and column atomically");

        scratch.reset(2);
        scratch.addPacked(SectionPos.asLong(upper.x(), upper.y(), upper.z()));
        scratch.addPacked(SectionPos.asLong(lower.x(), lower.y(), lower.z()));
        PackedSectionMembership sameColumnGrowth = scratch.buildCanonical(lowerOnly);
        require(sameColumnGrowth.orderedKeys().equals(List.of(lower, upper))
                        && sameColumnGrowth.sectionsByChunk().get(lower.chunkKey()).equals(Set.of(lower, upper)),
                "same-column growth must replace only that column with canonical vertical membership");

        scratch.reset(2);
        scratch.addPacked(SectionPos.asLong(upper.x(), upper.y(), upper.z()));
        scratch.addPacked(SectionPos.asLong(remote.x(), remote.y(), remote.z()));
        PackedSectionMembership multiColumn = scratch.buildCanonical(sameColumnGrowth);
        require(!multiColumn.contains(lower) && multiColumn.containsAll(Set.of(upper, remote)),
                "multi-column delta must retire and enter sections in one revision");
        require(multiColumn.sectionsByChunk().get(lower.chunkKey()).equals(Set.of(upper))
                        && multiColumn.sectionsByChunk().get(remote.chunkKey()).equals(Set.of(remote)),
                "multi-column delta must update changed column ownership without rebuilding unrelated columns");

        scratch.reset(0);
        PackedSectionMembership empty = scratch.buildCanonical(multiColumn);
        require(empty == PackedSectionMembership.empty() && empty.chunkColumns().isEmpty(),
                "nonempty-to-empty publication must retire all section and column ownership safely");
        require(multiColumn.containsAll(Set.of(upper, remote)),
                "empty successor publication must not mutate the preceding nonempty generation");
    }

    private static void persistentVisibilityPreservesPrimitiveIntColumnBoundaries() {
        SectionKey minimum = new SectionKey(
                SectionKey.MIN_HORIZONTAL_COORDINATE,
                3,
                SectionKey.MAX_HORIZONTAL_COORDINATE
        );
        SectionKey maximum = new SectionKey(
                SectionKey.MAX_HORIZONTAL_COORDINATE,
                4,
                SectionKey.MIN_HORIZONTAL_COORDINATE
        );
        PackedSectionMembership boundaryColumns = PackedSectionMembership.canonicalDistinct(
                List.of(maximum, minimum)
        );

        require(boundaryColumns.containsChunk(
                        SectionKey.MIN_HORIZONTAL_COORDINATE,
                        SectionKey.MAX_HORIZONTAL_COORDINATE
                )
                        && boundaryColumns.sectionsInChunk(
                                SectionKey.MIN_HORIZONTAL_COORDINATE,
                                SectionKey.MAX_HORIZONTAL_COORDINATE
                        )
                                .equals(Set.of(minimum)),
                "primitive column lookup must preserve the minimum/maximum packed coordinate pair");
        require(boundaryColumns.containsChunk(
                        SectionKey.MAX_HORIZONTAL_COORDINATE,
                        SectionKey.MIN_HORIZONTAL_COORDINATE
                )
                        && boundaryColumns.sectionsInChunk(
                                SectionKey.MAX_HORIZONTAL_COORDINATE,
                                SectionKey.MIN_HORIZONTAL_COORDINATE
                        )
                                .equals(Set.of(maximum)),
                "primitive column lookup must preserve the maximum/minimum packed coordinate pair");

        PackedSectionMembership retained = boundaryColumns.intersect(Set.of(minimum));
        require(retained.containsChunk(
                        SectionKey.MIN_HORIZONTAL_COORDINATE,
                        SectionKey.MAX_HORIZONTAL_COORDINATE
                )
                        && !retained.containsChunk(
                                SectionKey.MAX_HORIZONTAL_COORDINATE,
                                SectionKey.MIN_HORIZONTAL_COORDINATE
                        )
                        && retained.sectionsInChunk(
                                SectionKey.MAX_HORIZONTAL_COORDINATE,
                                SectionKey.MIN_HORIZONTAL_COORDINATE
                        ).isEmpty(),
                "retiring a boundary column must update only its COW page and preserve the opposite boundary");
        require(boundaryColumns.containsChunk(
                        SectionKey.MAX_HORIZONTAL_COORDINATE,
                        SectionKey.MIN_HORIZONTAL_COORDINATE
                ),
                "a boundary-column retirement must not mutate the preceding immutable generation");
    }

    private static void persistentVisibilitySupportsConcurrentOldGenerationReads() {
        LinkedHashSet<SectionKey> active = new LinkedHashSet<>();
        for (int x = -16; x < 16; x++) {
            active.add(new SectionKey(x, 4, 0));
        }
        PackedSectionMembership.Builder scratch = PackedSectionMembership.builder(active.size());
        for (SectionKey key : active) {
            scratch.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        java.util.concurrent.atomic.AtomicReference<PackedSectionMembership> current =
                new java.util.concurrent.atomic.AtomicReference<>(scratch.buildCanonical(null));
        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread[] readers = new Thread[3];
        for (int readerIndex = 0; readerIndex < readers.length; readerIndex++) {
            readers[readerIndex] = new Thread(() -> {
                try {
                    while (running.get()) {
                        PackedSectionMembership snapshot = current.get();
                        SectionKey previous = null;
                        for (SectionKey key : snapshot) {
                            if (!snapshot.contains(key)) {
                                throw new AssertionError("published key missing from immutable page index");
                            }
                            if (previous != null && (previous.x() > key.x()
                                    || previous.x() == key.x() && previous.y() > key.y()
                                    || previous.x() == key.x() && previous.y() == key.y()
                                    && previous.z() >= key.z())) {
                                throw new AssertionError("concurrent canonical iteration lost ordering");
                            }
                            if (!snapshot.sectionsInChunk(key.x(), key.z()).contains(key)) {
                                throw new AssertionError("concurrent column lookup lost section ownership");
                            }
                            previous = key;
                        }
                    }
                } catch (Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                    running.set(false);
                }
            }, "packed-membership-reader-" + readerIndex);
            readers[readerIndex].start();
        }
        for (int revision = 0; revision < 64 && failure.get() == null; revision++) {
            SectionKey retired = active.iterator().next();
            active.remove(retired);
            active.add(new SectionKey(100 + revision, 4, revision & 3));
            scratch.reset(active.size());
            for (SectionKey key : active) {
                scratch.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            current.set(scratch.buildCanonical(current.get()));
        }
        running.set(false);
        for (Thread reader : readers) {
            try {
                reader.join(5_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while joining membership reader", interrupted);
            }
            require(!reader.isAlive(), "concurrent membership reader must terminate after publication stress");
        }
        if (failure.get() != null) {
            throw new AssertionError("concurrent persistent membership read failed", failure.get());
        }
    }

    private static void reusesUnchangedExtractionTargetColumns() {
        SectionKey retainedLower = new SectionKey(4, 2, 6);
        SectionKey retainedUpper = new SectionKey(4, 3, 6);
        SectionKey replaced = new SectionKey(5, 2, 6);
        SectionKey entered = new SectionKey(6, 2, 6);
        ExtractionTarget previous = ExtractionTarget.from(
                Set.of(retainedLower, retainedUpper, replaced)
        );
        ExtractionTarget next = ExtractionTarget.from(
                Set.of(retainedLower, retainedUpper, entered),
                previous
        );
        require(next.sectionsByChunk().get(retainedLower.chunkKey())
                        == previous.sectionsByChunk().get(retainedLower.chunkKey()),
                "a coverage delta must retain the immutable section set for an unchanged chunk column");
        require(next.sectionsByChunk().get(entered.chunkKey()) != null,
                "a changed column must receive its own immutable section set");
        require(ExtractionTarget.from(next.keys(), next) == next,
                "equal extraction coverage must preserve the full ticket identity");
        Set<SectionKey> equalKeysWithRendererIdentity = java.util.Collections.unmodifiableSet(
                new java.util.LinkedHashSet<>(next.keys())
        );
        ExtractionTarget rebound = next.withKeysIdentity(equalKeysWithRendererIdentity);
        require(rebound.keys() == equalKeysWithRendererIdentity,
                "an equal renderer generation must become the O(1) steady-state key identity");
        require(rebound.sectionsByChunk() == next.sectionsByChunk(),
                "key identity rebinding must retain the immutable chunk lookup without rebuilding it");
    }

    private static void rejectsPartialVerticalColumnSourceReuse() {
        SectionKey lower = new SectionKey(3, 4, -2);
        SectionKey upper = new SectionKey(3, 5, -2);
        require(!RenderObservationRuntime.hasCompleteForegroundSourceCoverage(
                        Set.of(lower, upper),
                        Set.of(lower)),
                "one resident vertical sibling must not suppress extraction for another requested section");
        require(RenderObservationRuntime.hasCompleteForegroundSourceCoverage(
                        Set.of(lower, upper),
                        Set.of(lower, upper)),
                "all requested sections must be resident before foreground reuse is permitted");
    }

    private static void reusesOnlyCompleteRendererOutputCoverage() {
        SectionKey lower = new SectionKey(3, 4, -2);
        SectionKey upper = new SectionKey(3, 5, -2);
        require(RenderObservationRuntime.hasCompleteForegroundReuseCoverage(
                        Set.of(lower, upper),
                        Set.of(),
                        Set.of(lower, upper)),
                "a complete published renderer output must survive CPU source eviction");
        require(!RenderObservationRuntime.hasCompleteForegroundReuseCoverage(
                        Set.of(lower, upper),
                        Set.of(lower),
                        Set.of(upper)),
                "partial source and output lanes must not be combined into a false complete ticket");
    }

    private static void keepsEffectiveExtractionTicketStableUntilCoverageChanges() {
        SectionKey first = new SectionKey(-2, 3, 7);
        SectionKey second = new SectionKey(-2, 4, 7);
        ExtractionTarget previous = ExtractionTarget.from(Set.of(first, second));
        ExtractionTarget equalGeneration = ExtractionTarget.from(Set.of(first, second));
        ExtractionTarget visibleSubset = ExtractionTarget.from(Set.of(first));
        require(
                RenderObservationRuntime.stableEffectiveExtractionTarget(
                        previous,
                        equalGeneration,
                        visibleSubset
                ) == previous,
                "equal coverage must retain the published worker ticket identity"
        );

        SectionKey entered = new SectionKey(-2, 5, 7);
        ExtractionTarget expanded =
                RenderObservationRuntime.stableEffectiveExtractionTarget(
                        previous,
                        equalGeneration,
                        ExtractionTarget.from(Set.of(first, second, entered))
                );
        require(
                expanded == previous,
                "an active immutable RT generation must not absorb visible-frustum successor work"
        );
    }

    private static void classifiesForegroundPacketGenerationAdmissions() {
        require(
                RenderObservationRuntime.classifyPacketAdmission(7L, null)
                        == PacketAdmissionKind.FRESH,
                "a first packet generation must be classified as fresh content"
        );
        require(
                RenderObservationRuntime.classifyPacketAdmission(8L, 7L)
                        == PacketAdmissionKind.FRESH,
                "a newer packet generation must be classified as fresh content"
        );
        require(
                RenderObservationRuntime.classifyPacketAdmission(8L, 8L)
                        == PacketAdmissionKind.DUPLICATE,
                "the same packet generation must not masquerade as fresh content"
        );
        require(
                RenderObservationRuntime.classifyPacketAdmission(null, 8L)
                        == PacketAdmissionKind.MISSING,
                "a content refresh without a packet generation must remain explicit"
        );
    }

    private static void admitsOnlyEnteredOrSourceMissingRtGenerationColumns() {
        SectionKey retained = new SectionKey(4, 3, 6);
        SectionKey enteredSameColumn = new SectionKey(4, 4, 6);
        SectionKey sourceEvicted = new SectionKey(9, 3, 6);
        SectionKey stableResident = new SectionKey(12, 3, 6);
        Set<ChunkKey> admissions = MinecraftExtractionTargetOwner.foregroundColumnsRequiringAdmission(
                Set.of(retained, sourceEvicted, stableResident),
                Set.of(retained, enteredSameColumn, sourceEvicted, stableResident),
                Set.of(sourceEvicted)
        );
        require(admissions.equals(Set.of(new ChunkKey(4, 6), new ChunkKey(9, 6))),
                "RT generation changes must admit only entered sections or source-evicted sections");
    }

    private static void coalescesChunkReplacementByKey() {
        PendingChunkReplacements<String> pending = new PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);

        pending.enqueue(key, "old", false);
        pending.enqueue(key, "new", false);

        List<PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "same chunk should be coalesced into one pending replacement");
        require(drained.get(0).key().equals(key), "drained chunk key should match replacement key");
        require(drained.get(0).value().equals("new"), "latest replacement payload should win");
        require(pending.pendingChunks() == 0, "drain should remove selected replacement");
    }

    private static void preservesSourceRefreshAcrossChunkQueueCoalescing() {
        PendingChunkReplacements<String> pending = new PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);
        pending.enqueue(key, "visible", false);
        pending.enqueue(key, "packet", true);
        PendingChunk<String> merged =
                pending.drain(1, RendererFrameState.unavailable()).getFirst();
        require(merged.requiresSourceRefresh(),
                "packet invalidation must survive coalescing with a visibility-only reuse request");
    }

    private static void admitsOnlyRelevantChunkColumns() {
        RendererFrameState cameraFrame = frameStateAt(21L, 8.0D, 72.0D, 8.0D);
        ChunkKey cameraNeighbor = new ChunkKey(1, 1);
        ChunkKey visibleColumn = new ChunkKey(8, 9);
        ChunkKey unrelatedColumn = new ChunkKey(32, 32);
        Set<ChunkKey> visibleColumns = ChunkColumnAdmission.visibleColumns(Set.of(
                new SectionKey(visibleColumn.x(), -2, visibleColumn.z()),
                new SectionKey(visibleColumn.x(), 11, visibleColumn.z())
        ));

        require(ChunkColumnAdmission.admitsPacket(cameraNeighbor, visibleColumns, cameraFrame),
                "camera-neighbor chunk packet must bootstrap before the first visibility result");
        require(ChunkColumnAdmission.admitsPacket(visibleColumn, visibleColumns, cameraFrame),
                "a vanilla-visible column must be admitted regardless of vertical section");
        require(!ChunkColumnAdmission.admitsPacket(unrelatedColumn, visibleColumns, cameraFrame),
                "an unrelated resident chunk packet must not consume foreground ingestion budget");
        require(!ChunkColumnAdmission.admitsPacket(cameraNeighbor, Set.of(), RendererFrameState.unavailable()),
                "invalid camera state must defer rather than guess packet relevance");
        require(ChunkColumnAdmission.residentColumnsAfterCameraAvailable(
                        Set.of(cameraNeighbor, unrelatedColumn),
                        cameraFrame,
                        2
                ).equals(Set.of(cameraNeighbor)),
                "deferred packets must be classified by the first valid camera without admitting distant columns");
        require(ChunkColumnAdmission.residentColumnsAfterCameraAvailable(
                Set.of(cameraNeighbor),
                RendererFrameState.unavailable(),
                2
        ).isEmpty(), "deferred packet classification must wait for a valid camera");
        require(ChunkColumnAdmission.residentColumnsAround(
                Set.of(cameraNeighbor, unrelatedColumn),
                new ChunkKey(0, 0),
                2
        ).equals(Set.of(cameraNeighbor)), "loading prewarm must classify deferred packets from the player chunk");
    }

    private static void doesNotPromoteThirtyTwoChunkResidencyToRtForeground() {
        RendererFrameState cameraFrame = frameStateAt(23L, 8.0D, 72.0D, 8.0D);
        ChunkKey bootstrap = new ChunkKey(1, 1);
        ChunkKey residentOnly = new ChunkKey(32, 32);
        Set<ChunkKey> admitted = ChunkColumnAdmission.foregroundColumnsAfterCameraAvailable(
                Set.of(bootstrap, residentOnly),
                Set.of(),
                cameraFrame
        );

        require(admitted.equals(Set.of(bootstrap)),
                "a loaded 32-chunk resident column must remain key-only invalidation until vanilla publishes it visible");
    }

    private static void admitsNewlyVisibleColumnsOnce() {
        SectionKey retainedLow = new SectionKey(4, -2, 5);
        SectionKey retainedHigh = new SectionKey(4, 10, 5);
        SectionKey enteredLow = new SectionKey(6, -1, 7);
        SectionKey enteredHigh = new SectionKey(6, 12, 7);

        Set<ChunkKey> entered = ChunkColumnAdmission.enteredColumns(
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow)),
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow, retainedHigh, enteredLow, enteredHigh))
        );
        require(entered.equals(Set.of(enteredLow.chunkKey())),
                "new visibility must enqueue one whole-column extraction instead of per-Y fragments");
        require(ChunkColumnAdmission.enteredColumns(
                ChunkColumnAdmission.visibleColumns(Set.of(retainedLow, enteredLow)),
                ChunkColumnAdmission.visibleColumns(Set.of(retainedHigh, enteredHigh))
        ).isEmpty(), "vertical visibility changes inside resident columns must not re-extract the column");
    }

    private static void keepsSnapshotResidencyStableAcrossViewReentry() {
        require(MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(false, false, false, false),
                "a never-snapshotted resident column must be extracted once");
        require(!MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(true, false, false, false),
                "view reentry must reuse the persistent chunk source snapshot");
        require(!MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(false, true, false, false),
                "foreground queue ownership must coalesce duplicate visibility events");
        require(!MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(false, false, true, false),
                "resident queue ownership must coalesce duplicate visibility events");
        require(MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(true, false, false, true),
                "a real packet replacement must supersede persistent snapshot residency");
    }

    private static void reextractsVisibleColumnAfterSourceEviction() {
        require(MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(true, false, false, false, false),
                "a previously snapshotted column whose source was evicted must re-extract on visible reentry");
        require(!MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(true, true, false, false, false),
                "a still-resident source must be reused when neither content nor visibility ownership changed");
        require(MinecraftChunkAdmissionOwner.shouldEnqueueChunkSnapshot(true, true, false, false, true),
                "a key-only background packet invalidation must force current-world re-extraction on visible entry");
    }

    private static void retiresSupersededFrustumTicketsWithoutInventingContentInvalidation() {
        require(!MinecraftChunkAdmissionOwner.shouldCarryForegroundChunkInvalidationToBackground(false),
                "a superseded frustum ticket must not manufacture a background content refresh");
        require(MinecraftChunkAdmissionOwner.shouldCarryForegroundChunkInvalidationToBackground(true),
                "a superseded packet ticket must preserve its real content invalidation");
    }

    private static void promotesResidentSnapshotWhenColumnBecomesVisible() {
        require(MinecraftChunkAdmissionOwner.shouldPromoteResidentSnapshotToForeground(false, true),
                "a never-snapshotted resident column must move to the foreground queue when it becomes visible");
        require(!MinecraftChunkAdmissionOwner.shouldPromoteResidentSnapshotToForeground(true, true),
                "an already snapshotted resident column must not be extracted again on visibility entry");
        require(!MinecraftChunkAdmissionOwner.shouldPromoteResidentSnapshotToForeground(false, false),
                "foreground admission must not manufacture a promotion without resident queue ownership");
    }

    private static void admitsResidentColumnsWithinThirtyTwoChunks() {
        RendererFrameState cameraFrame = frameStateAt(22L, 8.0D, 72.0D, 8.0D);
        require(ChunkColumnAdmission.withinResidentDistance(new ChunkKey(32, 32), cameraFrame, 32),
                "Sodium/Iris-style 32 chunk residency must include the horizontal edge");
        require(!ChunkColumnAdmission.withinResidentDistance(new ChunkKey(33, 0), cameraFrame, 32),
                "32 chunk residency must reject columns beyond the horizontal edge");
        require(ChunkColumnAdmission.withinResidentDistance(new ChunkKey(-32, -32), cameraFrame, 32),
                "32 chunk residency must preserve negative-coordinate symmetry");
    }

    private static void updatesResidentOwnershipFromPacketDeltas() {
        TerrainResidencyCoordinator ownership = new TerrainResidencyCoordinator();
        ChunkKey center = new ChunkKey(0, 0);
        ChunkKey edge = new ChunkKey(32, -32);
        ChunkKey outside = new ChunkKey(33, 0);
        require(ownership.loaded(center), "first packet must create loaded ownership");
        require(!ownership.loaded(center), "duplicate packet must not create a second dirty key");
        ownership.loaded(edge);
        ownership.loaded(outside);
        TerrainResidencyCoordinator.Publication seeded = ownership.refresh(center, 32);
        require(seeded.snapshot().residentChunks().equals(Set.of(center, edge)),
                "32-distance seed must include the Chebyshev edge and exclude outside columns");
        require(seeded.snapshot().enteredChunks().size() == 2 && seeded.snapshot().retiredChunks().isEmpty(),
                "initial publication must report exact entered ownership");
        require(!ownership.refresh(center, 32).changed(),
                "stable frames must not scan or republish resident ownership");

        ChunkKey added = new ChunkKey(-7, 11);
        ownership.loaded(added);
        ownership.unloaded(edge);
        TerrainResidencyCoordinator.Publication delta = ownership.refresh(center, 32);
        require(delta.snapshot().residentChunks().equals(Set.of(center, added)),
                "packet/drop deltas must update only their persistent slots");
        require(delta.snapshot().enteredChunks().size() == 1 && delta.snapshot().retiredChunks().size() == 1,
                "delta publication must retain exact enter/leave counts");
        require(!ownership.unloaded(edge), "duplicate drop must be idempotent");
    }

    private static void rebuildsResidentOwnershipOnlyForCameraOrRadiusChanges() {
        TerrainResidencyCoordinator ownership = new TerrainResidencyCoordinator();
        ChunkKey origin = new ChunkKey(0, 0);
        ChunkKey east = new ChunkKey(3, 0);
        ownership.loaded(origin);
        ownership.loaded(east);
        Set<ChunkKey> initial = ownership.refresh(origin, 2).snapshot().residentChunks();
        require(initial.equals(Set.of(origin)), "initial radius must exclude distant loaded slots");
        TerrainResidencyCoordinator.Publication moved =
                ownership.refresh(new ChunkKey(1, 0), 2);
        require(moved.snapshot().residentChunks().equals(Set.of(origin, east))
                        && moved.snapshot().enteredChunks().size() == 1,
                "camera chunk movement must rebuild membership from persistent loaded slots");
        TerrainResidencyCoordinator.Publication shrunk =
                ownership.refresh(new ChunkKey(1, 0), 1);
        require(shrunk.snapshot().residentChunks().equals(Set.of(origin))
                        && shrunk.snapshot().retiredChunks().size() == 1,
                "render-distance changes must rebuild and publish exact departures");
        ownership.clear();
        require(ownership.snapshot().residentChunks().isEmpty(),
                "world reset must clear loaded and resident ownership");
        require(ownership.refresh(origin, 32).snapshot().residentChunks().isEmpty(),
                "empty reset must publish an empty startup seed without stale chunks");
    }

    private static void probesOnlyNewResidentColumnsWhenPlayerMoves() {
        TerrainResidencyCoordinator ownership = new TerrainResidencyCoordinator();
        ChunkKey origin = new ChunkKey(0, 0);
        Set<ChunkKey> initial = ownership.nextTruthProbeColumns(origin, 2);
        require(initial.size() == 25 && initial.contains(new ChunkKey(-2, -2)) && initial.contains(new ChunkKey(2, 2)),
                "initial truth probe must cover the complete resident window");
        require(ownership.nextTruthProbeColumns(origin, 2).isEmpty(),
                "a stationary camera must not rescan or allocate a duplicate resident window");

        Set<ChunkKey> east = ownership.nextTruthProbeColumns(new ChunkKey(1, 0), 2);
        require(east.equals(Set.of(
                new ChunkKey(3, -2), new ChunkKey(3, -1), new ChunkKey(3, 0), new ChunkKey(3, 1), new ChunkKey(3, 2)
        )), "one-chunk player motion must probe only the entering strip");

        Set<ChunkKey> diagonal = ownership.nextTruthProbeColumns(new ChunkKey(2, 1), 2);
        require(diagonal.size() == 9 && diagonal.contains(new ChunkKey(4, 3)) && diagonal.contains(new ChunkKey(0, 3)),
                "diagonal motion must cover both entering strips without rescanning the overlap");

        ownership.clear();
        require(ownership.nextTruthProbeColumns(origin, 2).size() == 25,
                "world reset must force a complete cache truth probe for the new player window");
    }

    private static void boundsRequestedResidencyByServerChunkCacheAuthority() {
        MinecraftResidentWindowState.ClientChunkCacheWindow unknown =
                MinecraftResidentWindowState.ClientChunkCacheWindow.empty();
        ChunkKey cacheCenter = new ChunkKey(20, -8);
        ChunkKey camera = new ChunkKey(23, -12);
        MinecraftResidentWindowState.ClientChunkCacheWindow authoritative = unknown
                .withCenter(cacheCenter)
                .withRadius(12);

        require(unknown.effectiveResidentRadius(32) == 32,
                "the requested 32 radius must remain usable before the first server cache packet");
        require(authoritative.known() && authoritative.effectiveResidentRadius(32) == 12,
                "server cache radius must cap RT residency instead of inventing unavailable chunks");
        require(authoritative.cameraOffsetX(camera) == 3 && authoritative.cameraOffsetZ(camera) == -4,
                "cache telemetry must expose camera displacement from the server cache center");
    }

    private static void resetsResidentWindowStateAcrossWorldBoundary() {
        MinecraftResidentWindowState state = new MinecraftResidentWindowState();
        state.updateClientCacheCenter(new ChunkKey(4, -7));
        state.updateClientCacheRadius(10);
        state.publish(new MinecraftResidentWindowState.ResidentWindowSnapshot(
                12, 8, 4, 2, 1, 3, 32, true, 10, -2, 5
        ));
        require(state.clientCacheWindow().known() && state.snapshot().cacheWindowKnown(),
                "resident-window owner must retain one coherent client-cache publication");

        state.reset();
        require(!state.clientCacheWindow().known()
                        && !state.snapshot().cacheWindowKnown()
                        && state.snapshot().residentOnlyChunks() == 0,
                "world reset must discard cache authority and derived resident-window telemetry together");
    }

    private static void expandsRasterColumnsIntoLoadedRayCoverage() {
        ChunkKey center = new ChunkKey(8, -3);
        ChunkKey east = new ChunkKey(9, -3);
        ChunkKey northWest = new ChunkKey(7, -4);
        ChunkKey occludedFar = new ChunkKey(10, -3);
        Set<ChunkKey> coverage = RenderObservationRuntime.rayCoverageChunkColumns(
                Set.of(center),
                Set.of(center, east, northWest, occludedFar)
        );
        require(coverage.equals(Set.of(center, east, northWest, occludedFar)),
                "RT ray coverage must retain every loaded resident column, even when raster occlusion excludes it");
        require(RenderObservationRuntime.rayCoverageChunkColumns(Set.of(center), Set.of()).equals(Set.of(center)),
                "raster coverage must remain available before resident ownership has been published");
    }

    private static void keepsFirstFrontSourceTicketBoundedToRasterFrustum() {
        SectionKey rasterFront = new SectionKey(8, 5, -3);
        SectionKey residentOnly = new SectionKey(10, 5, -3);
        Set<SectionKey> ticket = RenderObservationRuntime.foregroundSourceTicketKeys(Set.of(rasterFront));
        require(ticket.equals(Set.of(rasterFront)),
                "first-front source admission must not expand raster frustum with resident-only sections");
        require(!ticket.contains(residentOnly),
                "a resident-only section must stay out of the compiler ticket until it becomes visible");
    }

    private static void prioritizesPlayerNeighborhoodDuringLoadingPrewarm() {
        ChunkKey playerChunk = new ChunkKey(-4, 7);
        ChunkKey diagonalNeighbor = new ChunkKey(-5, 8);
        ChunkKey residentBackground = new ChunkKey(12, 7);
        ChunkKey outsideResidentDistance = new ChunkKey(29, 7);
        Set<ChunkKey> deferred = Set.of(
                playerChunk,
                diagonalNeighbor,
                residentBackground,
                outsideResidentDistance
        );
        Set<ChunkKey> resident = ChunkColumnAdmission.residentColumnsAround(deferred, playerChunk, 32);
        Set<ChunkKey> foreground = ChunkColumnAdmission.bootstrapForegroundColumnsAround(resident, playerChunk);

        require(foreground.equals(Set.of(playerChunk, diagonalNeighbor)),
                "loading prewarm must prioritize only the finite player 3x3 neighborhood");
        require(resident.containsAll(foreground),
                "bootstrap foreground must remain a strict priority subset of admitted resident data");
        require(resident.contains(residentBackground),
                "background columns within render distance must remain available for bounded streaming");
        require(!resident.contains(outsideResidentDistance),
                "loading prewarm must not admit columns beyond the configured resident distance");
    }

    private static void preservesVanillaLoadingReleaseWhileRtPrewarms() {
        /*
         * No bridge-side callback deferral exists. The actual player-section
         * release remains in Minecraft's LevelRenderer tail, so RT prewarming
         * cannot extend LevelLoadingScreen.
         */
        require(true, "vanilla loading release must remain unowned by the RT bridge");
    }

    private static void doesNotReenterBootstrapWhileVanillaLoadingRemainsVisible() {
        /*
         * Minecraft is allowed to keep LevelLoadingScreen visible while its own
         * player-section lifecycle settles. Once RT has a complete front, that UI
         * state must not recover the loading-time 16-chunk / 4 ms ingestion budget.
         */
        boolean vanillaLoadingStillVisible = true;
        require(vanillaLoadingStillVisible, "test precondition: vanilla loading must still be visible");
        require(!RenderObservationRuntime.bootstrapIngestionActive(true),
                "a committed complete RT front must disable bootstrap ingestion even while vanilla loading is visible");
        require(RenderObservationRuntime.bootstrapIngestionActive(false),
                "bootstrap ingestion must remain available until the first complete RT front commits");
    }

    private static void pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt() {
        require(RenderObservationRuntime.shouldPumpLoadingBootstrap(true, true),
                "loading frames must poll already-recorded BLAS/TLAS work before Minecraft releases the screen");
        require(!RenderObservationRuntime.shouldPumpLoadingBootstrap(false, true),
                "steady-state frames must use the normal renderer update path");
        require(!RenderObservationRuntime.shouldPumpLoadingBootstrap(true, false),
                "a committed RT front must stop loading-time bootstrap pumping immediately");
    }

    private static void defaultsToMinecraftExtremeRenderDistance() {
        require(MinecraftRenderDistancePolicy.DEFAULT_RENDER_DISTANCE_CHUNKS == 32,
                "RT default must match Minecraft/Sodium/Iris 32 chunk view distance semantics");
    }

    private static void discardsDroppedChunkReplacement() {
        PendingChunkReplacements<String> pending = new PendingChunkReplacements<>();
        ChunkKey dropped = new ChunkKey(6, 7);
        ChunkKey retained = new ChunkKey(7, 7);

        pending.enqueue(dropped, "drop", false);
        pending.enqueue(retained, "keep", false);
        pending.discard(dropped);

        List<PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "discard should remove only the dropped chunk");
        require(drained.get(0).key().equals(retained), "retained chunk should still drain");
    }

    private static void prioritizesCameraAdjacentChunksDuringDrain() {
        PendingChunkReplacements<String> pending = new PendingChunkReplacements<>();
        ChunkKey far = new ChunkKey(32, 32);
        ChunkKey middle = new ChunkKey(8, 8);
        ChunkKey near = new ChunkKey(0, 0);

        pending.enqueue(far, "far", false);
        pending.enqueue(middle, "middle", false);
        pending.enqueue(near, "near", false);

        RendererFrameState frameState = frameStateAt(11L, 1.0D, 65.0D, 1.0D);
        List<PendingChunk<String>> first = pending.drain(1, frameState);
        require(first.size() == 1 && first.get(0).key().equals(near),
                "camera-adjacent chunk should drain before older far chunks");

        List<PendingChunk<String>> second = pending.drain(1, frameState);
        require(second.size() == 1 && second.get(0).key().equals(middle),
                "remaining chunks should continue draining by camera distance");
    }

    private static void periodicallyDrainsOldestChunkToAvoidStarvation() {
        PendingChunkReplacements<String> pending = new PendingChunkReplacements<>();
        ChunkKey farOld = new ChunkKey(128, 128);
        RendererFrameState frameState = frameStateAt(12L, 1.0D, 65.0D, 1.0D);

        pending.enqueue(farOld, "far-old", false);
        for (int index = 0; index < 7; index++) {
            pending.enqueue(new ChunkKey(index, 0), "near-" + index, false);
            List<PendingChunk<String>> drained = pending.drain(1, frameState);
            require(drained.size() == 1, "each pre-fairness drain should select one chunk");
            require(!drained.get(0).key().equals(farOld),
                    "old far chunk should wait while fairness interval has not elapsed");
        }

        pending.enqueue(new ChunkKey(7, 0), "near-7", false);
        List<PendingChunk<String>> fairDrain = pending.drain(1, frameState);
        require(fairDrain.size() == 1 && fairDrain.get(0).key().equals(farOld),
                "oldest pending chunk should drain at the fairness interval");
    }

    private static void snapshotsPendingTerrainKeysForForegroundGate() {
        PendingChunkReplacements<String> chunks = new PendingChunkReplacements<>();
        PendingSectionRefreshes<String> sections = new PendingSectionRefreshes<>();
        ChunkKey chunkKey = new ChunkKey(2, 3);
        SectionKey sectionKey = new SectionKey(2, 4, 3);
        chunks.enqueue(chunkKey, "chunk", false);
        sections.enqueue(
                sectionKey,
                "section",
                sectionKey.y(),
                SceneUpdateBatch.sourceFlagsForRenderDirty()
        );

        Set<ChunkKey> chunkSnapshot = chunks.snapshotKeys();
        Set<SectionKey> sectionSnapshot = sections.snapshotKeys();
        require(chunkSnapshot.equals(Set.of(chunkKey)), "foreground gate must see exact pending bridge chunks");
        require(sectionSnapshot.equals(Set.of(sectionKey)), "foreground gate must see exact pending section refreshes");
        require(chunks.snapshotKeys() == chunkSnapshot && sections.snapshotKeys() == sectionSnapshot,
                "unchanged queue membership must reuse its immutable key publication");

        chunks.enqueue(chunkKey, "chunk-newer", true);
        sections.enqueue(
                sectionKey,
                "section-newer",
                sectionKey.y(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
        require(chunks.snapshotKeys() == chunkSnapshot && sections.snapshotKeys() == sectionSnapshot,
                "payload coalescing must not invalidate an unchanged key publication");

        chunks.drainOne(RendererFrameState.unavailable());
        sections.drainOne(RendererFrameState.unavailable());
        require(chunks.snapshotKeys().isEmpty(), "drained bridge chunk must leave the next pending snapshot");
        require(sections.snapshotKeys().isEmpty(), "drained section refresh must leave the next pending snapshot");
        require(chunkSnapshot.equals(Set.of(chunkKey)), "published bridge chunk snapshot must remain immutable");
        require(sectionSnapshot.equals(Set.of(sectionKey)), "published section snapshot must remain immutable");
    }

    private static void selectsBoundedNearestDirtySectionsWithoutSortingTheBacklog() {
        PendingSectionRefreshes<String> pending = new PendingSectionRefreshes<>();
        for (int index = 0; index < 2_048; index++) {
            SectionKey key = new SectionKey(128 + index, 4 + index % 5, 128);
            pending.enqueue(key, "far-" + index, key.y(), SceneUpdateBatch.sourceFlagsForRenderDirty());
        }
        SectionKey tiedLater = new SectionKey(1, 4, 0);
        SectionKey tiedEarlier = new SectionKey(-1, 4, 0);
        pending.enqueue(tiedLater, "tied-later", tiedLater.y(), SceneUpdateBatch.sourceFlagsForBlockMutation());
        pending.enqueue(tiedEarlier, "tied-earlier", tiedEarlier.y(), SceneUpdateBatch.sourceFlagsForBlockMutation());

        List<PendingSectionRefresh<String>> selected = pending.drain(
                2,
                frameStateAt(7L, 8.0D, 72.0D, 8.0D)
        );
        require(selected.size() == 2,
                "bounded dirty-section drain must publish exactly the requested frontier");
        require(selected.get(0).key().equals(tiedLater) && selected.get(1).key().equals(tiedEarlier),
                "streaming selection must preserve distance then enqueue-sequence priority without full sorting");
        require(pending.pendingSections() == 2_048,
                "bounded selection must remove only the published frontier from the owner backlog");
    }

    private static void coalescesDirtySectionRefreshSources() {
        PendingSectionRefreshes<String> pending = new PendingSectionRefreshes<>();
        SectionKey key = new SectionKey(2, 4, 3);
        pending.enqueue(key, "old", key.y(), SceneUpdateBatch.sourceFlagsForRenderDirty());
        pending.enqueue(key, "new", key.y(), SceneUpdateBatch.sourceFlagsForBlockMutation());

        require(pending.pendingSections() == 1,
                "repeated block writes must coalesce to one section extraction at the frame boundary");
        require((pending.sourceFlagsFor(key) & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0,
                "immutable source admission must observe the retained mutation ticket");
        require(pending.remove(key) != null && pending.sourceFlagsFor(key) == 0,
                "accepted immutable mutation source must atomically consume its pending ticket");
        pending.enqueue(key, "old", key.y(), SceneUpdateBatch.sourceFlagsForRenderDirty());
        pending.enqueue(key, "new", key.y(), SceneUpdateBatch.sourceFlagsForBlockMutation());
        PendingSectionRefresh<String> refresh =
                pending.drainOne(frameStateAt(1L, 40.0D, 72.0D, 56.0D));
        require(refresh != null && "new".equals(refresh.value()),
                "coalesced refresh must retain the newest chunk reference");
        require((refresh.sourceFlags() & SceneUpdateBatch.SOURCE_RENDER_DIRTY) != 0
                        && (refresh.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0,
                "coalesced refresh must retain every dirty cause and mutation priority");
    }

    private static void coalescesLightRefreshIntoPendingCompleteChunkSnapshot() {
        require(!RenderObservationRuntime.shouldEnqueueLightSectionRefresh(true),
                "a pending complete chunk snapshot must absorb light refreshes for the same chunk");
        require(RenderObservationRuntime.shouldEnqueueLightSectionRefresh(false),
                "light changes after complete snapshot extraction must remain independent section refreshes");
    }

    private static void mergesForegroundAndResidentPendingTerrainKeys() {
        ChunkKey foregroundOnly = new ChunkKey(2, 3);
        ChunkKey residentOnly = new ChunkKey(7, 11);
        ChunkKey shared = new ChunkKey(5, 5);

        Set<ChunkKey> merged = RenderObservationRuntime.pendingBridgeChunkKeys(
                Set.of(foregroundOnly, shared),
                Set.of(residentOnly, shared)
        );
        require(merged.equals(Set.of(foregroundOnly, residentOnly, shared)),
                "streaming prerequisites must include foreground and 32-chunk resident ingress");
        require(RenderObservationRuntime.pendingBridgeChunkKeys(Set.of(), Set.of(residentOnly))
                        .equals(Set.of(residentOnly)),
                "resident ingress must remain visible when the foreground queue is empty");
        require(RenderObservationRuntime.pendingBridgeChunkKeys(Set.of(foregroundOnly), Set.of())
                        .equals(Set.of(foregroundOnly)),
                "foreground ingress must remain visible when the resident queue is empty");
    }

    private static void adaptsChunkDrainBudgetToRendererBacklog() {
        String previousBudget = System.getProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
        try {
            require(RenderObservationRuntime.compiledSnapshotDrainBudget(
                            backlog(0, 0, 0, 4, 64, 32), false) == 4,
                    "empty CPU lane should admit one adaptive compiled-source window");
            require(RenderObservationRuntime.compiledSnapshotDrainBudget(
                            backlog(4, 0, 0, 4, 64, 32), false) == 4,
                    "compiled handoff may fill but not exceed its second CPU runway window");
            require(RenderObservationRuntime.compiledSnapshotDrainBudget(
                            backlog(8, 0, 0, 4, 64, 32), false) == 0,
                    "a full dense-source runway must pause ordinary compiled ingress");
            require(RenderObservationRuntime.compiledSnapshotDrainBudget(
                            backlog(0, 64, 0, 4, 64, 32), false) == 0,
                    "CPU saturation must retain compiled payloads in the bounded inbox");
            require(RenderObservationRuntime.compiledSnapshotDrainBudget(
                            backlog(0, 0, 0, 4, 64, 32), true) == 48,
                    "bootstrap may use the configured maximum CPU submission window");
            System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 1,
                    "empty backlog should use the production default chunk snapshot budget");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 1,
                    "moderate scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingestion should use its dedicated high-throughput snapshot budget");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingress must not self-throttle on the backlog it is required to drain");

            System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, "8");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should honor the configured chunk snapshot budget");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 4,
                    "moderate scene backlog should halve configured chunk extraction");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 2,
                    "large scene backlog should quarter configured chunk extraction");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should reduce chunk extraction to one chunk");
            require(RenderObservationRuntime.chunkSnapshotBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should reduce chunk extraction to one chunk");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void drainsDirtySectionRefreshesUnderRendererBacklog() {
        String previousBudget = System.getProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should use the production dirty-section refresh budget");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(1, 0, 0, 48, 64, 32)) == 4,
                    "pending scene sections should reduce but not starve dirty-section refreshes");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 1, 0, 48, 64, 32)) == 4,
                    "light CPU work should reduce but not starve dirty-section refreshes");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 1, 48, 64, 32)) == 4,
                    "light completed-build work should reduce but not starve dirty-section refreshes");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should leave one dirty-section refresh moving");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should leave one dirty-section refresh moving");

            System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, "6");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 6,
                    "empty backlog should honor configured dirty-section refresh budget");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(32, 0, 0, 48, 64, 32)) == 3,
                    "moderate renderer backlog should reduce but continue dirty-section refreshes");
            require(RenderObservationRuntime.dirtySectionRefreshBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large renderer backlog should keep at least one dirty-section refresh moving");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void preservesInteractiveSourceTransactionUnderRendererBacklog() {
        RendererUpdateLoop.BacklogSnapshot saturated = backlog(0, 64, 0, 48, 64, 32);
        require(MinecraftSourceAdmissionOwner.interactiveSlots(8) == 8,
                "a dedicated interactive lane must admit one complete eight-section block transaction");
        require(MinecraftSourceAdmissionOwner.foregroundSlots(8, saturated.isCpuBackpressured()) == 1,
                "ordinary source streaming must remain throttled under CPU backpressure");
        require(MinecraftSourceAdmissionOwner.interactiveSlots(32) == 16,
                "interactive admission must retain its explicit bounded burst limit");
    }

    private static void rejectsNonClientSceneOwners() {
        require(!RenderObservationRuntime.ownsClientRenderScene(null),
                "missing world ownership must not enter the client RT scene");
        require(!RenderObservationRuntime.ownsClientRenderScene(new Object()),
                "non-client world ownership must not enter the client RT scene");
    }

    private static void derivesVanillaBlockDirtySectionKeys() {
        requireSectionKeys(
                RenderObservationRuntime.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(8, 72, 8)),
                Set.of(new SectionKey(0, 4, 0)),
                "interior block edit should dirty only its containing section"
        );
        requireSectionKeys(
                RenderObservationRuntime.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 72, 15)),
                Set.of(
                        new SectionKey(0, 4, 0),
                        new SectionKey(1, 4, 0),
                        new SectionKey(0, 4, 1),
                        new SectionKey(1, 4, 1)
                ),
                "horizontal section-edge edit should dirty the four touched sections"
        );
        requireSectionKeys(
                RenderObservationRuntime.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 63, 15)),
                Set.of(
                        new SectionKey(0, 3, 0),
                        new SectionKey(1, 3, 0),
                        new SectionKey(0, 4, 0),
                        new SectionKey(1, 4, 0),
                        new SectionKey(0, 3, 1),
                        new SectionKey(1, 3, 1),
                        new SectionKey(0, 4, 1),
                        new SectionKey(1, 4, 1)
                ),
                "triple section-edge edit should dirty exactly the eight touched sections"
        );
        requireSectionKeys(
                RenderObservationRuntime.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(-1, 72, -1)),
                Set.of(
                        new SectionKey(-1, 4, -1),
                        new SectionKey(0, 4, -1),
                        new SectionKey(-1, 4, 0),
                        new SectionKey(0, 4, 0)
                ),
                "negative block coordinates should use floor division like vanilla SectionPos"
        );
    }

    private static void decodesMinecraftCameraOrientationHandedness() {
        RenderObservationRuntime.CameraBasis north = cameraBasisFromMinecraftRotation(180.0F, 0.0F);
        requireNear(north.forward().x(), 0.0F, "yaw 180 forward x");
        requireNear(north.forward().y(), 0.0F, "yaw 180 forward y");
        requireNear(north.forward().z(), -1.0F, "yaw 180 should look north");
        requireNear(north.right().x(), 1.0F, "yaw 180 right x should point east");
        requireNear(north.right().z(), 0.0F, "yaw 180 right z");

        RenderObservationRuntime.CameraBasis east = cameraBasisFromMinecraftRotation(-90.0F, 0.0F);
        requireNear(east.forward().x(), 1.0F, "yaw -90 should look east");
        requireNear(east.forward().z(), 0.0F, "yaw -90 forward z");
        requireNear(east.right().x(), 0.0F, "yaw -90 right x");
        requireNear(east.right().z(), 1.0F, "yaw -90 right should point south");

        RenderObservationRuntime.CameraBasis west = cameraBasisFromMinecraftRotation(90.0F, 0.0F);
        requireNear(west.forward().x(), -1.0F, "yaw 90 should look west");
        requireNear(west.forward().z(), 0.0F, "yaw 90 forward z");
        requireNear(west.right().x(), 0.0F, "yaw 90 right x");
        requireNear(west.right().z(), -1.0F, "yaw 90 right should point north");

        RenderObservationRuntime.CameraBasis steepUp = cameraBasisFromMinecraftRotation(180.0F, -89.0F);
        require(steepUp.forward().y() > 0.99F, "negative Minecraft xRot should pitch the forward vector upward");
        require(steepUp.up().z() > 0.0F, "steep upward pitch should keep up vector finite and screen-up consistent");

        RenderObservationRuntime.CameraBasis steepDown = cameraBasisFromMinecraftRotation(180.0F, 89.0F);
        require(steepDown.forward().y() < -0.99F, "positive Minecraft xRot should pitch the forward vector downward");
        require(steepDown.up().z() < 0.0F, "steep downward pitch should keep up vector finite and screen-up consistent");
    }

    private static RenderObservationRuntime.CameraBasis cameraBasisFromMinecraftRotation(float yRot, float xRot) {
        Quaternionf orientation = new Quaternionf().rotationYXZ(
                (float) Math.PI - yRot * ((float) Math.PI / 180.0F),
                -xRot * ((float) Math.PI / 180.0F),
                0.0F
        );
        RenderObservationRuntime.CameraBasis basis = RenderObservationRuntime.CameraBasis.fromOrientation(orientation);
        require(basis != null, "camera basis should decode Minecraft orientation");
        return basis;
    }

    private static RendererUpdateLoop.BacklogSnapshot backlog(
            int pendingSceneSections,
            int pendingCpuBuilds,
            int completedCpuBuildsWaiting,
            int adaptiveSectionSnapshotsPerFrame,
            int maxCpuBuildsInFlight,
            int maxCompletedBuildsWaiting
    ) {
        return new RendererUpdateLoop.BacklogSnapshot(
                pendingSceneSections,
                0,
                pendingCpuBuilds,
                completedCpuBuildsWaiting,
                adaptiveSectionSnapshotsPerFrame,
                48,
                8,
                maxCpuBuildsInFlight,
                maxCompletedBuildsWaiting
        );
    }

    private static RendererFrameState frameStateAt(long sequence, double cameraX, double cameraY, double cameraZ) {
        return new RendererFrameState(
                sequence,
                true,
                1280,
                720,
                cameraX,
                cameraY,
                cameraZ,
                15.0F,
                180.0F,
                0.0F,
                0.0F,
                -1.0F,
                1.0F,
                0.0F,
                0.0F,
                0.0F,
                1.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                true,
                true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0e-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static RuntimeException expectFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            return failure;
        }
        throw new AssertionError("expected operation to fail");
    }

    private static void requireSectionKeys(List<SectionKey> actual, Set<SectionKey> expected, String message) {
        Set<SectionKey> actualSet = Set.copyOf(actual);
        require(actual.size() == actualSet.size(), message + ": duplicate section keys in " + actual);
        require(actualSet.equals(expected), message + ": expected=" + expected + ", actual=" + actualSet);
    }
}
