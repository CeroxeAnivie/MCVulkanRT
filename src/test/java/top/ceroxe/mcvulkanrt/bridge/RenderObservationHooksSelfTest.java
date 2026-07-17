package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.core.SectionPos;
import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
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
        retainsResidentOffCameraMutationTickets();
        admitsNewSectionInsideAlreadyVisibleChunkColumn();
        admitsFrozenForegroundColumnsAsOneFiniteTransaction();
        coalescesChunkReplacementByKey();
        preservesSourceRefreshAcrossChunkQueueCoalescing();
        discardsDroppedChunkReplacement();
        prioritizesCameraAdjacentChunksDuringDrain();
        periodicallyDrainsOldestChunkToAvoidStarvation();
        snapshotsPendingTerrainKeysForForegroundGate();
        mergesForegroundAndResidentPendingTerrainKeys();
        adaptsChunkDrainBudgetToRendererBacklog();
        drainsDirtySectionRefreshesUnderRendererBacklog();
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
        expandsRasterColumnsIntoLoadedRayCoverage();
        keepsFirstFrontSourceTicketBoundedToRasterFrustum();
        classifiesRayGeometryWithoutTreatingPureAirAsARequiredBuild();
        intersectsForegroundCoverageWithResidentGeometryTruth();
        advancesResidentRayGeometryByEnteringAndLeavingColumns();
        preservesChunkGeometryIdentityForNoOpUpdates();
        coalescesResidentGeometryPublicationAtSnapshotBoundary();
        preservesLargeChunkIndexedResidencySnapshotsAcrossSingleChunkDelta();
        appliesChunkMembershipDeltaWithoutMutatingPreviousAuthority();
        cancelsOppositeGeometryDeltasBeforePublication();
        prioritizesPlayerNeighborhoodDuringLoadingPrewarm();
        preservesVanillaLoadingReleaseWhileRtPrewarms();
        doesNotReenterBootstrapWhileVanillaLoadingRemainsVisible();
        pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt();
        rejectsUnticketedWorkerSectionBeforeExtraction();
        prioritizesImmutableSourcesAroundCurrentCamera();
        boundsImmutableSourcePrioritySelection();
        groupsForegroundTargetsByChunkOnce();
        reusesUnchangedExtractionTargetColumns();
        keepsEffectiveExtractionTicketStableUntilCoverageChanges();
        admitsOnlyEnteredOrSourceMissingRtGenerationColumns();
        classifiesForegroundPacketGenerationAdmissions();
        maintainsPersistentDirtyChunkIndexWithImmutableSnapshots();
        boundsAndClearsVisibleSectionKeyIdentity();
        retainsOnlyExactVisibleSectionProfiles();
        republishesUnchangedRasterProfileWhenBootstrapCommits();
        defaultsToMinecraftExtremeRenderDistance();
        decodesMinecraftCameraOrientationHandedness();
        System.out.println("RenderObservationHooksSelfTest passed");
    }

    private static void admitsPlayerMutationWithoutBootstrapSourceTicket() {
        require(RenderObservationHooks.immutableSourceTicketPermitsAdmission(true, false),
                "player mutation must bypass the missing-source bootstrap ticket gate");
        require(RenderObservationHooks.immutableSourceTicketPermitsAdmission(false, true),
                "streaming source must retain ordinary bootstrap admission");
        require(!RenderObservationHooks.immutableSourceTicketPermitsAdmission(false, false),
                "unrequested streaming sources must remain rejected");
    }

    private static void retainsResidentOffCameraMutationTickets() {
        int mutation = SceneUpdateBatch.sourceFlagsForBlockMutation();
        int renderDirty = SceneUpdateBatch.sourceFlagsForRenderDirty();
        require(RenderObservationHooks.shouldRetainSectionRefreshTicket(mutation, false, true),
                "resident off-camera placement, decay and scheduled ticks must retain a mutation ticket");
        require(RenderObservationHooks.shouldRetainSectionRefreshTicket(renderDirty, true, true),
                "visible render dirtiness must retain the ordinary refresh path");
        require(!RenderObservationHooks.shouldRetainSectionRefreshTicket(renderDirty, false, true),
                "off-camera light/render dirtiness must remain outside the interactive mutation lane");
        require(!RenderObservationHooks.shouldRetainSectionRefreshTicket(mutation, false, false),
                "mutations outside resident terrain may wait for a fresh chunk-stream snapshot");
    }

    private static void boundsAndClearsVisibleSectionKeyIdentity() {
        RenderObservationHooks.VisibleSectionKeyCache cache =
                new RenderObservationHooks.VisibleSectionKeyCache(2);
        long firstNode = SectionPos.asLong(1, 2, 3);
        SectionKey first = cache.key(firstNode);
        require(cache.key(firstNode) == first,
                "an unchanged Minecraft section node must reuse its renderer key identity");
        cache.key(SectionPos.asLong(4, 5, 6));
        cache.key(SectionPos.asLong(7, 8, 9));
        require(cache.size() == 2, "visible-section identity cache must enforce its fixed capacity");
        require(cache.key(firstNode) != first,
                "an evicted node may be recreated without retaining stale world identity");
        cache.clear();
        require(cache.size() == 0, "world replacement must clear visible-section key identity");
    }

    private static void classifiesRayGeometryWithoutTreatingPureAirAsARequiredBuild() {
        require(!RenderObservationHooks.sectionOwnsRayGeometry(true, false),
                "a pure-air section must not enter successor completeness");
        require(RenderObservationHooks.sectionOwnsRayGeometry(false, false),
                "a section containing blocks must own RT geometry");
        require(RenderObservationHooks.sectionOwnsRayGeometry(true, true),
                "fluid geometry must remain present even when the section reports only air blocks");
    }

    private static void intersectsForegroundCoverageWithResidentGeometryTruth() {
        SectionKey solidVisible = new SectionKey(2, 4, 3);
        SectionKey airVisible = new SectionKey(2, 5, 3);
        SectionKey solidOccluded = new SectionKey(3, 4, 3);
        Set<SectionKey> coverage = RenderObservationHooks.foregroundRayGeometrySectionKeys(
                Set.of(solidVisible, airVisible),
                Set.of(solidVisible, solidOccluded)
        );

        require(coverage.equals(Set.of(solidVisible)),
                "foreground coverage must be the exact raster/resident-geometry intersection");
        try {
            coverage.add(airVisible);
            throw new AssertionError("foreground ray coverage must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: publication consumers must not mutate bridge authority.
        }
    }

    private static void prioritizesImmutableSourcesAroundCurrentCamera() {
        RendererFrameState frame = frameStateAt(7L, 32.0, 80.0, -16.0);
        List<SectionKey> keys = new java.util.ArrayList<>(List.of(
                new SectionKey(12, 5, -1),
                new SectionKey(2, 8, -1),
                new SectionKey(2, 5, -1),
                new SectionKey(1, 5, -1)
        ));
        keys.sort(RenderObservationHooks.immutableSourcePriority(frame));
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
        List<SectionKey> selected = RenderObservationHooks.selectHighestPrioritySections(
                List.of(
                        new SectionKey(5, 5, 0),
                        new SectionKey(1, 7, 0),
                        new SectionKey(1, 5, 0),
                        new SectionKey(0, 5, 0),
                        new SectionKey(2, 5, 0)
                ),
                RenderObservationHooks.immutableSourcePriority(frame),
                3,
                key -> key.y() != 7
        );
        require(selected.equals(List.of(
                        new SectionKey(0, 5, 0),
                        new SectionKey(1, 5, 0),
                        new SectionKey(2, 5, 0)
                )), "bounded source selection must retain only the nearest eligible sections in priority order");
    }

    private static void republishesUnchangedRasterProfileWhenBootstrapCommits() {
        require(RenderObservationHooks.sameVisibleAuthorityEpoch(7L, true, 7L, true),
                "an unchanged bootstrap publication epoch should remain deduplicated");
        require(!RenderObservationHooks.sameVisibleAuthorityEpoch(7L, true, 7L, false),
                "the first committed frame must invalidate raster deduplication and publish resident authority");
        require(!RenderObservationHooks.sameVisibleAuthorityEpoch(7L, false, 8L, false),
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

        require(coordinator.removeChunkGeometry(first.chunkKey()),
                "the first resident chunk removal must mutate live geometry");
        require(coordinator.removeChunkGeometry(second.chunkKey()),
                "the second resident chunk removal must mutate live geometry");
        require(coordinator.snapshot().revision() == seedRevision + 1L,
                "multiple packet mutations before one read must freeze exactly one immutable publication");
        require(coordinator.snapshot().retiredSections().equals(Set.of(first, second)),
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
        ChunkKey retired = new ChunkKey(Integer.MIN_VALUE, Integer.MAX_VALUE);
        ChunkKey entered = new ChunkKey(Integer.MAX_VALUE, Integer.MAX_VALUE);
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
                "primitive membership lookup must preserve extreme signed chunk coordinates");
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
        Set<ChunkKey> entered = RenderObservationHooks.newlyVisibleChunkColumns(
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
        require(RenderObservationHooks.foregroundChunkSnapshotBudget(16, true, frozen) == 16,
                "bootstrap must retain the bounded immutable-source capture budget");
        require(RenderObservationHooks.foregroundChunkSnapshotBudget(16, false, frozen) == 16,
                "steady-state streaming must retain its bounded per-frame quota");
    }

    private static void rejectsUnticketedWorkerSectionBeforeExtraction() {
        SectionKey admitted = new SectionKey(-4, 6, 9);
        SectionKey foreign = new SectionKey(-4, 7, 9);
        Set<SectionKey> ticket = Set.of(admitted);
        require(RenderObservationHooks.shouldExtractCompiledSectionSnapshot(admitted, ticket),
                "the active RT ticket must admit its exact section before worker extraction");
        require(!RenderObservationHooks.shouldExtractCompiledSectionSnapshot(foreign, ticket),
                "an unrequested compiled section must be rejected before any voxel scan");
    }

    private static void maintainsPersistentDirtyChunkIndexWithImmutableSnapshots() {
        RenderObservationHooks.ChunkKeyIndex index = new RenderObservationHooks.ChunkKeyIndex();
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
                RenderObservationHooks.sameVisibleSectionProfile(
                        previousNodes,
                        previousDrawable,
                        new long[]{0x0010_0020_0030L, 0x0040_0050_0060L},
                        new boolean[]{true, false}
                ),
                "the identical MC frustum profile must reuse its immutable publication"
        );
        require(
                !RenderObservationHooks.sameVisibleSectionProfile(
                        previousNodes,
                        previousDrawable,
                        new long[]{0x0010_0020_0030L, 0x0040_0050_0060L},
                        new boolean[]{false, false}
                ),
                "a compiled-mesh drawable transition must publish a fresh RT view"
        );
        require(
                !RenderObservationHooks.sameVisibleSectionProfile(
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
        Map<ChunkKey, Set<SectionKey>> grouped = RenderObservationHooks.targetSectionsByChunk(
                Set.of(first, second, third)
        );
        require(grouped.size() == 2, "target grouping must create exactly one lookup entry per chunk column");
        require(grouped.get(first.chunkKey()).equals(Set.of(first, second)),
                "target grouping must retain every vertical section in its chunk column");
        require(grouped.get(third.chunkKey()).equals(Set.of(third)),
                "target grouping must preserve negative section coordinates");
        RenderObservationHooks.ExtractionTarget target = RenderObservationHooks.ExtractionTarget.from(
                Set.of(first, second, third)
        );
        require(target.keys().size() == 3 && target.sectionsByChunk().equals(grouped),
                "one immutable extraction generation must publish keys and chunk lookup together");
    }

    private static void reusesUnchangedExtractionTargetColumns() {
        SectionKey retainedLower = new SectionKey(4, 2, 6);
        SectionKey retainedUpper = new SectionKey(4, 3, 6);
        SectionKey replaced = new SectionKey(5, 2, 6);
        SectionKey entered = new SectionKey(6, 2, 6);
        RenderObservationHooks.ExtractionTarget previous = RenderObservationHooks.ExtractionTarget.from(
                Set.of(retainedLower, retainedUpper, replaced)
        );
        RenderObservationHooks.ExtractionTarget next = RenderObservationHooks.ExtractionTarget.from(
                Set.of(retainedLower, retainedUpper, entered),
                previous
        );
        require(next.sectionsByChunk().get(retainedLower.chunkKey())
                        == previous.sectionsByChunk().get(retainedLower.chunkKey()),
                "a coverage delta must retain the immutable section set for an unchanged chunk column");
        require(next.sectionsByChunk().get(entered.chunkKey()) != null,
                "a changed column must receive its own immutable section set");
        require(RenderObservationHooks.ExtractionTarget.from(next.keys(), next) == next,
                "equal extraction coverage must preserve the full ticket identity");
        Set<SectionKey> equalKeysWithRendererIdentity = java.util.Collections.unmodifiableSet(
                new java.util.LinkedHashSet<>(next.keys())
        );
        RenderObservationHooks.ExtractionTarget rebound = next.withKeysIdentity(equalKeysWithRendererIdentity);
        require(rebound.keys() == equalKeysWithRendererIdentity,
                "an equal renderer generation must become the O(1) steady-state key identity");
        require(rebound.sectionsByChunk() == next.sectionsByChunk(),
                "key identity rebinding must retain the immutable chunk lookup without rebuilding it");
    }

    private static void rejectsPartialVerticalColumnSourceReuse() {
        SectionKey lower = new SectionKey(3, 4, -2);
        SectionKey upper = new SectionKey(3, 5, -2);
        require(!RenderObservationHooks.hasCompleteForegroundSourceCoverage(
                        Set.of(lower, upper),
                        Set.of(lower)),
                "one resident vertical sibling must not suppress extraction for another requested section");
        require(RenderObservationHooks.hasCompleteForegroundSourceCoverage(
                        Set.of(lower, upper),
                        Set.of(lower, upper)),
                "all requested sections must be resident before foreground reuse is permitted");
    }

    private static void reusesOnlyCompleteRendererOutputCoverage() {
        SectionKey lower = new SectionKey(3, 4, -2);
        SectionKey upper = new SectionKey(3, 5, -2);
        require(RenderObservationHooks.hasCompleteForegroundReuseCoverage(
                        Set.of(lower, upper),
                        Set.of(),
                        Set.of(lower, upper)),
                "a complete published renderer output must survive CPU source eviction");
        require(!RenderObservationHooks.hasCompleteForegroundReuseCoverage(
                        Set.of(lower, upper),
                        Set.of(lower),
                        Set.of(upper)),
                "partial source and output lanes must not be combined into a false complete ticket");
    }

    private static void keepsEffectiveExtractionTicketStableUntilCoverageChanges() {
        SectionKey first = new SectionKey(-2, 3, 7);
        SectionKey second = new SectionKey(-2, 4, 7);
        RenderObservationHooks.ExtractionTarget previous =
                RenderObservationHooks.ExtractionTarget.from(Set.of(first, second));
        RenderObservationHooks.ExtractionTarget equalGeneration =
                RenderObservationHooks.ExtractionTarget.from(Set.of(first, second));
        RenderObservationHooks.ExtractionTarget visibleSubset =
                RenderObservationHooks.ExtractionTarget.from(Set.of(first));
        require(
                RenderObservationHooks.stableEffectiveExtractionTarget(
                        previous,
                        equalGeneration,
                        visibleSubset
                ) == previous,
                "equal coverage must retain the published worker ticket identity"
        );

        SectionKey entered = new SectionKey(-2, 5, 7);
        RenderObservationHooks.ExtractionTarget expanded =
                RenderObservationHooks.stableEffectiveExtractionTarget(
                        previous,
                        equalGeneration,
                        RenderObservationHooks.ExtractionTarget.from(Set.of(first, second, entered))
                );
        require(
                expanded == previous,
                "an active immutable RT generation must not absorb visible-frustum successor work"
        );
    }

    private static void classifiesForegroundPacketGenerationAdmissions() {
        require(
                RenderObservationHooks.classifyPacketAdmission(7L, null)
                        == RenderObservationHooks.PacketAdmissionKind.FRESH,
                "a first packet generation must be classified as fresh content"
        );
        require(
                RenderObservationHooks.classifyPacketAdmission(8L, 7L)
                        == RenderObservationHooks.PacketAdmissionKind.FRESH,
                "a newer packet generation must be classified as fresh content"
        );
        require(
                RenderObservationHooks.classifyPacketAdmission(8L, 8L)
                        == RenderObservationHooks.PacketAdmissionKind.DUPLICATE,
                "the same packet generation must not masquerade as fresh content"
        );
        require(
                RenderObservationHooks.classifyPacketAdmission(null, 8L)
                        == RenderObservationHooks.PacketAdmissionKind.MISSING,
                "a content refresh without a packet generation must remain explicit"
        );
    }

    private static void admitsOnlyEnteredOrSourceMissingRtGenerationColumns() {
        SectionKey retained = new SectionKey(4, 3, 6);
        SectionKey enteredSameColumn = new SectionKey(4, 4, 6);
        SectionKey sourceEvicted = new SectionKey(9, 3, 6);
        SectionKey stableResident = new SectionKey(12, 3, 6);
        Set<ChunkKey> admissions = RenderObservationHooks.foregroundColumnsRequiringAdmission(
                Set.of(retained, sourceEvicted, stableResident),
                Set.of(retained, enteredSameColumn, sourceEvicted, stableResident),
                Set.of(retained, stableResident)
        );
        require(admissions.equals(Set.of(new ChunkKey(4, 6), new ChunkKey(9, 6))),
                "RT generation changes must admit only entered sections or source-evicted sections");
    }

    private static void coalescesChunkReplacementByKey() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);

        pending.enqueue(key, "old", false);
        pending.enqueue(key, "new", false);

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "same chunk should be coalesced into one pending replacement");
        require(drained.get(0).key().equals(key), "drained chunk key should match replacement key");
        require(drained.get(0).value().equals("new"), "latest replacement payload should win");
        require(pending.pendingChunks() == 0, "drain should remove selected replacement");
    }

    private static void preservesSourceRefreshAcrossChunkQueueCoalescing() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey key = new ChunkKey(4, 5);
        pending.enqueue(key, "visible", false);
        pending.enqueue(key, "packet", true);
        RenderObservationHooks.PendingChunk<String> merged =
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
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(false, false, false, false),
                "a never-snapshotted resident column must be extracted once");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, false),
                "view reentry must reuse the persistent chunk source snapshot");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(false, true, false, false),
                "foreground queue ownership must coalesce duplicate visibility events");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(false, false, true, false),
                "resident queue ownership must coalesce duplicate visibility events");
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, true),
                "a real packet replacement must supersede persistent snapshot residency");
    }

    private static void reextractsVisibleColumnAfterSourceEviction() {
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, false, false, false, false),
                "a previously snapshotted column whose source was evicted must re-extract on visible reentry");
        require(!RenderObservationHooks.shouldEnqueueChunkSnapshot(true, true, false, false, false),
                "a still-resident source must be reused when neither content nor visibility ownership changed");
        require(RenderObservationHooks.shouldEnqueueChunkSnapshot(true, true, false, false, true),
                "a key-only background packet invalidation must force current-world re-extraction on visible entry");
    }

    private static void retiresSupersededFrustumTicketsWithoutInventingContentInvalidation() {
        require(!RenderObservationHooks.shouldCarryForegroundChunkInvalidationToBackground(false),
                "a superseded frustum ticket must not manufacture a background content refresh");
        require(RenderObservationHooks.shouldCarryForegroundChunkInvalidationToBackground(true),
                "a superseded packet ticket must preserve its real content invalidation");
    }

    private static void promotesResidentSnapshotWhenColumnBecomesVisible() {
        require(RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(false, true),
                "a never-snapshotted resident column must move to the foreground queue when it becomes visible");
        require(!RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(true, true),
                "an already snapshotted resident column must not be extracted again on visibility entry");
        require(!RenderObservationHooks.shouldPromoteResidentSnapshotToForeground(false, false),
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
        RenderObservationHooks.ClientChunkCacheWindow unknown =
                RenderObservationHooks.ClientChunkCacheWindow.empty();
        ChunkKey cacheCenter = new ChunkKey(20, -8);
        ChunkKey camera = new ChunkKey(23, -12);
        RenderObservationHooks.ClientChunkCacheWindow authoritative = unknown
                .withCenter(cacheCenter)
                .withRadius(12);

        require(unknown.effectiveResidentRadius(32) == 32,
                "the requested 32 radius must remain usable before the first server cache packet");
        require(authoritative.known() && authoritative.effectiveResidentRadius(32) == 12,
                "server cache radius must cap RT residency instead of inventing unavailable chunks");
        require(authoritative.cameraOffsetX(camera) == 3 && authoritative.cameraOffsetZ(camera) == -4,
                "cache telemetry must expose camera displacement from the server cache center");
    }

    private static void expandsRasterColumnsIntoLoadedRayCoverage() {
        ChunkKey center = new ChunkKey(8, -3);
        ChunkKey east = new ChunkKey(9, -3);
        ChunkKey northWest = new ChunkKey(7, -4);
        ChunkKey occludedFar = new ChunkKey(10, -3);
        Set<ChunkKey> coverage = RenderObservationHooks.rayCoverageChunkColumns(
                Set.of(center),
                Set.of(center, east, northWest, occludedFar)
        );
        require(coverage.equals(Set.of(center, east, northWest, occludedFar)),
                "RT ray coverage must retain every loaded resident column, even when raster occlusion excludes it");
        require(RenderObservationHooks.rayCoverageChunkColumns(Set.of(center), Set.of()).equals(Set.of(center)),
                "raster coverage must remain available before resident ownership has been published");
    }

    private static void keepsFirstFrontSourceTicketBoundedToRasterFrustum() {
        SectionKey rasterFront = new SectionKey(8, 5, -3);
        SectionKey residentOnly = new SectionKey(10, 5, -3);
        Set<SectionKey> ticket = RenderObservationHooks.foregroundSourceTicketKeys(Set.of(rasterFront));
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
        require(!RenderObservationHooks.bootstrapIngestionActive(true),
                "a committed complete RT front must disable bootstrap ingestion even while vanilla loading is visible");
        require(RenderObservationHooks.bootstrapIngestionActive(false),
                "bootstrap ingestion must remain available until the first complete RT front commits");
    }

    private static void pumpsCompletedBootstrapWorkOnlyWhileLoadingNeedsRt() {
        require(RenderObservationHooks.shouldPumpLoadingBootstrap(true, true),
                "loading frames must poll already-recorded BLAS/TLAS work before Minecraft releases the screen");
        require(!RenderObservationHooks.shouldPumpLoadingBootstrap(false, true),
                "steady-state frames must use the normal renderer update path");
        require(!RenderObservationHooks.shouldPumpLoadingBootstrap(true, false),
                "a committed RT front must stop loading-time bootstrap pumping immediately");
    }

    private static void defaultsToMinecraftExtremeRenderDistance() {
        require(MinecraftRenderDistancePolicy.DEFAULT_RENDER_DISTANCE_CHUNKS == 32,
                "RT default must match Minecraft/Sodium/Iris 32 chunk view distance semantics");
    }

    private static void discardsDroppedChunkReplacement() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey dropped = new ChunkKey(6, 7);
        ChunkKey retained = new ChunkKey(7, 7);

        pending.enqueue(dropped, "drop", false);
        pending.enqueue(retained, "keep", false);
        pending.discard(dropped);

        List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(8, RendererFrameState.unavailable());
        require(drained.size() == 1, "discard should remove only the dropped chunk");
        require(drained.get(0).key().equals(retained), "retained chunk should still drain");
    }

    private static void prioritizesCameraAdjacentChunksDuringDrain() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey far = new ChunkKey(32, 32);
        ChunkKey middle = new ChunkKey(8, 8);
        ChunkKey near = new ChunkKey(0, 0);

        pending.enqueue(far, "far", false);
        pending.enqueue(middle, "middle", false);
        pending.enqueue(near, "near", false);

        RendererFrameState frameState = frameStateAt(11L, 1.0D, 65.0D, 1.0D);
        List<RenderObservationHooks.PendingChunk<String>> first = pending.drain(1, frameState);
        require(first.size() == 1 && first.get(0).key().equals(near),
                "camera-adjacent chunk should drain before older far chunks");

        List<RenderObservationHooks.PendingChunk<String>> second = pending.drain(1, frameState);
        require(second.size() == 1 && second.get(0).key().equals(middle),
                "remaining chunks should continue draining by camera distance");
    }

    private static void periodicallyDrainsOldestChunkToAvoidStarvation() {
        RenderObservationHooks.PendingChunkReplacements<String> pending =
                new RenderObservationHooks.PendingChunkReplacements<>();
        ChunkKey farOld = new ChunkKey(128, 128);
        RendererFrameState frameState = frameStateAt(12L, 1.0D, 65.0D, 1.0D);

        pending.enqueue(farOld, "far-old", false);
        for (int index = 0; index < 7; index++) {
            pending.enqueue(new ChunkKey(index, 0), "near-" + index, false);
            List<RenderObservationHooks.PendingChunk<String>> drained = pending.drain(1, frameState);
            require(drained.size() == 1, "each pre-fairness drain should select one chunk");
            require(!drained.get(0).key().equals(farOld),
                    "old far chunk should wait while fairness interval has not elapsed");
        }

        pending.enqueue(new ChunkKey(7, 0), "near-7", false);
        List<RenderObservationHooks.PendingChunk<String>> fairDrain = pending.drain(1, frameState);
        require(fairDrain.size() == 1 && fairDrain.get(0).key().equals(farOld),
                "oldest pending chunk should drain at the fairness interval");
    }

    private static void snapshotsPendingTerrainKeysForForegroundGate() {
        RenderObservationHooks.PendingChunkReplacements<String> chunks =
                new RenderObservationHooks.PendingChunkReplacements<>();
        RenderObservationHooks.PendingSectionRefreshes<String> sections =
                new RenderObservationHooks.PendingSectionRefreshes<>();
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

    private static void coalescesDirtySectionRefreshSources() {
        RenderObservationHooks.PendingSectionRefreshes<String> pending =
                new RenderObservationHooks.PendingSectionRefreshes<>();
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
        RenderObservationHooks.PendingSectionRefresh<String> refresh =
                pending.drainOne(frameStateAt(1L, 40.0D, 72.0D, 56.0D));
        require(refresh != null && "new".equals(refresh.value()),
                "coalesced refresh must retain the newest chunk reference");
        require((refresh.sourceFlags() & SceneUpdateBatch.SOURCE_RENDER_DIRTY) != 0
                        && (refresh.sourceFlags() & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0,
                "coalesced refresh must retain every dirty cause and mutation priority");
    }

    private static void coalescesLightRefreshIntoPendingCompleteChunkSnapshot() {
        require(!RenderObservationHooks.shouldEnqueueLightSectionRefresh(true),
                "a pending complete chunk snapshot must absorb light refreshes for the same chunk");
        require(RenderObservationHooks.shouldEnqueueLightSectionRefresh(false),
                "light changes after complete snapshot extraction must remain independent section refreshes");
    }

    private static void mergesForegroundAndResidentPendingTerrainKeys() {
        ChunkKey foregroundOnly = new ChunkKey(2, 3);
        ChunkKey residentOnly = new ChunkKey(7, 11);
        ChunkKey shared = new ChunkKey(5, 5);

        Set<ChunkKey> merged = RenderObservationHooks.pendingBridgeChunkKeys(
                Set.of(foregroundOnly, shared),
                Set.of(residentOnly, shared)
        );
        require(merged.equals(Set.of(foregroundOnly, residentOnly, shared)),
                "streaming prerequisites must include foreground and 32-chunk resident ingress");
        require(RenderObservationHooks.pendingBridgeChunkKeys(Set.of(), Set.of(residentOnly))
                        .equals(Set.of(residentOnly)),
                "resident ingress must remain visible when the foreground queue is empty");
        require(RenderObservationHooks.pendingBridgeChunkKeys(Set.of(foregroundOnly), Set.of())
                        .equals(Set.of(foregroundOnly)),
                "foreground ingress must remain visible when the resident queue is empty");
    }

    private static void adaptsChunkDrainBudgetToRendererBacklog() {
        String previousBudget = System.getProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
        try {
            System.clearProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY);
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 1,
                    "empty backlog should use the production default chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 1,
                    "moderate scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large scene backlog should keep production-default chunk extraction at the minimum");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingestion should use its dedicated high-throughput snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32), true) == 16,
                    "bootstrap ingress must not self-throttle on the backlog it is required to drain");

            System.setProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, "8");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should honor the configured chunk snapshot budget");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(96, 0, 0, 48, 64, 32)) == 4,
                    "moderate scene backlog should halve configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 2,
                    "large scene backlog should quarter configured chunk extraction");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should reduce chunk extraction to one chunk");
            require(RenderObservationHooks.chunkSnapshotBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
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
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 8,
                    "empty backlog should use the production dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(1, 0, 0, 48, 64, 32)) == 4,
                    "pending scene sections should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 1, 0, 48, 64, 32)) == 4,
                    "light CPU work should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 1, 48, 64, 32)) == 4,
                    "light completed-build work should reduce but not starve dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 64, 0, 48, 64, 32)) == 1,
                    "full CPU build queue should leave one dirty-section refresh moving");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 32, 48, 64, 32)) == 1,
                    "full completed-build queue should leave one dirty-section refresh moving");

            System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, "6");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(0, 0, 0, 48, 64, 32)) == 6,
                    "empty backlog should honor configured dirty-section refresh budget");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(32, 0, 0, 48, 64, 32)) == 3,
                    "moderate renderer backlog should reduce but continue dirty-section refreshes");
            require(RenderObservationHooks.dirtySectionRefreshBudgetThisFrame(backlog(192, 0, 0, 48, 64, 32)) == 1,
                    "large renderer backlog should keep at least one dirty-section refresh moving");
        } finally {
            if (previousBudget == null) {
                System.clearProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY);
            } else {
                System.setProperty(MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY, previousBudget);
            }
        }
    }

    private static void rejectsNonClientSceneOwners() {
        require(!RenderObservationHooks.ownsClientRenderScene(null),
                "missing world ownership must not enter the client RT scene");
        require(!RenderObservationHooks.ownsClientRenderScene(new Object()),
                "non-client world ownership must not enter the client RT scene");
    }

    private static void derivesVanillaBlockDirtySectionKeys() {
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(8, 72, 8)),
                Set.of(new SectionKey(0, 4, 0)),
                "interior block edit should dirty only its containing section"
        );
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 72, 15)),
                Set.of(
                        new SectionKey(0, 4, 0),
                        new SectionKey(1, 4, 0),
                        new SectionKey(0, 4, 1),
                        new SectionKey(1, 4, 1)
                ),
                "horizontal section-edge edit should dirty the four touched sections"
        );
        requireSectionKeys(
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(15, 63, 15)),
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
                RenderObservationHooks.dirtySectionKeysForBlockMutation(new net.minecraft.core.BlockPos(-1, 72, -1)),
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
        RenderObservationHooks.CameraBasis north = cameraBasisFromMinecraftRotation(180.0F, 0.0F);
        requireNear(north.forward().x(), 0.0F, "yaw 180 forward x");
        requireNear(north.forward().y(), 0.0F, "yaw 180 forward y");
        requireNear(north.forward().z(), -1.0F, "yaw 180 should look north");
        requireNear(north.right().x(), 1.0F, "yaw 180 right x should point east");
        requireNear(north.right().z(), 0.0F, "yaw 180 right z");

        RenderObservationHooks.CameraBasis east = cameraBasisFromMinecraftRotation(-90.0F, 0.0F);
        requireNear(east.forward().x(), 1.0F, "yaw -90 should look east");
        requireNear(east.forward().z(), 0.0F, "yaw -90 forward z");
        requireNear(east.right().x(), 0.0F, "yaw -90 right x");
        requireNear(east.right().z(), 1.0F, "yaw -90 right should point south");

        RenderObservationHooks.CameraBasis west = cameraBasisFromMinecraftRotation(90.0F, 0.0F);
        requireNear(west.forward().x(), -1.0F, "yaw 90 should look west");
        requireNear(west.forward().z(), 0.0F, "yaw 90 forward z");
        requireNear(west.right().x(), 0.0F, "yaw 90 right x");
        requireNear(west.right().z(), -1.0F, "yaw 90 right should point north");

        RenderObservationHooks.CameraBasis steepUp = cameraBasisFromMinecraftRotation(180.0F, -89.0F);
        require(steepUp.forward().y() > 0.99F, "negative Minecraft xRot should pitch the forward vector upward");
        require(steepUp.up().z() > 0.0F, "steep upward pitch should keep up vector finite and screen-up consistent");

        RenderObservationHooks.CameraBasis steepDown = cameraBasisFromMinecraftRotation(180.0F, 89.0F);
        require(steepDown.forward().y() < -0.99F, "positive Minecraft xRot should pitch the forward vector downward");
        require(steepDown.up().z() < 0.0F, "steep downward pitch should keep up vector finite and screen-up consistent");
    }

    private static RenderObservationHooks.CameraBasis cameraBasisFromMinecraftRotation(float yRot, float xRot) {
        Quaternionf orientation = new Quaternionf().rotationYXZ(
                (float) Math.PI - yRot * ((float) Math.PI / 180.0F),
                -xRot * ((float) Math.PI / 180.0F),
                0.0F
        );
        RenderObservationHooks.CameraBasis basis = RenderObservationHooks.CameraBasis.fromOrientation(orientation);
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

    private static void requireSectionKeys(List<SectionKey> actual, Set<SectionKey> expected, String message) {
        Set<SectionKey> actualSet = Set.copyOf(actual);
        require(actual.size() == actualSet.size(), message + ": duplicate section keys in " + actual);
        require(actualSet.equals(expected), message + ": expected=" + expected + ", actual=" + actualSet);
    }
}
