package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class SceneDatabaseSelfTest {
    private SceneDatabaseSelfTest() {
    }

    public static void main(String[] args) {
        drainsPendingUpdatesAtomically();
        handlesNegativeBlockCoordinates();
        expandsSmallRangesAndProtectsHugeRanges();
        handlesRangeNearIntegerLimit();
        renderDirtyMarksDoNotRebuildSceneByDefault();
        renderDirtyCompatibilityModeCanRebuildScene();
        repeatedKeysCanBeMarkedAfterDrain();
        drainsChunkSnapshotsWithDirtyBatch();
        identicalChunkSnapshotsDoNotDirtySceneAgain();
        unloadsChunkSnapshotsWithRemovalBatch();
        replacesChunkSnapshotAndRemovesStaleSections();
        replacesStreamingChunkSnapshotAndRemovesStaleSections();
        foregroundSectionMergePreservesUnrequestedColumnOwnership();
        foregroundReplacementReportsOnlyRequestedOmissions();
        commitsStreamingChunkBatchesAfterNeighborhoodSettlement();
        distinguishesDirectStreamingFromNeighborDependencyRebuilds();
        omittedChunkSnapshotSectionsRemoveStaleSections();
        residentWindowDepartureRetiresRendererWorldSections();
        authoritativeRetirementSurvivesSourceCacheEviction();
        evictsNonVisibleResidentSourcesWithinBudget();
        protectsPendingSourcesUntilAtomicDrain();
        protectsRendererInFlightSourcesUntilCpuPublication();
        reportsBlockedEvictionOwnershipExactly();
        reusesOwnershipPublicationUntilOwnedFactsChange();
        requiresEveryRequestedSectionForSourceReuse();
        classifiesMissingResidentSectionSourcesExactly();
        publishesResidentSourceMembershipIncrementally();
        requeuesResidentSourcesAfterCpuMeshStagingEviction();
        distinguishesResidentCountFromCapacityLimit();
        reportsSceneLockTelemetryByStage();
        replacesSingleBlockMutationSectionSnapshot();
        removesSingleBlockMutationSectionSnapshotWhenItTurnsEmpty();
        protectsSectionVoxelSnapshotImmutability();
        protectsSectionSnapshotAccessorImmutability();
        compressesUniformSectionSnapshotStorage();
        palettePacksNonUniformSnapshotStorage();
        reusesVoxelPageBuildersWithoutAliasingPublications();
        sharesImmutableVoxelPagesAcrossBuildersAndThreads();
        encodesSectionSnapshotsAsPaletteRle();
        protectsEncodedSnapshotAccessorImmutability();
        preservesCapturedBlockTintLayersThroughEncoding();
        reportsMaterialFactsForEncodedSections();
        appliesSceneBatchesToMaterialCache();
        productionMaterialCacheDoesNotRetainEncodedVoxelCopies();
        tracksMaterialCacheBudgetPressure();
        evictsOldMaterialStagingWhenBudgetIsExceeded();
        buildsConservativeSectionGeometry();
        cullsFacesAcrossSectionBoundaries();
        cullsInternalSameLiquidFacesDuringMeshing();
        cullsSameFluidTypeWithDifferentLegacyStatesDuringMeshing();
        cullsSameLiquidFacesAcrossSectionBoundaries();
        cullsSameFluidTypeAcrossSectionBoundariesWithDifferentLegacyStates();
        separatesWaterloggedBlockFacesFromFluidFaces();
        usesDedicatedFluidTintForWaterloggedFluidFaces();
        usesFluidRendererMaxLightForLiquidFaces();
        usesVanillaFluidFaceOcclusionAgainstSolidBlocks();
        keepsVanillaFluidFacesAgainstShapeEmptyNeighbors();
        emitsDynamicFluidSurfaceHeights();
        samplesVanillaEmptyNonFluidNeighborsForFluidCornerHeights();
        excludesVanillaSolidNeighborsFromFluidCornerHeights();
        ignoresDiagonalOnlyFluidForVanillaCornerHeights();
        samplesCrossSectionFluidCornerHeightsFromCompleteNeighborhood();
        marksNeighborSectionsDirtyWhenBoundaryDependenciesChange();
        identicalBoundarySnapshotsDoNotRedirtyNeighbors();
        marksDiagonalNeighborSectionsDirtyForCornerDependencies();
        compiledBoundaryOwnsNeighborGenerationUntilCenterRefresh();
        buildsSnapshotGeometryEquivalentToEncodedGeometry();
        packedLightingMatchesReferenceLighting();
        sectionMesherScratchDoesNotLeakAcrossBuilds();
        preservesRendererMaterialFactsThroughMeshing();
        usesExteriorPackedLightForVisibleFaces();
        usesAdjacentExteriorPackedLightWhenDirectExteriorLightIsStale();
        skipsInvisibleNonFluidBlocksDuringMeshing();
        appliesEncodedSectionsToGeometryCache();
        tracksGeometryCacheBudgetPressure();
        evictsOldGeometryStagingWhenBudgetIsExceeded();
        productionGeometryStagingDoesNotRetainCommittedFaces();
        buildsTriangleMeshFromSectionGeometry();
        buildsTriangleMeshDirectlyFromPrimitiveStaging();
        workerMeshPublishesOneCompactMaterialIdentity();
        keepsBakedModelLightingDirectionsWhenCubeFacesAreCulled();
        reusesCompleteSectionModelFactsDuringMeshBuild();
        emitsBakedModelQuadsWithPerDirectionLightingAndVanillaCull();
        emitsBakedModelQuadsWithVanillaPerQuadTintLayers();
        emitsBakedFlatCutoutQuadsAsMaskedGeometry();
        preservesBakedTranslucentLayerWithoutCutoutClassification();
        resolvesLiquidFacesThroughFluidTextureResolver();
        resolvesFlowingFluidTopFacesAsFlowingMaterials();
        reordersStillFluidTopUvsToVanillaVertexOrder();
        usesVanillaFluidSideUvsFromSurfaceHeights();
        resolvesFluidOverlaySideFacesAsOverlayMaterials();
        tintsNonEmissiveLiquidParticleFallbacks();
        emitsOutwardTriangleWindingForEachFaceDirection();
        appliesGeometryBatchesToMeshCache();
        tracksMeshCacheBudgetPressure();
        evictsSupersededRenderableMeshStagingWhenBudgetIsExceeded();
        tracksKnownRenderableMeshSectionsAcrossBudgetPressure();
        tracksResolvedEmptyTopologyAcrossStagingRelease();
        distinguishesTopologyLedgerFromRecoverableOutputOwnership();
        snapshotsRenderableMeshBackfillFromRetainedCpuStaging();
        releasesTransferredCpuMeshWithoutForgettingRenderableOwnership();
        appliesSectionRemovalsAcrossCaches();
        ignoresSupersededQueuedTasksForCpuBuildPressure();
        retainsOnlyLatestCompletedCpuBuildPerSection();
        serializesOnlyDuplicateMaterialLoads();
        System.out.println("SceneDatabaseSelfTest passed");
    }

    private static void serializesOnlyDuplicateMaterialLoads() {
        RtTextureCatalog.KeyedSingleFlight<String> singleFlight = new RtTextureCatalog.KeyedSingleFlight<>();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger executions = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        Thread[] sameKeyWorkers = new Thread[8];
        for (int index = 0; index < sameKeyWorkers.length; index++) {
            sameKeyWorkers[index] = new Thread(() -> {
                ready.countDown();
                await(start, "duplicate material workers did not start");
                singleFlight.run("minecraft:block/stone", () -> {
                    int current = active.incrementAndGet();
                    maxActive.accumulateAndGet(current, Math::max);
                    executions.incrementAndGet();
                    Thread.yield();
                    active.decrementAndGet();
                    return 1;
                });
            }, "single-flight-same-key-" + index);
            sameKeyWorkers[index].start();
        }
        await(ready, "duplicate material workers were not ready");
        start.countDown();
        joinAll(sameKeyWorkers);
        require(executions.get() == sameKeyWorkers.length, "every caller must recheck the cache under key ownership");
        require(maxActive.get() == 1, "the same material key must never execute expensive loading concurrently");
        require(singleFlight.inFlightKeys() == 0, "completed material keys must not leak single-flight state");

        CountDownLatch differentKeysEntered = new CountDownLatch(2);
        CountDownLatch releaseDifferentKeys = new CountDownLatch(1);
        Runnable differentKeyAction = () -> {
            differentKeysEntered.countDown();
            await(releaseDifferentKeys, "different-key material load was not released");
        };
        Thread first = new Thread(
                () -> singleFlight.run("minecraft:block/dirt", () -> {
                    differentKeyAction.run();
                    return 2;
                }),
                "single-flight-dirt"
        );
        Thread second = new Thread(
                () -> singleFlight.run("minecraft:block/grass_block_top", () -> {
                    differentKeyAction.run();
                    return 3;
                }),
                "single-flight-grass"
        );
        first.start();
        second.start();
        await(differentKeysEntered, "different material keys must remain parallel");
        releaseDifferentKeys.countDown();
        joinAll(new Thread[]{first, second});

        try {
            singleFlight.run("minecraft:block/retry", () -> {
                throw new IllegalStateException("expected test failure");
            });
            throw new AssertionError("single-flight action failure must propagate");
        } catch (IllegalStateException expected) {
            require(singleFlight.inFlightKeys() == 0, "failed material loads must release their key lock");
        }
        require(singleFlight.run("minecraft:block/retry", () -> 4) == 4,
                "a failed material key must remain retryable");
    }

    private static void await(CountDownLatch latch, String message) {
        try {
            if (!latch.await(5L, TimeUnit.SECONDS)) {
                throw new AssertionError(message);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(message, ex);
        }
    }

    private static void joinAll(Thread[] threads) {
        for (Thread thread : threads) {
            try {
                thread.join(5_000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while joining single-flight test worker", ex);
            }
            require(!thread.isAlive(), "single-flight test worker did not terminate");
        }
    }

    private static void drainsPendingUpdatesAtomically() {
        SceneDatabase database = new SceneDatabase();
        database.markSectionDirty(1, 2, 3);
        database.markChunkPacketReplacement(7, 9);

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.hasChanges(), "first drain should contain changes");
        require(batch.dirtySections().contains(new SectionKey(1, 2, 3)), "dirty section missing");
        require(batch.dirtyChunks().contains(new ChunkKey(1, 3)), "section chunk missing");
        require(batch.dirtyChunks().contains(new ChunkKey(7, 9)), "packet chunk missing");
        require(batch.totalSectionDirtyMarks() == 1L, "section mark total mismatch");
        require(batch.totalChunkPacketReplacementMarks() == 1L, "chunk packet total mismatch");

        SceneUpdateBatch empty = database.drainPendingUpdates();
        require(!empty.hasChanges(), "second drain should clear pending changes");
        require(empty.totalSectionDirtyMarks() == 1L, "totals should survive drain");
    }

    private static void handlesNegativeBlockCoordinates() {
        SceneDatabase database = new SceneDatabase();
        database.markBlockMutation(-1, 31, -17);

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.dirtySections().contains(new SectionKey(-1, 1, -2)), "negative block floorDiv section mismatch");
        require(batch.dirtyChunks().contains(new ChunkKey(-1, -2)), "negative block chunk mismatch");
        require(batch.totalBlockMutationMarks() == 1L, "block mutation total mismatch");
    }

    private static void expandsSmallRangesAndProtectsHugeRanges() {
        SceneDatabase database = new SceneDatabase();
        database.markSectionRangeDirty(1, 1, 1, 0, 0, 0);

        SceneUpdateBatch smallRange = database.drainPendingUpdates();
        require(smallRange.dirtySectionCount() == 8, "2x2x2 section range should produce 8 sections");
        require(!smallRange.fullResyncRequested(), "small range should not request full resync");

        database.markSectionRangeDirty(0, 0, 0, 16, 16, 16);
        SceneUpdateBatch hugeRange = database.drainPendingUpdates();
        require(hugeRange.fullResyncRequested(), "huge range should request full resync");
        require(hugeRange.dirtySectionCount() == 0, "huge range should not expand pending sections");
        require(hugeRange.totalFullResyncRequests() == 1L, "full resync total mismatch");
    }

    private static void handlesRangeNearIntegerLimit() {
        SceneDatabase database = new SceneDatabase();
        database.markSectionRangeDirty(Integer.MAX_VALUE - 1, 0, 0, Integer.MAX_VALUE, 0, 0);

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.dirtySectionCount() == 2, "range near Integer.MAX_VALUE should not overflow loop counter");
        require(batch.dirtySections().contains(new SectionKey(Integer.MAX_VALUE - 1, 0, 0)), "first max-edge section missing");
        require(batch.dirtySections().contains(new SectionKey(Integer.MAX_VALUE, 0, 0)), "second max-edge section missing");

        database.markSectionRangeDirty(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        SceneUpdateBatch hugeBoundaryRange = database.drainPendingUpdates();
        require(hugeBoundaryRange.fullResyncRequested(), "full integer range should request full resync without overflow");
    }

    private static void renderDirtyMarksDoNotRebuildSceneByDefault() {
        String oldValue = System.getProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled");
        System.clearProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled");
        try {
            SceneDatabase database = new SceneDatabase();
            database.markRenderSectionDirty(1, 2, 3);
            database.markRenderSectionRangeDirty(0, 0, 0, 1, 1, 1);

            SceneUpdateBatch batch = database.drainPendingUpdates();
            require(!batch.hasChanges(), "render dirty marks should not rebuild scene by default");
            require(batch.totalSectionDirtyMarks() == 9L,
                    "render dirty marks should still be counted for diagnostics");
        } finally {
            restoreProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled", oldValue);
        }
    }

    private static void renderDirtyCompatibilityModeCanRebuildScene() {
        String oldValue = System.getProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled");
        System.setProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled", "true");
        try {
            SceneDatabase database = new SceneDatabase();
            database.markRenderSectionDirty(1, 2, 3);
            database.markRenderSectionRangeDirty(0, 0, 0, 1, 1, 1);

            SceneUpdateBatch batch = database.drainPendingUpdates();
            require(batch.dirtySectionCount() == 9,
                    "compatibility render dirty mode should emit dirty sections");
            require(batch.dirtySections().contains(new SectionKey(1, 2, 3)),
                    "compatibility render dirty mode should include single dirty section");
            require(batch.totalSectionDirtyMarks() == 9L,
                    "compatibility render dirty mode should preserve diagnostics");
        } finally {
            restoreProperty("mcvulkanrt.scene.rebuildOnRenderDirty.enabled", oldValue);
        }
    }

    private static void repeatedKeysCanBeMarkedAfterDrain() {
        SceneDatabase database = new SceneDatabase();
        SectionKey key = new SectionKey(4, 5, 6);

        database.markSectionDirty(key.x(), key.y(), key.z());
        SceneUpdateBatch first = database.drainPendingUpdates();
        require(first.dirtySections().contains(key), "first repeated key drain missing");

        database.markSectionDirty(key.x(), key.y(), key.z());
        SceneUpdateBatch second = database.drainPendingUpdates();
        require(second.dirtySections().contains(key), "second repeated key drain missing");
        require(second.totalSectionDirtyMarks() == 2L, "repeated key total mismatch");
    }

    private static void drainsChunkSnapshotsWithDirtyBatch() {
        SceneDatabase database = new SceneDatabase();
        SectionKey sectionKey = new SectionKey(8, -4, 9);
        SectionVoxelSnapshot section = filledSection(sectionKey, 42);
        database.replaceChunkSnapshot(new ChunkSnapshot(new ChunkKey(8, 9), -4, List.of(section)));

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.dirtySections().contains(sectionKey), "chunk snapshot should dirty its section");
        require(batch.dirtyChunks().contains(new ChunkKey(8, 9)), "chunk snapshot should dirty its chunk");
        require(batch.sectionSnapshots().get(sectionKey).voxelTypeIdAt(15, 15, 15) == 42,
                "chunk snapshot block state id missing from batch");
        require(batch.totalChunkSnapshotReplacements() == 1L, "chunk snapshot total mismatch");
    }

    private static void identicalChunkSnapshotsDoNotDirtySceneAgain() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(8, 9);
        SectionKey sectionKey = new SectionKey(8, -4, 9);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, -4, List.of(filledSection(sectionKey, 42))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, -4, List.of(filledSection(sectionKey, 42))));
        SceneUpdateBatch unchanged = database.drainPendingUpdates();
        require(!unchanged.hasChanges(), "identical chunk snapshot should not rebuild scene");
        require(unchanged.sectionSnapshotCount() == 0, "identical chunk snapshot should not re-emit section payload");
        require(unchanged.totalChunkSnapshotReplacements() == 2L,
                "identical chunk snapshot should still be counted for diagnostics");

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, -4, List.of(filledSection(sectionKey, 43))));
        SceneUpdateBatch changed = database.drainPendingUpdates();
        require(changed.dirtySections().contains(sectionKey), "changed chunk snapshot should dirty its section");
        require(changed.sectionSnapshots().get(sectionKey).voxelTypeIdAt(0, 0, 0) == 43,
                "changed chunk snapshot should emit latest section payload");
    }

    private static void unloadsChunkSnapshotsWithRemovalBatch() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(8, 9);
        SectionKey bottom = new SectionKey(8, -4, 9);
        SectionKey top = new SectionKey(8, -3, 9);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, -4,
                List.of(filledSection(bottom, 42), filledSection(top, 43))));
        database.markSectionDirty(bottom.x(), bottom.y(), bottom.z());
        database.unloadChunk(chunkKey.x(), chunkKey.z());
        database.markSectionDirty(bottom.x(), bottom.y(), bottom.z());
        database.markChunkPacketReplacement(chunkKey.x(), chunkKey.z());

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.unloadedChunks().contains(chunkKey), "chunk unload batch should contain unloaded chunk");
        require(batch.removedSections().contains(bottom), "chunk unload should remove first cached section");
        require(batch.removedSections().contains(top), "chunk unload should remove second cached section");
        require(!batch.dirtySections().contains(bottom), "chunk unload should clear pending dirty section from same chunk");
        require(!batch.dirtyChunks().contains(chunkKey), "chunk unload should clear pending dirty chunk mark");
        require(batch.sectionSnapshotCount() == 0, "unloaded sections should not be emitted as changed snapshots");
        require(batch.totalChunkUnloadMarks() == 1L, "chunk unload total mismatch");
        require(batch.totalSectionSnapshotRemovals() == 2L, "section removal total mismatch");
        require(batch.totalSectionDirtyMarks() == 2L, "ignored post-unload dirty mark should still be counted");
        require(batch.totalChunkPacketReplacementMarks() == 1L, "ignored post-unload packet mark should still be counted");
    }

    private static void replacesChunkSnapshotAndRemovesStaleSections() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(5, 6);
        SectionKey stale = new SectionKey(5, 0, 6);
        SectionKey retained = new SectionKey(5, 1, 6);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0,
                List.of(filledSection(stale, 11), filledSection(retained, 12))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 1, List.of(filledSection(retained, 13))));
        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.removedSections().contains(stale), "replacement should emit stale section removal");
        require(!batch.removedSections().contains(retained), "replacement must not remove incoming section");
        require(batch.sectionSnapshots().get(retained).voxelTypeIdAt(0, 0, 0) == 13,
                "replacement should keep latest incoming section snapshot");
        require(batch.totalSectionSnapshotRemovals() == 1L, "stale replacement removal total mismatch");
    }

    private static void replacesStreamingChunkSnapshotAndRemovesStaleSections() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(5, 6);
        SectionKey stale = new SectionKey(5, 0, 6);
        SectionKey retained = new SectionKey(5, 1, 6);
        database.replaceStreamingChunkSnapshot(new ChunkSnapshot(chunkKey, 0,
                List.of(filledSection(stale, 11), filledSection(retained, 12))));
        database.drainPendingUpdates();

        database.replaceStreamingChunkSnapshot(new ChunkSnapshot(chunkKey, 1,
                List.of(filledSection(retained, 13))));
        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.removedSections().contains(stale), "streaming replacement should emit stale section removal");
        require(!batch.removedSections().contains(retained), "streaming replacement must not remove incoming section");
        require(batch.sectionSnapshots().get(retained).voxelTypeIdAt(0, 0, 0) == 13,
                "streaming replacement should keep latest incoming section snapshot");
        require(batch.totalSectionSnapshotRemovals() == 1L, "streaming stale replacement removal total mismatch");
    }

    private static void foregroundSectionMergePreservesUnrequestedColumnOwnership() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(8, 9);
        SectionKey retainedBackground = new SectionKey(8, 2, 9);
        SectionKey requestedForeground = new SectionKey(8, 5, 9);
        database.replaceStreamingChunkSnapshot(new ChunkSnapshot(
                chunkKey,
                2,
                List.of(
                        filledSection(retainedBackground, 61),
                        filledSection(requestedForeground, 62)
                )
        ));
        database.drainPendingUpdates();

        database.replaceForegroundSectionSnapshots(
                List.of(new ChunkSnapshot(
                        chunkKey,
                        requestedForeground.y(),
                        List.of(filledSection(requestedForeground, 63))
                )),
                Set.of(requestedForeground)
        );
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(database.snapshotResidentSection(retainedBackground) != null,
                "partial foreground merge must preserve an unrequested section in the same column");
        require(!batch.removedSections().contains(retainedBackground),
                "partial foreground merge must not publish a false full-column removal");
        require(batch.sectionSnapshots().get(requestedForeground).voxelTypeIdAt(0, 0, 0) == 63,
                "partial foreground merge must publish the requested section generation");
    }

    private static void foregroundReplacementReportsOnlyRequestedOmissions() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(14, 15);
        SectionKey retainedUnrequested = new SectionKey(14, 2, 15);
        SectionKey omittedRequested = new SectionKey(14, 5, 15);
        SectionKey suppliedRequested = new SectionKey(14, 6, 15);
        database.replaceStreamingChunkSnapshot(new ChunkSnapshot(
                chunkKey,
                1,
                List.of(
                        filledSection(retainedUnrequested, 71),
                        filledSection(omittedRequested, 72),
                        filledSection(suppliedRequested, 73)
                )
        ));
        database.drainPendingUpdates();

        SceneDatabase.ForegroundReplacementResult result = database.replaceForegroundSectionSnapshots(
                List.of(new ChunkSnapshot(
                        chunkKey,
                        2,
                        List.of(filledSection(suppliedRequested, 74))
                )),
                Set.of(omittedRequested, suppliedRequested)
        );

        require(result.requestedSectionCount() == 2, "foreground result requested count mismatch");
        require(result.suppliedSectionCount() == 1, "foreground result supplied count mismatch");
        require(result.omittedRequestedSectionCount() == 1, "foreground result omitted count mismatch");
        require(result.removedResidentSections().equals(Set.of(omittedRequested)),
                "foreground result must report only a requested resident omission");
        require(database.snapshotResidentSection(retainedUnrequested) != null,
                "foreground ownership evidence must not remove an unrequested resident section");
    }

    private static void commitsStreamingChunkBatchesAfterNeighborhoodSettlement() {
        SceneDatabase database = new SceneDatabase();
        SectionKey left = new SectionKey(20, 4, 21);
        SectionKey right = new SectionKey(21, 4, 21);

        database.replaceStreamingChunkSnapshots(List.of(
                new ChunkSnapshot(left.chunkKey(), left.y(), List.of(filledSection(left, 31))),
                new ChunkSnapshot(right.chunkKey(), right.y(), List.of(filledSection(right, 32)))
        ));
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(batch.sectionSnapshots().keySet().equals(Set.of(left, right)),
                "streaming transaction must publish one final dirty set after every chunk is resident");
        require(database.snapshotNeighborSections(left).get(FaceDirection.POSITIVE_X).key().equals(right),
                "streaming transaction must expose the final adjacent section to worker meshing");
        require(batch.totalChunkSnapshotReplacements() == 2L,
                "streaming transaction must retain one snapshot diagnostic per source chunk");
        require(!database.hasPendingUpdates(),
                "streaming transaction must not leave a second neighbor-invalidating batch behind");
    }

    private static void distinguishesDirectStreamingFromNeighborDependencyRebuilds() {
        SceneDatabase database = new SceneDatabase();
        SectionKey left = new SectionKey(30, 4, 31);
        SectionKey right = new SectionKey(31, 4, 31);
        database.replaceStreamingChunkSnapshots(List.of(
                new ChunkSnapshot(left.chunkKey(), left.y(), List.of(filledSection(left, 41)))
        ));
        database.drainPendingUpdates();

        database.replaceStreamingChunkSnapshots(List.of(
                new ChunkSnapshot(right.chunkKey(), right.y(), List.of(filledSection(right, 42)))
        ));
        SceneUpdateBatch batch = database.drainPendingUpdates();
        int directFlags = batch.sourceFlagsForSection(right);
        int neighborFlags = batch.sourceFlagsForSection(left);
        require((directFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) != 0
                        && (directFlags & SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY) == 0
                        && (directFlags & SceneUpdateBatch.SOURCE_DIRECT_CONTENT) != 0,
                "new chunk content must retain direct streaming provenance");
        require((neighborFlags & SceneUpdateBatch.SOURCE_CHUNK_STREAMING) != 0
                        && (neighborFlags & SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY) != 0
                        && (neighborFlags & SceneUpdateBatch.SOURCE_DIRECT_CONTENT) == 0,
                "an existing section rebuilt for a new neighbor must carry neighbor dependency provenance");
    }

    private static void omittedChunkSnapshotSectionsRemoveStaleSections() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(15, 16);
        SectionKey oldSolid = new SectionKey(15, 0, 16);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, List.of(filledSection(oldSolid, 91))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, List.of()));
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(batch.removedSections().contains(oldSolid),
                "omitted section in replacement snapshot should remove stale cached section");
        require(batch.sectionSnapshotCount() == 0,
                "empty replacement snapshot should not emit a synthetic air section");
        require(batch.totalSectionSnapshotRemovals() == 1L,
                "omitted replacement removal total mismatch");
    }

    private static void evictsNonVisibleResidentSourcesWithinBudget() {
        SceneDatabase database = new SceneDatabase(3);
        SectionKey pinned = new SectionKey(11, 4, 12);
        SectionKey pinnedVerticalSibling = new SectionKey(11, 11, 12);
        SectionKey evicted = new SectionKey(13, 4, 14);
        SectionKey newest = new SectionKey(15, 4, 16);

        database.replaceRenderDirtySectionSnapshot(filledSection(pinned, 91));
        database.replaceRenderDirtySectionSnapshot(filledSection(pinnedVerticalSibling, 94));
        database.replaceRenderDirtySectionSnapshot(filledSection(evicted, 92));
        database.drainPendingUpdates();
        database.updateResidentSectionPins(Set.of(pinned));
        database.updateResidentChunkPins(Set.of(pinned.chunkKey(), evicted.chunkKey(), newest.chunkKey()));
        database.replaceRenderDirtySectionSnapshot(filledSection(newest, 93));

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(database.residentSectionCount() == 3, "resident source cache must enforce its section budget");
        require(database.hasResidentSection(pinned), "current visible source must remain pinned during eviction");
        require(database.hasResidentSection(pinnedVerticalSibling),
                "vertical source data in a visible chunk column must remain pinned for camera flight");
        require(database.hasResidentSection(newest), "newly submitted source must remain resident");
        require(!database.hasResidentSection(evicted), "non-visible source must be evicted before it can grow unbounded");
        require(!batch.removedSections().contains(evicted),
                "source eviction is CPU cache pressure and must not retire an already-renderable RT world section");
        require(database.ownershipSnapshot().removalProvenance().sourceEviction() == 1L,
                "source eviction must remain observable without being promoted to a world removal");
    }

    private static void residentWindowDepartureRetiresRendererWorldSections() {
        SceneDatabase database = new SceneDatabase();
        SectionKey retained = new SectionKey(4, 3, 6);
        SectionKey departedLower = new SectionKey(9, -2, 6);
        SectionKey departedUpper = new SectionKey(9, 5, 6);
        database.replaceStreamingChunkSnapshots(List.of(
                new ChunkSnapshot(retained.chunkKey(), retained.y(), List.of(filledSection(retained, 71))),
                new ChunkSnapshot(departedLower.chunkKey(), departedLower.y(), List.of(
                        filledSection(departedLower, 72),
                        filledSection(departedUpper, 73)
                ))
        ));
        database.drainPendingUpdates();
        database.updateResidentChunkPins(Set.of(retained.chunkKey(), departedLower.chunkKey()));

        database.applyResidentChunkPinDelta(Set.of(), Set.of(departedLower.chunkKey()));
        SceneUpdateBatch departure = database.drainPendingUpdates();

        require(departure.removedSections().equals(Set.of(departedLower, departedUpper)),
                "leaving the resident window must publish every departing section as renderer removal");
        require(!departure.unloadedChunks().contains(departedLower.chunkKey()),
                "resident-window departure is renderer retirement, not a fabricated Minecraft chunk unload");
        require((departure.sourceFlagsForSection(departedLower)
                & (SceneUpdateBatch.SOURCE_CHUNK_STREAMING | SceneUpdateBatch.SOURCE_SECTION_REMOVAL))
                == (SceneUpdateBatch.SOURCE_CHUNK_STREAMING | SceneUpdateBatch.SOURCE_SECTION_REMOVAL),
                "resident-window departure must retain explicit streaming-removal provenance");
        require(!database.hasResidentSection(departedLower) && !database.hasResidentSection(departedUpper),
                "departed source pages must not remain behind the player until capacity pressure");
        require(database.hasResidentSection(retained),
                "resident-window retirement must preserve source ownership for columns still in range");
    }

    private static void authoritativeRetirementSurvivesSourceCacheEviction() {
        SceneDatabase database = new SceneDatabase(1);
        SectionKey departed = new SectionKey(21, 4, -8);
        /* Keep the capacity trigger outside the departed section's neighbor dependency ring. */
        SectionKey replacement = new SectionKey(40, 4, -8);

        database.replaceRenderDirtySectionSnapshot(filledSection(departed, 81));
        database.drainPendingUpdates();
        database.updateResidentChunkPins(Set.of(departed.chunkKey(), replacement.chunkKey()));
        database.replaceRenderDirtySectionSnapshot(filledSection(replacement, 82));
        SceneUpdateBatch admittedReplacement = database.drainPendingUpdates();

        require(!database.hasResidentSection(departed),
                "test precondition requires the departed dense source to be evicted");
        require(!admittedReplacement.removedSections().contains(departed),
                "source-cache eviction must not fabricate renderer-world retirement");

        database.applyTerrainResidencyDelta(
                Set.of(),
                Set.of(departed.chunkKey()),
                Set.of(departed)
        );
        SceneUpdateBatch retirement = database.drainPendingUpdates();

        require(retirement.removedSections().equals(Set.of(departed)),
                "authoritative terrain retirement must reach downstream owners after source eviction");
        require((retirement.sourceFlagsForSection(departed)
                & (SceneUpdateBatch.SOURCE_CHUNK_STREAMING | SceneUpdateBatch.SOURCE_SECTION_REMOVAL))
                == (SceneUpdateBatch.SOURCE_CHUNK_STREAMING | SceneUpdateBatch.SOURCE_SECTION_REMOVAL),
                "source-independent retirement must preserve streaming-removal provenance");
        SceneDatabase.RemovalProvenance provenance = database.removalProvenance();
        require(provenance.sourceEviction() == 1L,
                "the earlier source-cache eviction must remain independently observable");
        require(provenance.columnReconciliation() == 1L,
                "the later renderer-world retirement must be counted exactly once");
    }

    private static void distinguishesResidentCountFromCapacityLimit() {
        SceneDatabase database = new SceneDatabase(3);
        database.replaceRenderDirtySectionSnapshot(filledSection(new SectionKey(1, 2, 3), 41));
        require(database.residentSectionCount() == 1,
                "resident count must report current source ownership rather than configured capacity");
        require(database.residentSectionCapacityLimit() == 3,
                "capacity limit must report the configured source ownership bound");
        expectFailure(() -> database.updateInFlightSectionSourcePins(Set.of(
                new SectionKey(0, 0, 0),
                new SectionKey(1, 0, 0),
                new SectionKey(2, 0, 0),
                new SectionKey(3, 0, 0)
        )));
        require(database.residentSectionCapacityLimit() == 3,
                "RT generation size must never grow the dense source cache");
    }

    private static void protectsPendingSourcesUntilAtomicDrain() {
        SceneDatabase database = new SceneDatabase(1);
        SectionKey first = new SectionKey(1, 2, 3);
        SectionKey second = new SectionKey(10, 2, 3);
        database.replaceRenderDirtySectionSnapshot(filledSection(first, 41));
        database.replaceRenderDirtySectionSnapshot(filledSection(second, 42));

        require(database.residentSectionCount() == 2,
                "pending source payloads must survive cache pressure until the consumer drains them");
        SceneUpdateBatch drained = database.drainPendingUpdates();
        require(drained.sectionSnapshots().keySet().equals(Set.of(first, second)),
                "atomic drain must transfer every source protected during admission");

        database.replaceRenderDirtySectionSnapshot(filledSection(new SectionKey(20, 2, 3), 43));
        require(database.residentSectionCount() == 1,
                "drained, unpinned sources must become evictable on the next admission");
    }

    private static void protectsRendererInFlightSourcesUntilCpuPublication() {
        SceneDatabase database = new SceneDatabase(2);
        SectionKey inFlight = new SectionKey(1, 2, 3);
        SectionKey evictable = new SectionKey(4, 2, 3);
        SectionKey incoming = new SectionKey(7, 2, 3);

        database.replaceRenderDirtySectionSnapshot(filledSection(inFlight, 41));
        database.replaceRenderDirtySectionSnapshot(filledSection(evictable, 42));
        database.drainPendingUpdates();
        database.updateInFlightSectionSourcePins(Set.of(inFlight));
        database.replaceRenderDirtySectionSnapshot(filledSection(incoming, 43));

        require(database.hasResidentSection(inFlight),
                "renderer-owned CPU work must retain its immutable dense source");
        require(!database.hasResidentSection(evictable),
                "ordinary LRU source must be evicted before an in-flight CPU input");
        require(database.hasResidentSection(incoming),
                "the newly admitted dirty source must survive its atomic drain");

        database.drainPendingUpdates();
        database.updateInFlightSectionSourcePins(Set.of());
        database.replaceRenderDirtySectionSnapshot(filledSection(new SectionKey(10, 2, 3), 44));
        require(!database.hasResidentSection(inFlight),
                "completed CPU work must release its dense source pin for bounded reuse");
    }

    private static void reportsSceneLockTelemetryByStage() {
        SceneDatabase database = new SceneDatabase();
        database.hasPendingUpdates();
        database.markSectionDirty(1, 2, 3);
        database.snapshotPendingUpdates();
        database.drainPendingUpdates();
        database.clear();
        SceneDatabaseLock.Snapshot telemetry = database.lockTelemetrySnapshot();
        for (SceneDatabaseLock.Stage stage : SceneDatabaseLock.Stage.values()) {
            SceneDatabaseLock.StageSnapshot stageSnapshot = telemetry.stages().stream()
                    .filter(candidate -> candidate.stage() == stage)
                    .findFirst()
                    .orElseThrow();
            require(stageSnapshot.acquisitions() > 0L,
                    "lock telemetry must aggregate every database stage: " + stage);
            require(stageSnapshot.waitP95Nanos() >= 0L && stageSnapshot.holdP95Nanos() >= 0L,
                    "lock telemetry percentiles must remain non-negative");
        }
    }

    private static void reportsBlockedEvictionOwnershipExactly() {
        SceneDatabase database = new SceneDatabase(1);
        SectionKey visible = new SectionKey(2, 4, 2);
        SectionKey retainedGeneration = new SectionKey(3, 4, 3);
        database.updateResidentSectionPins(Set.of(visible));
        database.updateInFlightSectionSourcePins(Set.of(retainedGeneration));
        database.replaceRenderDirtySectionSnapshot(filledSection(visible, 17));
        database.replaceRenderDirtySectionSnapshot(filledSection(retainedGeneration, 18));

        SceneDatabase.OwnershipSnapshot ownership = database.ownershipSnapshot();
        require(ownership.overCapacitySections() == 1,
                "ownership telemetry must report the exact resident overage");
        require(ownership.currentClassification().evictable() == 0
                        && ownership.currentClassification().visibleOnly() == 2,
                "only exact visible or retained-generation sections may block source eviction");
        require(ownership.blockedEvictionPasses() > 0L
                        && ownership.lastBlockedClassification().totalSections() == 2,
                "blocked eviction telemetry must preserve the final no-evictable evidence");
    }

    private static void reusesOwnershipPublicationUntilOwnedFactsChange() {
        SceneDatabase database = new SceneDatabase(4);
        SceneDatabase.OwnershipSnapshot empty = database.ownershipSnapshot();
        require(database.ownershipSnapshot() == empty,
                "stable ownership reads must reuse one immutable publication identity");

        SectionKey resident = new SectionKey(4, 5, 6);
        database.replaceRenderDirtySectionSnapshot(filledSection(resident, 73));
        SceneDatabase.OwnershipSnapshot populated = database.ownershipSnapshot();
        require(populated != empty && populated.revision() > empty.revision(),
                "source publication must advance ownership revision");
        require(populated.residentSectionKeys().equals(Set.of(resident)),
                "advanced ownership publication must contain the exact resident source identity");
        require(database.ownershipSnapshot() == populated,
                "unchanged source and pin facts must not rebuild ownership sets or payload totals");

        database.updateResidentSectionPins(Set.of(resident));
        SceneDatabase.OwnershipSnapshot pinned = database.ownershipSnapshot();
        require(pinned != populated && pinned.revision() > populated.revision(),
                "pin ownership change must advance the same publication revision");
        require(database.ownershipSnapshot() == pinned,
                "stable pin diagnostics must retain the immutable ownership identity");

        database.updateResidentSectionPins(Set.of(resident));
        require(database.ownershipSnapshot() == pinned,
                "an equal pin publication must not invalidate ownership identity");
    }

    private static void requiresEveryRequestedSectionForSourceReuse() {
        SceneDatabase database = new SceneDatabase();
        SectionKey lower = new SectionKey(7, 4, -3);
        SectionKey upper = new SectionKey(7, 5, -3);
        database.replaceRenderDirtySectionSnapshot(filledSection(lower, 31));

        require(!database.hasResidentSectionSources(Set.of(lower, upper)),
                "a resident lower section must not authorize reuse of a missing upper section in the same chunk column");
        database.replaceRenderDirtySectionSnapshot(filledSection(upper, 32));
        require(database.hasResidentSectionSources(Set.of(lower, upper)),
                "exact reuse requires every requested vertical section source");
    }

    private static void classifiesMissingResidentSectionSourcesExactly() {
        SceneDatabase database = new SceneDatabase();
        SectionKey resident = new SectionKey(11, 3, -8);
        SectionKey missingLower = new SectionKey(12, 3, -8);
        SectionKey missingUpper = new SectionKey(12, 4, -8);
        database.replaceRenderDirtySectionSnapshot(filledSection(resident, 33));

        Set<SectionKey> request = PackedSectionMembership.copyOf(
                Set.of(resident, missingLower, missingUpper)
        );
        Set<SectionKey> missing = database.missingResidentSectionSources(request);
        require(missing.equals(Set.of(missingLower, missingUpper)),
                "batch source classification must return only exact missing section keys");
        require(database.missingResidentSectionSources(request) == missing,
                "stable request/source revisions must reuse the missing-source publication identity");
        database.replaceRenderDirtySectionSnapshot(filledSection(missingLower, 34));
        Set<SectionKey> afterSourcePublication = database.missingResidentSectionSources(request);
        require(afterSourcePublication.equals(Set.of(missingUpper)) && afterSourcePublication != missing,
                "source revision changes must invalidate and exactly rebuild missing-source membership");
        require(database.missingResidentSectionSources(request) == afterSourcePublication,
                "rebuilt missing-source publication must remain stable until the next source revision");
        require(database.missingResidentSectionSources(Set.of(resident)).isEmpty(),
                "a fully resident batch must not report false missing sources");
        require(database.missingResidentSectionSources(Set.of()).isEmpty(),
                "an empty source request must return an empty immutable result");
        try {
            missing.add(resident);
            throw new AssertionError("missing source classification must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: bridge consumers must observe one coherent database generation.
        }
    }

    private static void publishesResidentSourceMembershipIncrementally() {
        SceneDatabase database = new SceneDatabase();
        SectionKey first = new SectionKey(21, 2, -5);
        SectionKey second = new SectionKey(22, 3, -5);

        PackedSectionMembership empty = database.residentSectionSourceMembership();
        require(empty.isEmpty(), "a new database must publish empty source membership");
        require(database.residentSectionSourceMembership() == empty,
                "stable source membership must retain immutable publication identity");

        database.replaceRenderDirtySectionSnapshot(filledSection(first, 91));
        PackedSectionMembership firstPublication = database.residentSectionSourceMembership();
        require(firstPublication.equals(Set.of(first)),
                "source entry must publish the exact resident section");
        database.replaceRenderDirtySectionSnapshot(filledSection(first, 92));
        require(database.residentSectionSourceMembership() == firstPublication,
                "content replacement must not rebuild unchanged source membership");

        database.replaceRenderDirtySectionSnapshot(filledSection(second, 93));
        PackedSectionMembership expanded = database.residentSectionSourceMembership();
        require(expanded.equals(Set.of(first, second)) && expanded != firstPublication,
                "a source entry must advance membership through one exact delta");
        database.removeRenderDirtySectionSnapshot(first);
        PackedSectionMembership contracted = database.residentSectionSourceMembership();
        require(contracted.equals(Set.of(second)),
                "source retirement must remove only the retired section");

        database.clear();
        require(database.residentSectionSourceMembership().isEmpty(),
                "world reset must clear resident source membership atomically");
    }

    private static void requeuesResidentSourcesAfterCpuMeshStagingEviction() {
        SceneDatabase database = new SceneDatabase();
        SectionKey resident = new SectionKey(8, 4, -4);
        SectionKey missing = new SectionKey(9, 4, -4);
        database.replaceRenderDirtySectionSnapshot(filledSection(resident, 41));
        database.drainPendingUpdates();

        require(
                database.requestResidentSectionRebuilds(Set.of(resident, missing)).equals(Set.of(resident)),
                "only still-resident voxel sources may be requeued after CPU staging eviction"
        );
        SceneUpdateBatch requeued = database.drainPendingUpdates();
        require(requeued.sectionSnapshots().keySet().equals(Set.of(resident)),
                "a requeued resident source must re-enter the normal mesh-build pipeline");
        require(!requeued.removedSections().contains(resident),
                "CPU staging recovery must never publish a world-section removal");
    }

    private static void replacesSingleBlockMutationSectionSnapshot() {
        SceneDatabase database = new SceneDatabase();
        SectionKey key = new SectionKey(17, -1, 18);

        database.replaceBlockMutationSectionSnapshot(filledSection(key, 71));
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(batch.dirtySections().contains(key),
                "single block mutation snapshot should dirty its section");
        require(batch.dirtyChunks().contains(key.chunkKey()),
                "single block mutation snapshot should dirty its chunk");
        require(batch.sectionSnapshots().get(key).voxelTypeIdAt(0, 0, 0) == 71,
                "single block mutation snapshot should be emitted as payload");
        require(batch.totalBlockMutationMarks() == 1L,
                "single block mutation snapshot total mismatch");
    }

    private static void removesSingleBlockMutationSectionSnapshotWhenItTurnsEmpty() {
        SceneDatabase database = new SceneDatabase();
        SectionKey key = new SectionKey(19, 2, 20);

        database.replaceBlockMutationSectionSnapshot(filledSection(key, 81));
        database.drainPendingUpdates();
        database.removeBlockMutationSectionSnapshot(key);
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(batch.removedSections().contains(key),
                "single block mutation removal should remove old section payload");
        require(batch.sectionSnapshotCount() == 0,
                "single block mutation removal should not emit a replacement snapshot");
        require(batch.totalSectionSnapshotRemovals() == 1L,
                "single block mutation removal total mismatch");
        require(batch.totalBlockMutationMarks() == 2L,
                "single block mutation replacement and removal totals should both be counted");
    }

    private static void protectsSectionVoxelSnapshotImmutability() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[0] = 7;
        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(key, ids, fluids, false, false);
        ids[0] = 99;
        require(snapshot.voxelTypeIdAt(0, 0, 0) == 7, "section snapshot must copy input block state ids");
    }

    private static void protectsSectionSnapshotAccessorImmutability() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[0] = 13;
        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(key, ids, fluids, false, false);

        int[] exported = snapshot.voxelTypeIds();
        exported[0] = 21;
        require(snapshot.voxelTypeIdAt(0, 0, 0) == 13, "section snapshot accessor must not expose internal array");
    }

    private static void compressesUniformSectionSnapshotStorage() {
        int[] voxelTypeIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(voxelTypeIds, 12);
        byte[] mediumAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        SectionVoxelSnapshot uniform = new SectionVoxelSnapshot(
                new SectionKey(4, 5, 6),
                voxelTypeIds,
                mediumAmounts,
                false,
                false
        );
        require(uniform.estimatedRetainedBytes() < 256L,
                "uniform voxel facts must retain compact scalar storage instead of full 4096-entry arrays");
        require(uniform.voxelTypeIds().length == SectionVoxelSnapshot.BLOCKS_PER_SECTION,
                "public snapshot accessors must preserve the full logical section shape");
        require(uniform.voxelTypeIdAtLinearIndex(SectionVoxelSnapshot.BLOCKS_PER_SECTION - 1) == 12,
                "compact uniform storage must preserve random-access block state values");
        require(uniform.blockTintLayerColorAtLinearIndex(2048, 3)
                        == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "compact uniform storage must preserve missing tint-layer semantics");

        int[] tint = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        tint[123] = 0x123456;
        byte[] shadeBrightnesses = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(shadeBrightnesses, (byte) 255);
        SectionVoxelSnapshot variedTint = new SectionVoxelSnapshot(
                new SectionKey(4, 5, 7),
                voxelTypeIds,
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                mediumAmounts,
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                tint,
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                SectionVoxelSnapshot.defaultBlockTintLayerColors(),
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                shadeBrightnesses,
                false,
                false
        );
        require(variedTint.blockTintLayerColorAtLinearIndex(123, 0) == 0x123456,
                "non-uniform tint facts must remain fully addressable");
        require(variedTint.estimatedRetainedBytes() < 20L * 1024L,
                "only the varied tint field should retain full-section storage");
    }

    private static void palettePacksNonUniformSnapshotStorage() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        int[] integerValues = new int[count];
        byte[] byteValues = new byte[count];
        for (int index = 0; index < count; index++) {
            integerValues[index] = switch (index & 7) {
                case 0 -> Integer.MIN_VALUE;
                case 1 -> -1;
                default -> index & 7;
            };
            byteValues[index] = (byte) (index % 5 - 2);
        }

        int[] packedInts = VoxelPaletteStorage.freezeInts(integerValues, count, "integerValues");
        byte[] packedBytes = VoxelPaletteStorage.freezeBytes(byteValues, count, "byteValues");
        require(packedInts.length < count / 2,
                "small-cardinality integer voxel fields must be palette-packed");
        require(packedBytes.length < count / 2,
                "small-cardinality byte voxel fields must be palette-packed");
        for (int index : new int[]{0, 1, 7, 8, 31, 32, 255, 256, count - 1}) {
            require(VoxelPaletteStorage.intAt(packedInts, count, index) == integerValues[index],
                    "packed integer random access mismatch at " + index);
            require(VoxelPaletteStorage.byteAt(packedBytes, count, index) == byteValues[index],
                    "packed byte random access mismatch at " + index);
        }
        require(Arrays.equals(VoxelPaletteStorage.expandInts(packedInts, count), integerValues),
                "packed integer expansion must preserve the full logical array");
        require(Arrays.equals(VoxelPaletteStorage.expandBytes(packedBytes, count), byteValues),
                "packed byte expansion must preserve the full logical array");

        integerValues[0] = 99;
        byteValues[0] = 99;
        require(VoxelPaletteStorage.intAt(packedInts, count, 0) == Integer.MIN_VALUE,
                "packed integer storage must not retain caller ownership");
        require(VoxelPaletteStorage.byteAt(packedBytes, count, 0) == -2,
                "packed byte storage must not retain caller ownership");

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                new SectionKey(8, 9, 10),
                VoxelPaletteStorage.expandInts(packedInts, count),
                new byte[count],
                false,
                false
        );
        require(snapshot.voxelTypeIdAtLinearIndex(255) == (255 & 7),
                "section snapshot must use O(1) packed random access");
        require(snapshot.estimatedRetainedBytes() < 8L * 1024L,
                "one varied low-cardinality field must not retain a dense 4096-int payload");
    }

    private static void reusesVoxelPageBuildersWithoutAliasingPublications() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        VoxelPaletteStorage.IntPageBuilder integers = new VoxelPaletteStorage.IntPageBuilder(count);
        for (int index = 0; index < count; index++) {
            integers.set(index, (index & 7) + 1);
        }
        VoxelPaletteStorage.IntPage firstPackedInts = integers.build();
        require(firstPackedInts.retainedElements() < count, "low-cardinality integer page must palette-pack");
        require(firstPackedInts.get(0) == 1 && firstPackedInts.get(count - 1) == 8,
                "integer palette page must preserve first and last logical values");

        integers.reset();
        integers.reset();
        VoxelPaletteStorage.IntPage emptyInts = integers.build();
        require(emptyInts.retainedElements() == 1 && emptyInts.get(0) == 0,
                "twice-reset integer builder must publish an empty singleton page");
        require(firstPackedInts.get(count - 1) == 8,
                "integer builder reset must not mutate its previous packed publication");

        integers.reset();
        for (int index = 0; index < count; index++) {
            integers.set(index, index + 1);
        }
        VoxelPaletteStorage.IntPage denseInts = integers.build();
        require(denseInts.retainedElements() == count,
                "high-cardinality integer page must retain dense publication storage");
        integers.reset();
        integers.set(0, -1);
        integers.build();
        require(denseInts.get(0) == 1 && denseInts.get(count - 1) == count,
                "reusing integer scratch must not mutate an older dense publication");

        VoxelPaletteStorage.BytePageBuilder bytes = new VoxelPaletteStorage.BytePageBuilder(count);
        for (int index = 0; index < count; index++) {
            bytes.set(index, (byte) (index % 5 + 1));
        }
        VoxelPaletteStorage.BytePage firstPackedBytes = bytes.build();
        require(firstPackedBytes.retainedElements() < count, "low-cardinality byte page must palette-pack");
        require(firstPackedBytes.get(0) == 1 && firstPackedBytes.get(count - 1) == 1,
                "byte palette page must preserve first and last logical values");

        bytes.reset();
        bytes.reset();
        VoxelPaletteStorage.BytePage emptyBytes = bytes.build();
        require(emptyBytes.retainedElements() == 1 && emptyBytes.get(0) == 0,
                "twice-reset byte builder must publish an empty singleton page");
        require(firstPackedBytes.get(count - 1) == 1,
                "byte builder reset must not mutate its previous packed publication");

        bytes.reset();
        for (int index = 0; index < count; index++) {
            bytes.set(index, (byte) index);
        }
        VoxelPaletteStorage.BytePage denseBytes = bytes.build();
        require(denseBytes.retainedElements() == count, "full byte palette must retain dense publication storage");
        bytes.reset();
        bytes.set(0, (byte) 99);
        bytes.build();
        require(denseBytes.get(0) == 0 && Byte.toUnsignedInt(denseBytes.get(count - 1)) == 255,
                "reusing byte scratch must not mutate an older dense publication");
    }

    private static void sharesImmutableVoxelPagesAcrossBuildersAndThreads() {
        int count = SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        VoxelPaletteStorage.IntPageBuilder firstBuilder = new VoxelPaletteStorage.IntPageBuilder(count);
        VoxelPaletteStorage.IntPageBuilder secondBuilder = new VoxelPaletteStorage.IntPageBuilder(count);
        for (int index = 0; index < count; index++) {
            int value = index + 1;
            firstBuilder.set(index, value);
            secondBuilder.set(index, value);
        }
        VoxelPaletteStorage.IntPage first = firstBuilder.build();
        VoxelPaletteStorage.IntPage second = secondBuilder.build();
        require(first == second, "identical 4096-distinct publications must reuse immutable page identity");
        require(first.retainedElements() == count && first.get(count - 1) == count,
                "4096-distinct identity reuse must preserve the dense fallback exactly");

        int geometryIndex = SectionBoundarySnapshot.geometrySampleIndex(-1, 5, 7);
        SectionBoundarySnapshot.Builder baselineBuilder = SectionBoundarySnapshot.builder();
        baselineBuilder.setVoxelStateId(geometryIndex, 44);
        SectionBoundarySnapshot baseline = baselineBuilder.build();
        SectionBoundarySnapshot.Builder changedBuilder = SectionBoundarySnapshot.builder();
        changedBuilder.setVoxelStateId(geometryIndex, 44);
        changedBuilder.setFluidAmount(geometryIndex, (byte) 7);
        SectionBoundarySnapshot changed = changedBuilder.build();
        require(baseline.sharedPageCount(changed) == 8,
                "one dirty boundary lane must replace exactly one of nine immutable pages");

        int threads = 6;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        VoxelPaletteStorage.IntPage[] concurrent = new VoxelPaletteStorage.IntPage[threads];
        AtomicInteger failures = new AtomicInteger();
        List<Thread> workers = new ArrayList<>(threads);
        for (int threadIndex = 0; threadIndex < threads; threadIndex++) {
            final int resultIndex = threadIndex;
            Thread worker = new Thread(() -> {
                try {
                    VoxelPaletteStorage.IntPageBuilder builder =
                            new VoxelPaletteStorage.IntPageBuilder(count);
                    for (int index = 0; index < count; index++) {
                        builder.set(index, (index & 31) + 20_001);
                    }
                    ready.countDown();
                    start.await();
                    concurrent[resultIndex] = builder.build();
                } catch (Throwable failure) {
                    failures.incrementAndGet();
                }
            }, "voxel-page-publication-" + threadIndex);
            workers.add(worker);
            worker.start();
        }
        try {
            require(ready.await(5, TimeUnit.SECONDS), "concurrent page builders did not reach publication");
            start.countDown();
            for (Thread worker : workers) {
                worker.join(5_000L);
                require(!worker.isAlive(), "concurrent page publication did not terminate");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("concurrent page publication was interrupted", interrupted);
        } finally {
            start.countDown();
        }
        require(failures.get() == 0, "concurrent page publication failed");
        for (int index = 1; index < concurrent.length; index++) {
            require(concurrent[index] == concurrent[0],
                    "concurrent identical publications must converge on one immutable identity");
        }

        VoxelPaletteStorage.IntPageBuilder exceptional = new VoxelPaletteStorage.IntPageBuilder(count);
        try {
            exceptional.set(count, 1);
            throw new AssertionError("page builder accepted an out-of-range write");
        } catch (IndexOutOfBoundsException expected) {
            // A rejected write must leave the generation reusable.
        }
        exceptional.set(0, 91);
        require(exceptional.build().get(0) == 91,
                "rejected writes must not poison the next immutable publication");
    }

    private static void encodesSectionSnapshotsAsPaletteRle() {
        SectionKey key = new SectionKey(2, 3, 4);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(ids, 11);
        Arrays.fill(ids, SectionVoxelSnapshot.BLOCKS_PER_SECTION / 2,
                SectionVoxelSnapshot.BLOCKS_PER_SECTION, 12);
        fluids[SectionVoxelSnapshot.localBlockIndex(15, 15, 15)] = 8;

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(key, ids, fluids, false, true));
        require(encoded.paletteSize() == 3, "palette should distinguish block/fluid material combinations");
        require(encoded.runCount() == 3, "RLE should preserve linear material runs");
        require(encoded.voxelTypeIdAt(0, 0, 0) == 11, "encoded first block mismatch");
        require(encoded.voxelTypeIdAt(0, 8, 0) == 12, "encoded second half block mismatch");
        require(encoded.mediumAmountAt(15, 15, 15) == 8, "encoded fluid amount mismatch");
    }

    private static void protectsEncodedSnapshotAccessorImmutability() {
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(new SectionKey(0, 0, 0), 31));
        int[] palette = encoded.blockStatePalette();
        int[] runs = encoded.runLengths();
        palette[0] = 99;
        runs[0] = 1;

        require(encoded.voxelTypeIdAt(0, 0, 0) == 31, "encoded palette accessor must not expose internal array");
        require(encoded.runLengths()[0] == SectionVoxelSnapshot.BLOCKS_PER_SECTION,
                "encoded run accessor must not expose internal array");
    }

    private static void preservesCapturedBlockTintLayersThroughEncoding() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidTypes = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidFlowX = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluidFlowZ = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] tint0 = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        int[] tint1 = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        int[] tint2 = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        int[] tint3 = SectionVoxelSnapshot.defaultBlockTintLayerColors();
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int index = SectionVoxelSnapshot.localBlockIndex(4, 5, 6);
        ids[index] = 91;
        flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0x445566, 14, 3);
        tint0[index] = SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
        tint1[index] = 0x123456;
        tint2[index] = 0x000000;
        tint3[index] = 0xFEDCBA;

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluidTypes,
                fluids,
                fluidFlowX,
                fluidFlowZ,
                mapColors,
                tint0,
                tint1,
                tint2,
                tint3,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                false
        ));

        require(encoded.blockTintLayerColorAt(4, 5, 6, 0) == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "encoded snapshot must preserve vanilla blank tint layer 0");
        require(encoded.blockTintLayerColorAt(4, 5, 6, 1) == 0x123456,
                "encoded snapshot must preserve tint layer 1");
        require(encoded.blockTintLayerColorAt(4, 5, 6, 2) == 0x000000,
                "encoded snapshot must preserve black as a valid tint layer");
        require(encoded.blockTintLayerColorAt(4, 5, 6, 3) == 0xFEDCBA,
                "encoded snapshot must preserve tint layer 3");
    }

    private static void reportsMaterialFactsForEncodedSections() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int first = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        int second = SectionVoxelSnapshot.localBlockIndex(2, 1, 1);
        ids[first] = 10;
        flags[first] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;
        mapColors[first] = 0x335577;
        ids[second] = 11;
        flags[second] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE | SectionVoxelSnapshot.FLAG_LIQUID;
        fluids[second] = 8;
        lightEmissions[second] = 15;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                true
        );
        SectionMaterialCache.ApplyResult result = new SectionMaterialCache().apply(singleSectionBatch(key, snapshot));
        SectionMaterialCache.MaterialFacts facts = result.materialFacts();

        require(facts.sections() == 1, "material facts should count encoded sections");
        require(facts.blocks() == SectionVoxelSnapshot.BLOCKS_PER_SECTION, "material facts should count section blocks");
        require(facts.visibleBlocks() == 2, "material facts should count visible blocks");
        require(facts.fluidBlocks() == 1, "material facts should count fluid blocks");
        require(facts.emissiveBlocks() == 1, "material facts should count emissive blocks");
        require(facts.mapColorBlocks() == 1, "material facts should count map-colored blocks");
        require(facts.missingMapColorVisibleBlocks() == 1, "material facts should count visible fallback colors");
    }

    private static void appliesSceneBatchesToMaterialCache() {
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache cache = new SectionMaterialCache();
        SectionKey key = new SectionKey(3, 4, 5);
        database.replaceChunkSnapshot(new ChunkSnapshot(new ChunkKey(3, 5), 4, List.of(filledSection(key, 77))));

        SceneUpdateBatch batch = database.drainPendingUpdates();
        SectionMaterialCache.ApplyResult result = cache.apply(batch);
        require(result.updatedInBatch() == 1, "material cache should update one section");
        require(result.cachedSections() == 1, "material cache should contain one section");
        require(cache.snapshot(key).voxelTypeIdAt(15, 15, 15) == 77, "cached encoded section mismatch");

        database.requestFullResync();
        cache.apply(database.drainPendingUpdates());
        require(cache.summary().cachedSections() == 0, "full resync batch should clear material cache");
    }

    private static void productionMaterialCacheDoesNotRetainEncodedVoxelCopies() {
        SectionKey key = new SectionKey(14, 2, 15);
        SectionVoxelSnapshot snapshot = filledSection(key, 91);
        SceneUpdateBatch batch = singleSectionBatch(key, snapshot);
        SectionMaterialCache cache = new SectionMaterialCache();

        SectionMaterialCache.ApplyResult result = cache.applyMaterialUpdates(
                batch,
                Set.of(key),
                SectionMaterialCache.MaterialFacts.fromSnapshot(snapshot)
        );

        require(result.updatedSections().equals(Set.of(key)),
                "production material ownership must publish the exact updated section set");
        require(result.encodedSections().isEmpty(),
                "production material ownership must not expose encoded voxel palettes");
        require(cache.snapshot(key) == null,
                "production material cache must not retain a second encoded world copy");
        require(result.cachedEstimatedBytes() == SectionMaterialCache.MaterialFacts.ESTIMATED_BYTES_PER_SECTION,
                "production material ownership should have a fixed per-section budget");
    }

    private static void tracksMaterialCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache cache = new SectionMaterialCache(budget);
        ChunkKey chunkKey = new ChunkKey(7, 8);
        SectionKey key = new SectionKey(7, 0, 8);

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, List.of(filledSection(key, 11))));
        SectionMaterialCache.ApplyResult first = cache.apply(database.drainPendingUpdates());
        require(first.cachedEstimatedBytes() > 0L, "material cache should track cached bytes");
        require(first.overBudget(), "tiny material budget should be exceeded");

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, List.of(filledSection(key, 12))));
        SectionMaterialCache.ApplyResult second = cache.apply(database.drainPendingUpdates());
        require(second.cachedSections() == 1, "replacement should keep one material section");
        require(second.cachedEstimatedBytes() == first.cachedEstimatedBytes(),
                "material replacement should subtract old section before adding new one");
    }

    private static void evictsOldMaterialStagingWhenBudgetIsExceeded() {
        SectionKey first = new SectionKey(11, 0, 12);
        SectionKey second = new SectionKey(11, 1, 12);
        SectionEncodedSnapshot firstEncoded = SectionEncodedSnapshot.encode(filledSection(first, 11));
        SceneCacheBudget budget = new SceneCacheBudget(
                firstEncoded.estimatedBytes(),
                1L,
                1L
        );
        SectionMaterialCache cache = new SectionMaterialCache(budget);

        cache.applyPrepared(singleSectionBatch(first, filledSection(first, 11)), Map.of(first, firstEncoded));
        SectionEncodedSnapshot secondEncoded = SectionEncodedSnapshot.encode(filledSection(second, 12));
        SectionMaterialCache.ApplyResult secondResult = cache.applyPrepared(
                singleSectionBatch(second, filledSection(second, 12)),
                Map.of(second, secondEncoded)
        );

        require(cache.snapshot(first) == null, "old material staging should be evicted under budget pressure");
        require(cache.snapshot(second) != null, "new material staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 1, "material eviction count mismatch");
        require(secondResult.cachedSections() == 1, "material cache should stay bounded after eviction");
    }

    private static void buildsConservativeSectionGeometry() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = 5;
        ids[SectionVoxelSnapshot.localBlockIndex(2, 1, 1)] = 5;

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(key, ids, fluids, false, false));
        SectionGeometrySnapshot geometry = new SectionMesher().build(encoded);
        require(geometry.faceCount() == 10, "two adjacent solid voxels should expose 10 faces");
    }

    private static void cullsFacesAcrossSectionBoundaries() {
        SectionKey leftKey = new SectionKey(0, 0, 0);
        SectionKey rightKey = new SectionKey(1, 0, 0);
        SectionVoxelSnapshot left = singleVoxelSection(leftKey, 15, 4, 4, 5);
        SectionVoxelSnapshot right = singleVoxelSection(rightKey, 0, 4, 4, 6);
        SectionEncodedSnapshot encodedLeft = SectionEncodedSnapshot.encode(left);
        SectionMesher mesher = new SectionMesher();

        SectionGeometrySnapshot isolated = mesher.build(left, encodedLeft.paletteSize(), encodedLeft.runCount());
        SectionGeometrySnapshot withNeighbor = mesher.build(
                left,
                encodedLeft.paletteSize(),
                encodedLeft.runCount(),
                Map.of(FaceDirection.POSITIVE_X, right)
        );

        require(isolated.faceCount() == 6, "isolated boundary voxel should expose all six faces");
        require(withNeighbor.faceCount() == 5, "neighbor section should occlude the shared boundary face");
        require(withNeighbor.faces().stream().noneMatch(face -> face.direction() == FaceDirection.POSITIVE_X),
                "positive-X boundary face should be removed when the adjacent section is solid");
    }

    private static void cullsInternalSameLiquidFacesDuringMeshing() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int first = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        int second = SectionVoxelSnapshot.localBlockIndex(2, 1, 1);
        ids[first] = 91;
        ids[second] = 91;
        fluids[first] = 8;
        fluids[second] = 8;
        flags[first] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;
        flags[second] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                true
        );

        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 2, 2);
        require(geometry.faceCount() == 10,
                "two adjacent same-liquid voxels must not expose their internal shared faces");
        require(geometry.faces().stream().noneMatch(face -> face.x() == 1 && face.direction() == FaceDirection.POSITIVE_X),
                "first liquid voxel must not expose its positive-X internal face");
        require(geometry.faces().stream().noneMatch(face -> face.x() == 2 && face.direction() == FaceDirection.NEGATIVE_X),
                "second liquid voxel must not expose its negative-X internal face");
    }

    private static void cullsSameFluidTypeWithDifferentLegacyStatesDuringMeshing() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidTypes = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int sourceState = 91;
        int flowingState = 92;
        int waterFamily = 7;
        int first = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        int second = SectionVoxelSnapshot.localBlockIndex(2, 1, 1);
        ids[first] = sourceState;
        ids[second] = flowingState;
        fluidIds[first] = sourceState;
        fluidIds[second] = flowingState;
        fluidTypes[first] = waterFamily;
        fluidTypes[second] = waterFamily;
        fluids[first] = 8;
        fluids[second] = 2;
        flags[first] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;
        flags[second] = flags[first];

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluidTypes,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(snapshot);
        require(encoded.mediumTypeIdAt(1, 1, 1) == waterFamily,
                "encoded section must preserve renderer-owned fluid type family id");
        require(encoded.mediumTypeIdAt(2, 1, 1) == waterFamily,
                "encoded flowing-level state must keep the same fluid family id");

        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, encoded.paletteSize(), encoded.runCount());
        require(geometry.faceCount() == 10,
                "same MC fluid type with different legacy level states must not expose internal faces");
        require(geometry.faces().stream().noneMatch(face -> face.x() == 1 && face.direction() == FaceDirection.POSITIVE_X),
                "source fluid voxel must not expose its positive-X face against flowing same-fluid neighbor");
        require(geometry.faces().stream().noneMatch(face -> face.x() == 2 && face.direction() == FaceDirection.NEGATIVE_X),
                "flowing fluid voxel must not expose its negative-X face against source same-fluid neighbor");
    }

    private static void cullsSameLiquidFacesAcrossSectionBoundaries() {
        SectionKey leftKey = new SectionKey(0, 0, 0);
        SectionKey rightKey = new SectionKey(1, 0, 0);
        SectionVoxelSnapshot left = singleLiquidVoxelSection(leftKey, 15, 4, 4, 91, 8);
        SectionVoxelSnapshot right = singleLiquidVoxelSection(rightKey, 0, 4, 4, 91, 8);
        SectionEncodedSnapshot encodedLeft = SectionEncodedSnapshot.encode(left);

        SectionGeometrySnapshot isolated = new SectionMesher().build(
                left,
                encodedLeft.paletteSize(),
                encodedLeft.runCount()
        );
        SectionGeometrySnapshot withNeighbor = new SectionMesher().build(
                left,
                encodedLeft.paletteSize(),
                encodedLeft.runCount(),
                Map.of(FaceDirection.POSITIVE_X, right)
        );

        require(isolated.faceCount() == 6, "isolated boundary liquid voxel should expose all six faces");
        require(withNeighbor.faceCount() == 5,
                "same-liquid neighbor section should hide the shared liquid boundary face");
        require(withNeighbor.faces().stream().noneMatch(face -> face.direction() == FaceDirection.POSITIVE_X),
                "positive-X same-liquid boundary face should be removed");
    }

    private static void cullsSameFluidTypeAcrossSectionBoundariesWithDifferentLegacyStates() {
        SectionKey leftKey = new SectionKey(0, 0, 0);
        SectionKey rightKey = new SectionKey(1, 0, 0);
        SectionVoxelSnapshot left = singleLiquidVoxelSection(leftKey, 15, 4, 4, 91, 7, 8);
        SectionVoxelSnapshot right = singleLiquidVoxelSection(rightKey, 0, 4, 4, 92, 7, 2);
        SectionEncodedSnapshot encodedLeft = SectionEncodedSnapshot.encode(left);

        SectionGeometrySnapshot withNeighbor = new SectionMesher().build(
                left,
                encodedLeft.paletteSize(),
                encodedLeft.runCount(),
                Map.of(FaceDirection.POSITIVE_X, right)
        );

        require(withNeighbor.faceCount() == 5,
                "same fluid type across section boundaries must hide the shared face even when legacy states differ");
        require(withNeighbor.faces().stream().noneMatch(face -> face.direction() == FaceDirection.POSITIVE_X),
                "positive-X same-fluid-type boundary face should be removed");
    }

    private static void separatesWaterloggedBlockFacesFromFluidFaces() {
        SectionKey key = new SectionKey(4, 0, 7);
        int plantBlockStateId = 2_001;
        int waterBlockStateId = 91;
        int index = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[index] = plantBlockStateId;
        fluidIds[index] = waterBlockStateId;
        fluids[index] = 8;
        flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                true
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 3, 3);

        require(geometry.faces().stream().anyMatch(face -> face.voxelTypeId() == plantBlockStateId),
                "waterlogged plant block model faces should still be emitted");
        require(geometry.faces().stream().noneMatch(face ->
                        face.voxelTypeId() == plantBlockStateId
                                && (face.mediumAmount() > 0
                                || (face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0)),
                "waterlogged plant block faces must not inherit fluid material state");
        require(geometry.faces().stream().anyMatch(face ->
                        face.voxelTypeId() == waterBlockStateId
                                && face.mediumAmount() == 8
                                && face.direction() == FaceDirection.POSITIVE_Y
                                && (face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0),
                "waterlogged plant voxels must still emit an independent fluid top face");

        SectionTriangleMesh mesh = new SectionMeshBuilder().build(geometry);
        int[] meshBlockIds = mesh.faceVoxelStateIds();
        byte[] meshFluidAmounts = mesh.faceFluidAmounts();
        byte[] meshMaterialFlags = mesh.faceMaterialFlags();
        boolean sawPlantMeshFace = false;
        boolean sawFluidMeshFace = false;
        for (int face = 0; face < mesh.faceCount(); face++) {
            int mediumAmount = Byte.toUnsignedInt(meshFluidAmounts[face]);
            int materialFlags = Byte.toUnsignedInt(meshMaterialFlags[face]);
            if (meshBlockIds[face] == plantBlockStateId) {
                sawPlantMeshFace = true;
                require(mediumAmount == 0, "plant mesh face must not carry fluid amount");
                require((materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) == 0,
                        "plant mesh face must not carry liquid flag");
            }
            if (meshBlockIds[face] == waterBlockStateId && mediumAmount == 8) {
                sawFluidMeshFace = true;
                require((materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) != 0,
                        "fluid mesh face must carry liquid flag");
            }
        }
        require(sawPlantMeshFace, "waterlogged plant mesh faces should survive mesh build");
        require(sawFluidMeshFace, "waterlogged fluid mesh faces should survive mesh build");
    }

    private static void usesDedicatedFluidTintForWaterloggedFluidFaces() {
        SectionKey key = new SectionKey(4, 0, 8);
        int plantBlockStateId = 2_001;
        int waterBlockStateId = 91;
        int index = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        ids[index] = plantBlockStateId;
        fluidIds[index] = waterBlockStateId;
        fluids[index] = 8;
        mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0x44AA33, 15, 0);
        fluidMapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 3, 3);
        SectionFace fluidFace = geometry.faces().stream()
                .filter(face -> face.voxelTypeId() == waterBlockStateId && face.mediumAmount() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("waterlogged fluid top face missing"));

        require(SectionVoxelSnapshot.mapColorRgb(fluidFace.mapColor()) == 0x2F69D9,
                "waterlogged fluid face must use dedicated fluid tint, not the host block tint");
    }

    private static void usesFluidRendererMaxLightForLiquidFaces() {
        SectionKey key = new SectionKey(4, 0, 9);
        int moddedFluidBlockStateId = 3_301;
        int moddedFluidTypeId = 777;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidTypes = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int source = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int above = SectionVoxelSnapshot.localBlockIndex(8, 8, 8);

        ids[source] = moddedFluidBlockStateId;
        fluidIds[source] = moddedFluidBlockStateId;
        fluidTypes[source] = moddedFluidTypeId;
        fluids[source] = 8;
        mapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x111111, 0, 0);
        fluidMapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 0, 0);
        flags[source] = (byte) (SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN);
        mapColors[above] = SectionVoxelSnapshot.packMapColorAndLight(
                SectionVoxelSnapshot.NO_MAP_COLOR,
                15,
                3
        );
        flags[above] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluidTypes,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 3, 3);
        SectionFace topFace = geometry.faces().stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("fluid top face missing"));

        int expectedLight = 0xF3;
        int expectedVertex = PackedVoxelLighting.packVertex(3 * 16, 15 * 16, 1.0F);
        require(SectionVoxelSnapshot.mapColorRgb(topFace.mapColor()) == 0x2F69D9,
                "fluid light repair must preserve the dedicated fluid tint");
        require(SectionVoxelSnapshot.packedLight(topFace.mapColor()) == expectedLight,
                "fluid faces must use FluidRenderer LightCoordsUtil.max(pos, pos.above()) packed light");
        require(topFace.vertexLighting0() == expectedVertex
                        && topFace.vertexLighting1() == expectedVertex
                        && topFace.vertexLighting2() == expectedVertex
                        && topFace.vertexLighting3() == expectedVertex,
                "fluid faces must carry flat FluidRenderer lighting instead of block AO corner lighting");
    }

    private static void usesVanillaFluidFaceOcclusionAgainstSolidBlocks() {
        SectionKey key = new SectionKey(4, 0, 10);
        int waterBlockStateId = 91;
        int stoneBlockStateId = 1;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int water = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int above = SectionVoxelSnapshot.localBlockIndex(8, 8, 8);
        int below = SectionVoxelSnapshot.localBlockIndex(8, 6, 8);

        ids[water] = waterBlockStateId;
        fluidIds[water] = waterBlockStateId;
        fluids[water] = 8;
        fluidMapColors[water] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[water] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[above] = stoneBlockStateId;
        ids[below] = stoneBlockStateId;
        flags[above] = (byte) (SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS
                | SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN);
        flags[below] = flags[above];

        SectionGeometrySnapshot geometry = new SectionMesher(
                VoxelMaterialClassifier.DEFAULT_CONSERVATIVE,
                ignored -> false,
                new SectionMesher.BlockSemantics() {
                    @Override
                    public Boolean fluidFaceOccluded(int voxelTypeId, FaceDirection direction, float fluidHeight) {
                        if (voxelTypeId != stoneBlockStateId) {
                            return null;
                        }
                        return direction == FaceDirection.NEGATIVE_Y || fluidHeight >= 1.0F;
                    }
                }
        ).build(new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        ), 3, 3);

        require(geometry.faces().stream().anyMatch(face ->
                        face.x() == 8
                                && face.y() == 7
                                && face.z() == 8
                                && face.direction() == FaceDirection.POSITIVE_Y
                                && face.mediumAmount() == 8),
                "vanilla FluidRenderer keeps partial-height water top faces under a full solid block");
        require(geometry.faces().stream().noneMatch(face ->
                        face.x() == 8
                                && face.y() == 7
                                && face.z() == 8
                                && face.direction() == FaceDirection.NEGATIVE_Y
                                && face.mediumAmount() == 8),
                "vanilla FluidRenderer culls liquid bottom faces against a full solid block");
    }

    private static void keepsVanillaFluidFacesAgainstShapeEmptyNeighbors() {
        SectionKey key = new SectionKey(4, 0, 11);
        int waterBlockStateId = 91;
        int glassBlockStateId = 20;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int water = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int glass = SectionVoxelSnapshot.localBlockIndex(9, 7, 8);

        ids[water] = waterBlockStateId;
        fluidIds[water] = waterBlockStateId;
        fluids[water] = 8;
        fluidMapColors[water] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[water] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[glass] = glassBlockStateId;
        flags[glass] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;

        SectionGeometrySnapshot geometry = new SectionMesher(
                VoxelMaterialClassifier.DEFAULT_CONSERVATIVE,
                ignored -> false,
                new SectionMesher.BlockSemantics() {
                    @Override
                    public Boolean fluidFaceOccluded(int voxelTypeId, FaceDirection direction, float fluidHeight) {
                        return voxelTypeId == glassBlockStateId ? false : null;
                    }
                }
        ).build(new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        ), 3, 3);

        geometry.faces().stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_X)
                .filter(face -> face.mediumAmount() == 8)
                .findFirst()
                .orElseThrow(() -> new AssertionError("water side face against glass neighbor missing"));
    }

    private static void emitsDynamicFluidSurfaceHeights() {
        SectionKey key = new SectionKey(5, 0, 8);
        int waterBlockStateId = 91;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int source = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int eastFlow = SectionVoxelSnapshot.localBlockIndex(9, 7, 8);
        ids[source] = waterBlockStateId;
        fluidIds[source] = waterBlockStateId;
        fluids[source] = 8;
        fluidMapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[source] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[eastFlow] = waterBlockStateId;
        fluidIds[eastFlow] = waterBlockStateId;
        fluids[eastFlow] = 2;
        fluidMapColors[eastFlow] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[eastFlow] = flags[source];

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 3, 3);
        SectionFace topFace = geometry.faces().stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("flowing fluid top face missing"));
        require(topFace.fluidHeight0() != topFace.fluidHeight1()
                        || topFace.fluidHeight1() != topFace.fluidHeight2()
                        || topFace.fluidHeight2() != topFace.fluidHeight3(),
                "flowing fluid top face must carry corner heights instead of a static full cube surface");

        SectionTriangleMesh mesh = new SectionMeshBuilder().build(geometry);
        float[] positions = mesh.vertexPositionsAsFloats();
        boolean sawNonIntegerFluidY = false;
        byte[] mediumAmounts = mesh.faceFluidAmounts();
        for (int face = 0; face < mesh.faceCount(); face++) {
            if (Byte.toUnsignedInt(mediumAmounts[face]) == 0) {
                continue;
            }
            int vertexBase = face * 4 * 3;
            for (int vertex = 0; vertex < 4; vertex++) {
                float y = positions[vertexBase + vertex * 3 + 1];
                if (Math.abs(y - Math.round(y)) > 0.001F) {
                    sawNonIntegerFluidY = true;
                }
            }
        }
        require(sawNonIntegerFluidY, "flowing fluid mesh must emit non-integer surface vertices");
    }

    private static void samplesVanillaEmptyNonFluidNeighborsForFluidCornerHeights() {
        SectionKey key = new SectionKey(5, 0, 18);
        int waterBlockStateId = 91;
        int transparentNonSolidBlockStateId = 144;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int source = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int transparentNeighbor = SectionVoxelSnapshot.localBlockIndex(9, 7, 8);
        ids[source] = waterBlockStateId;
        fluidIds[source] = waterBlockStateId;
        fluids[source] = 8;
        fluidMapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[source] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[transparentNeighbor] = transparentNonSolidBlockStateId;
        flags[transparentNeighbor] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;

        SectionFace topFace = new SectionMesher().build(new SectionVoxelSnapshot(
                        key,
                        ids,
                        fluidIds,
                        fluids,
                        mapColors,
                        fluidMapColors,
                        lightEmissions,
                        flags,
                        shadeBrightnesses,
                        false,
                        true
                ), 3, 3)
                .faces()
                .stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("non-solid-neighbor fluid top face missing"));

        int emptySampleHeight = Math.round(((8.0F / 9.0F) * 10.0F / 12.0F) * SectionFace.FLUID_HEIGHT_SCALE);
        require(topFace.fluidHeight1() == emptySampleHeight
                        && topFace.fluidHeight2() == emptySampleHeight,
                "known non-solid non-fluid samples must participate as vanilla 0.0 fluid-height samples");
        require(topFace.fluidHeight0() == emptySampleHeight
                        && topFace.fluidHeight3() == emptySampleHeight,
                "air samples must also participate as vanilla 0.0 fluid-height samples instead of solid/missing samples");
    }

    private static void excludesVanillaSolidNeighborsFromFluidCornerHeights() {
        SectionKey key = new SectionKey(5, 0, 19);
        int waterBlockStateId = 91;
        int solidBlockStateId = 12;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int source = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int eastSolid = SectionVoxelSnapshot.localBlockIndex(9, 7, 8);
        int southSolid = SectionVoxelSnapshot.localBlockIndex(8, 7, 9);
        ids[source] = waterBlockStateId;
        fluidIds[source] = waterBlockStateId;
        fluids[source] = 8;
        fluidMapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[source] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[eastSolid] = solidBlockStateId;
        ids[southSolid] = solidBlockStateId;
        flags[eastSolid] = (byte) (SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN);
        flags[southSolid] = flags[eastSolid];

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        ));
        require((encoded.materialFlagsAt(9, 7, 8) & SectionVoxelSnapshot.FLAG_FLUID_HEIGHT_SOLID) != 0,
                "encoded section snapshots must preserve vanilla fluid-height solid facts");

        SectionFace topFace = new SectionMesher().build(encoded, SectionNeighborhood.empty(key))
                .faces()
                .stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("solid-neighbor fluid top face missing"));

        int sourceOnlyHeight = Math.round((8.0F / 9.0F) * SectionFace.FLUID_HEIGHT_SCALE);
        int oneEmptySampleHeight = Math.round(((8.0F / 9.0F) * 10.0F / 11.0F) * SectionFace.FLUID_HEIGHT_SCALE);
        int twoEmptySamplesHeight = Math.round(((8.0F / 9.0F) * 10.0F / 12.0F) * SectionFace.FLUID_HEIGHT_SCALE);
        require(topFace.fluidHeight1() == sourceOnlyHeight,
                "vanilla solid samples must be excluded from fluid corner averaging");
        require(topFace.fluidHeight0() == oneEmptySampleHeight
                        && topFace.fluidHeight2() == oneEmptySampleHeight,
                "mixed solid and empty samples must keep only the empty sample in fluid corner averaging");
        require(topFace.fluidHeight3() == twoEmptySamplesHeight,
                "corners bounded only by empty samples must remain lower than solid-bounded corners");
    }

    private static void ignoresDiagonalOnlyFluidForVanillaCornerHeights() {
        SectionKey key = new SectionKey(5, 0, 9);
        int waterBlockStateId = 91;
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int source = SectionVoxelSnapshot.localBlockIndex(8, 7, 8);
        int diagonalOnly = SectionVoxelSnapshot.localBlockIndex(9, 7, 9);
        ids[source] = waterBlockStateId;
        fluidIds[source] = waterBlockStateId;
        fluids[source] = 8;
        fluidMapColors[source] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[source] = SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        ids[diagonalOnly] = waterBlockStateId;
        fluidIds[diagonalOnly] = waterBlockStateId;
        fluids[diagonalOnly] = 2;
        fluidMapColors[diagonalOnly] = SectionVoxelSnapshot.packMapColorAndLight(0x2F69D9, 15, 0);
        flags[diagonalOnly] = flags[source];

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 3, 3);
        SectionFace topFace = geometry.faces().stream()
                .filter(face -> face.x() == 8 && face.y() == 7 && face.z() == 8)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("diagonal-only fluid top face missing"));

        require(topFace.fluidHeight0() == topFace.fluidHeight1()
                        && topFace.fluidHeight1() == topFace.fluidHeight2()
                        && topFace.fluidHeight2() == topFace.fluidHeight3(),
                "vanilla FluidRenderer ignores diagonal-only neighbors when both edge neighbors are absent");
    }

    private static void samplesCrossSectionFluidCornerHeightsFromCompleteNeighborhood() {
        SectionKey centerKey = new SectionKey(6, 0, 9);
        int waterBlockStateId = 91;
        int waterTypeId = 7;
        SectionVoxelSnapshot center = singleLiquidVoxelSection(centerKey, 15, 7, 15, waterBlockStateId, waterTypeId, 4);
        SectionVoxelSnapshot east = singleLiquidVoxelSection(new SectionKey(7, 0, 9), 0, 7, 15, waterBlockStateId, waterTypeId, 2);
        SectionVoxelSnapshot south = singleLiquidVoxelSection(new SectionKey(6, 0, 10), 15, 7, 0, waterBlockStateId, waterTypeId, 2);
        SectionVoxelSnapshot diagonal = singleLiquidVoxelSection(new SectionKey(7, 0, 10), 0, 7, 0, waterBlockStateId, waterTypeId, 8);
        SectionNeighborhood completeNeighborhood = SectionNeighborhood.fromSnapshots(
                centerKey,
                Map.of(
                        east.key(), east,
                        south.key(), south,
                        diagonal.key(), diagonal
                )
        );

        SectionFace completeCorner = new SectionMesher().build(center, 4, 4, completeNeighborhood)
                .faces()
                .stream()
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("complete-neighborhood fluid top face missing"));
        require(completeCorner.fluidHeight1() > completeCorner.fluidHeight0(),
                "cross-section fluid corner must sample diagonal section when both edge samples exist");

        SectionNeighborhood missingDiagonalNeighborhood = SectionNeighborhood.fromSnapshots(
                centerKey,
                Map.of(
                        east.key(), east,
                        south.key(), south
                )
        );
        SectionFace missingDiagonalCorner = new SectionMesher().build(center, 3, 3, missingDiagonalNeighborhood)
                .faces()
                .stream()
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing-diagonal fluid top face missing"));
        require(missingDiagonalCorner.fluidHeight1() < completeCorner.fluidHeight1(),
                "missing diagonal section must not be fabricated during fluid corner smoothing");
    }

    private static void marksNeighborSectionsDirtyWhenBoundaryDependenciesChange() {
        SceneDatabase database = new SceneDatabase();
        SectionKey left = new SectionKey(30, 0, 31);
        SectionKey right = new SectionKey(31, 0, 31);

        database.replaceChunkSnapshot(new ChunkSnapshot(left.chunkKey(), 0, List.of(filledSection(left, 11))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(right.chunkKey(), 0, List.of(filledSection(right, 12))));
        SceneUpdateBatch rightLoaded = database.drainPendingUpdates();
        require(rightLoaded.sectionSnapshots().containsKey(left),
                "loading an adjacent section must rebuild the existing neighbor boundary");
        require(rightLoaded.sectionSnapshots().containsKey(right),
                "loading an adjacent section must include the new section snapshot");
        require(database.snapshotNeighborSections(left).get(FaceDirection.POSITIVE_X).key().equals(right),
                "scene database should expose the positive-X neighbor snapshot");

        database.unloadChunk(right.chunkKey().x(), right.chunkKey().z());
        SceneUpdateBatch rightUnloaded = database.drainPendingUpdates();
        require(rightUnloaded.removedSections().contains(right), "unloaded section should be removed");
        require(rightUnloaded.sectionSnapshots().containsKey(left),
                "unloading an adjacent section must rebuild the surviving neighbor boundary");
        require(!database.snapshotNeighborSections(left).containsKey(FaceDirection.POSITIVE_X),
                "unloaded neighbor must disappear from boundary meshing input");
    }

    private static void identicalBoundarySnapshotsDoNotRedirtyNeighbors() {
        SceneDatabase database = new SceneDatabase();
        SectionKey left = new SectionKey(30, 0, 31);
        SectionKey right = new SectionKey(31, 0, 31);
        database.replaceChunkSnapshot(new ChunkSnapshot(left.chunkKey(), 0, List.of(filledSection(left, 11))));
        database.replaceChunkSnapshot(new ChunkSnapshot(right.chunkKey(), 0, List.of(filledSection(right, 12))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(left.chunkKey(), 0, List.of(filledSection(left, 11))));
        SceneUpdateBatch unchanged = database.drainPendingUpdates();
        require(!unchanged.dirtySections().contains(left),
                "identical boundary replacement must not dirty its section");
        require(!unchanged.dirtySections().contains(right),
                "identical boundary replacement must not redirty existing neighbor section");
        require(!unchanged.hasChanges(), "identical boundary replacement should be scene-stable");
    }

    private static void marksDiagonalNeighborSectionsDirtyForCornerDependencies() {
        SceneDatabase database = new SceneDatabase();
        SectionKey center = new SectionKey(40, 0, 41);
        SectionKey diagonal = new SectionKey(41, 0, 42);

        database.replaceChunkSnapshot(new ChunkSnapshot(center.chunkKey(), 0, List.of(filledSection(center, 11))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(diagonal.chunkKey(), 0, List.of(filledSection(diagonal, 12))));
        SceneUpdateBatch diagonalLoaded = database.drainPendingUpdates();
        require(diagonalLoaded.sectionSnapshots().containsKey(center),
                "loading a diagonal section must rebuild existing fluid/AO corner dependents");
        require(diagonalLoaded.sectionSnapshots().containsKey(diagonal),
                "loading a diagonal section must include the new section snapshot");
        require(database.snapshotSectionNeighborhood(center).snapshots().containsKey(diagonal),
                "scene database should expose diagonal section snapshots for corner sampling");
    }

    private static void compiledBoundaryOwnsNeighborGenerationUntilCenterRefresh() {
        SectionKey centerKey = new SectionKey(4, 5, 6);
        SectionKey positiveXKey = new SectionKey(5, 5, 6);
        SectionVoxelSnapshot center = singleVoxelSection(centerKey, 15, 4, 4, 73);
        SectionBoundarySnapshot solidBoundary = boundaryWithGeometrySample(
                16,
                4,
                4,
                91,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                        | SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS
                        | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
        );
        SceneDatabase database = new SceneDatabase();
        database.replaceRenderDirtySectionSnapshot(center.withCapturedBoundary(solidBoundary));
        database.drainPendingUpdates();

        SceneDatabase.SectionBuildInput first = database.snapshotSectionBuildInput(centerKey);
        require(first != null, "compiled center build input should exist");
        SectionGeometrySnapshot firstGeometry = new SectionMesher().build(
                first.snapshot(), 0, 0, first.neighborhood()
        );
        require(firstGeometry.faces().stream().noneMatch(face ->
                        face.x() == 15 && face.y() == 4 && face.z() == 4
                                && face.direction() == FaceDirection.POSITIVE_X),
                "captured compiled boundary must cull the center's positive-X face");

        database.replaceRenderDirtySectionSnapshot(center);
        require(database.snapshotSectionBuildInput(centerKey).revision().equals(first.revision()),
                "an identical center-only publication must preserve the stronger compiled halo generation");
        database.drainPendingUpdates();

        SectionVoxelSnapshot lateAirNeighbor = new SectionVoxelSnapshot(
                positiveXKey,
                new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                true,
                false
        );
        database.replaceRenderDirtySectionSnapshot(lateAirNeighbor);
        SceneUpdateBatch lateNeighborBatch = database.drainPendingUpdates();
        require(!lateNeighborBatch.sectionSnapshots().containsKey(centerKey),
                "late neighbor publication must not redirty a center that owns a coherent compiled halo");
        SceneDatabase.SectionBuildInput afterLateNeighbor = database.snapshotSectionBuildInput(centerKey);
        require(afterLateNeighbor != null && afterLateNeighbor.revision().equals(first.revision()),
                "late neighbor revision must not replace a coherent compiled center generation");

        SectionBoundarySnapshot airBoundary = boundaryWithGeometrySample(
                16,
                4,
                4,
                0,
                SectionVoxelSnapshot.FLAG_AIR
                        | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                        | SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT
        );
        database.replaceRenderDirtySectionSnapshot(center.withCapturedBoundary(airBoundary));
        SceneDatabase.SectionBuildInput refreshed = database.snapshotSectionBuildInput(centerKey);
        require(refreshed != null && !refreshed.revision().equals(first.revision()),
                "a new compiled center halo must advance the build generation");
        SectionGeometrySnapshot refreshedGeometry = new SectionMesher().build(
                refreshed.snapshot(), 0, 0, refreshed.neighborhood()
        );
        require(refreshedGeometry.faces().stream().anyMatch(face ->
                        face.x() == 15 && face.y() == 4 && face.z() == 4
                                && face.direction() == FaceDirection.POSITIVE_X),
                "a refreshed air boundary must expose the center's positive-X face");
    }

    private static void buildsSnapshotGeometryEquivalentToEncodedGeometry() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = 5;
        ids[SectionVoxelSnapshot.localBlockIndex(2, 1, 1)] = 6;
        fluids[SectionVoxelSnapshot.localBlockIndex(2, 1, 1)] = 4;
        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(key, ids, fluids, false, true);
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(snapshot);
        SectionMesher mesher = new SectionMesher();

        SectionGeometrySnapshot fromEncoded = mesher.build(encoded);
        SectionGeometrySnapshot fromSnapshot = mesher.build(snapshot, encoded.paletteSize(), encoded.runCount());

        require(fromSnapshot.faces().equals(fromEncoded.faces()),
                "snapshot direct meshing must preserve encoded meshing output");
        require(fromSnapshot.sourcePaletteSize() == encoded.paletteSize(),
                "snapshot direct meshing should retain encoded palette diagnostic");
        require(fromSnapshot.sourceRunCount() == encoded.runCount(),
                "snapshot direct meshing should retain encoded run diagnostic");
    }

    private static void packedLightingMatchesReferenceLighting() {
        PackedVoxelLighting.LightSampler referenceSampler = (x, y, z) -> {
            if (Math.abs(x) > 3 || Math.abs(y) > 3 || Math.abs(z) > 3) {
                return null;
            }
            int seed = x * 73 + y * 151 + z * 211;
            int compactLight = ((seed >>> 1) & 0xF0) | (seed & 0x0F);
            int emission = Math.floorMod(seed, 16);
            int shade = Math.floorMod(seed * 17, 256);
            int flags = (seed & 1) == 0
                    ? SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT
                    : 0;
            return new PackedVoxelLighting.LightSample(compactLight, emission, shade, flags);
        };
        PackedVoxelLighting.PackedLightSampler packedSampler = (x, y, z) -> {
            PackedVoxelLighting.LightSample sample = referenceSampler.sample(x, y, z);
            return sample == null ? 0L : PackedVoxelLighting.packLightSample(
                    sample.compactLight(), sample.lightEmission(), sample.shadeByte(), sample.materialFlags());
        };
        int[] actual = new int[4];
        for (FaceDirection direction : FaceDirection.values()) {
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        int[] expected = PackedVoxelLighting.fullCubeFace(
                                direction, x, y, z, referenceSampler, true);
                        PackedVoxelLighting.fullCubeFacePacked(
                                direction, x, y, z, packedSampler, true, actual);
                        require(Arrays.equals(expected, actual),
                                "packed lighting must exactly match reference lighting for "
                                        + direction + " at " + x + "," + y + "," + z);
                    }
                }
            }
        }
    }

    private static void sectionMesherScratchDoesNotLeakAcrossBuilds() {
        SectionMesher mesher = new SectionMesher();
        SectionKey firstKey = new SectionKey(70, 3, 71);
        SectionKey secondKey = new SectionKey(-80, 5, -81);
        SectionVoxelSnapshot first = singleLiquidVoxelSection(firstKey, 2, 3, 4, 19, 7);
        SectionVoxelSnapshot second = filledSection(secondKey, 73);

        SectionGeometrySnapshot firstBuild = mesher.build(first, 2, 2);
        mesher.build(second, 1, 1);
        SectionGeometrySnapshot rebuilt = mesher.build(first, 2, 2);

        require(firstBuild.faces().equals(rebuilt.faces()),
                "thread-local mesher scratch must not retain the intervening section's values");
        require(firstBuild.sourcePaletteSize() == rebuilt.sourcePaletteSize()
                        && firstBuild.sourceRunCount() == rebuilt.sourceRunCount(),
                "scratch reuse must preserve section diagnostics");
    }

    private static void preservesRendererMaterialFactsThroughMeshing() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int index = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        ids[index] = 5;
        mapColors[index] = 0x2255AA;
        lightEmissions[index] = 11;
        flags[index] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                false
        );
        SectionTriangleMesh mesh = new SectionMeshBuilder().build(
                new SectionMesher().build(snapshot, 1, 1)
        );

        require(mesh.faceCount() == 6, "single visible voxel should still produce 6 mesh faces");
        int[] faceMapColors = mesh.faceMapColors();
        byte[] faceLightEmissions = mesh.faceLightEmissions();
        byte[] faceMaterialFlags = mesh.faceMaterialFlags();
        for (int face = 0; face < mesh.faceCount(); face++) {
            require(faceMapColors[face] == 0x2255AA, "mesh face should preserve map color");
            require(Byte.toUnsignedInt(faceLightEmissions[face]) == 11, "mesh face should preserve light emission");
            require((Byte.toUnsignedInt(faceMaterialFlags[face])
                    & SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE) != 0, "mesh face should preserve material flags");
        }
    }

    private static void usesExteriorPackedLightForVisibleFaces() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int blockIndex = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        int exteriorLightIndex = SectionVoxelSnapshot.localBlockIndex(1, 2, 1);
        ids[blockIndex] = 5;
        mapColors[blockIndex] = SectionVoxelSnapshot.packMapColorAndLight(0x2255AA, 0, 0);
        mapColors[exteriorLightIndex] = SectionVoxelSnapshot.packMapColorAndLight(
                SectionVoxelSnapshot.NO_MAP_COLOR,
                15,
                3
        );
        flags[blockIndex] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        flags[exteriorLightIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                false
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 2, 2);
        SectionFace topFace = geometry.faces().stream()
                .filter(face -> face.x() == 1 && face.y() == 1 && face.z() == 1)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("top face should be visible against exterior air light"));

        require(
                SectionVoxelSnapshot.mapColorRgb(topFace.mapColor()) == 0x2255AA,
                "visible face must keep the source block tint/map color"
        );
        require(
                SectionVoxelSnapshot.packedLight(topFace.mapColor()) == 0xF3,
                "visible face must sample packed light from the exterior neighbor, not the solid block interior"
        );
    }

    private static void usesAdjacentExteriorPackedLightWhenDirectExteriorLightIsStale() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int blockIndex = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        int staleExteriorIndex = SectionVoxelSnapshot.localBlockIndex(1, 2, 1);
        int adjacentExteriorIndex = SectionVoxelSnapshot.localBlockIndex(2, 2, 1);

        ids[blockIndex] = 5;
        mapColors[blockIndex] = SectionVoxelSnapshot.packMapColorAndLight(0x335577, 0, 0);
        mapColors[staleExteriorIndex] = SectionVoxelSnapshot.packMapColorAndLight(
                SectionVoxelSnapshot.NO_MAP_COLOR,
                0,
                0
        );
        mapColors[adjacentExteriorIndex] = SectionVoxelSnapshot.packMapColorAndLight(
                SectionVoxelSnapshot.NO_MAP_COLOR,
                14,
                2
        );
        flags[blockIndex] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        flags[staleExteriorIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        flags[adjacentExteriorIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                false
        );
        SectionGeometrySnapshot geometry = new SectionMesher().build(snapshot, 2, 3);
        SectionFace topFace = geometry.faces().stream()
                .filter(face -> face.x() == 1 && face.y() == 1 && face.z() == 1)
                .filter(face -> face.direction() == FaceDirection.POSITIVE_Y)
                .findFirst()
                .orElseThrow(() -> new AssertionError("dug top face should stay visible against stale exterior air"));

        require(
                SectionVoxelSnapshot.mapColorRgb(topFace.mapColor()) == 0x335577,
                "dug face must keep its source block tint/map color"
        );
        require(
                SectionVoxelSnapshot.packedLight(topFace.mapColor()) == 0xE2,
                "dug face must borrow valid light from the exterior face neighborhood when the direct air sample is stale"
        );
        require(
                PackedVoxelLighting.smoothSky(topFace.vertexLighting0()) >= 14 * 16
                        && PackedVoxelLighting.smoothBlock(topFace.vertexLighting0()) >= 2 * 16
                        && PackedVoxelLighting.smoothSky(topFace.vertexLighting1()) >= 14 * 16
                        && PackedVoxelLighting.smoothBlock(topFace.vertexLighting1()) >= 2 * 16
                        && PackedVoxelLighting.smoothSky(topFace.vertexLighting2()) >= 14 * 16
                        && PackedVoxelLighting.smoothBlock(topFace.vertexLighting2()) >= 2 * 16
                        && PackedVoxelLighting.smoothSky(topFace.vertexLighting3()) >= 14 * 16
                        && PackedVoxelLighting.smoothBlock(topFace.vertexLighting3()) >= 2 * 16,
                "dug face vertex lighting must receive the same stale-air repair as the face light"
        );
    }

    private static void skipsInvisibleNonFluidBlocksDuringMeshing() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = 123;

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                false
        );

        require(new SectionMesher().build(snapshot, 1, 1).faceCount() == 0,
                "invisible non-fluid blocks must not create RT geometry");
    }

    private static void appliesEncodedSectionsToGeometryCache() {
        SectionKey key = new SectionKey(1, 2, 3);
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(key, 9));
        SectionGeometryCache cache = new SectionGeometryCache();
        SectionGeometryCache.ApplyResult result = cache.apply(Map.of(key, encoded), Set.of(), false);

        require(result.builtInBatch() == 1, "geometry cache should build one section");
        require(result.facesInBatch() == 1536, "filled 16x16x16 section should expose only outer cube faces");
        require(cache.snapshot(key).faceCount() == 1536, "cached geometry face count mismatch");

        cache.apply(Map.of(), Set.of(), true);
        require(cache.summary().cachedSections() == 0, "full resync should clear geometry cache");
        require(cache.summary().cachedEstimatedBytes() == 0L, "full resync should clear geometry byte estimate");
    }

    private static void tracksGeometryCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SectionKey key = new SectionKey(4, 5, 6);
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(key, 33));
        SectionGeometryCache cache = new SectionGeometryCache(new SectionMesher(), budget);

        SectionGeometryCache.ApplyResult result = cache.apply(Map.of(key, encoded), Set.of(), false);
        require(result.cachedEstimatedBytes() > 0L, "geometry cache should track cached bytes");
        require(result.overBudget(), "tiny geometry budget should be exceeded");

        SectionGeometryCache.ApplyResult removal = cache.apply(Map.of(), Set.of(key), false);
        require(removal.cachedEstimatedBytes() == 0L, "geometry removal should subtract cached bytes");
        require(!removal.overBudget(), "empty geometry cache should not be over budget");
    }

    private static void evictsOldGeometryStagingWhenBudgetIsExceeded() {
        SectionKey first = new SectionKey(12, 0, 13);
        SectionKey second = new SectionKey(12, 1, 13);
        SectionGeometrySnapshot firstGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(first, 21)));
        SceneCacheBudget budget = new SceneCacheBudget(
                1L,
                firstGeometry.estimatedBytes(),
                1L
        );
        SectionGeometryCache cache = new SectionGeometryCache(new SectionMesher(), budget);

        cache.applyPrepared(Map.of(first, firstGeometry), Set.of(), false);
        SectionGeometrySnapshot secondGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 22)));
        SectionGeometryCache.ApplyResult secondResult = cache.applyPrepared(
                Map.of(second, secondGeometry),
                Set.of(),
                false
        );

        require(cache.snapshot(first) == null, "old geometry staging should be evicted under budget pressure");
        require(cache.snapshot(second) != null, "new geometry staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 1, "geometry eviction count mismatch");
        require(secondResult.cachedSections() == 1, "geometry cache should stay bounded after eviction");
    }

    private static void productionGeometryStagingDoesNotRetainCommittedFaces() {
        SectionGeometryCache cache = SectionGeometryCache.transientProductionStaging();
        SectionKey first = new SectionKey(20, 1, 20);
        SectionKey second = new SectionKey(21, 1, 20);
        SectionGeometrySnapshot firstGeometry = new SectionMesher().build(
                SectionEncodedSnapshot.encode(filledSection(first, 41))
        );
        SectionGeometrySnapshot secondGeometry = new SectionMesher().build(
                SectionEncodedSnapshot.encode(filledSection(second, 42))
        );

        SectionGeometryCache.ApplyResult firstResult = cache.applyPrepared(
                Map.of(first, firstGeometry),
                Set.of(),
                false
        );
        SectionGeometryCache.ApplyResult secondResult = cache.applyPrepared(
                Map.of(second, secondGeometry),
                Set.of(first),
                false
        );

        require(firstResult.geometrySections().get(first) == firstGeometry,
                "production staging must preserve the current commit payload");
        require(secondResult.geometrySections().get(second) == secondGeometry,
                "later production commits must preserve their own payload");
        require(cache.snapshot(first) == null && cache.snapshot(second) == null,
                "production staging must not retain object-heavy face snapshots after commit");
        require(cache.summary().cachedSections() == 0,
                "production geometry staging must remain section-count bounded");
        require(cache.summary().cachedEstimatedBytes() == 0L,
                "production geometry staging must retain no estimated face bytes");
        require(cache.summary().builtSections() == 2L,
                "transient production staging must preserve build telemetry");
    }

    private static void buildsTriangleMeshFromSectionGeometry() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = 5;

        SectionGeometrySnapshot geometry = new SectionMesher().build(
                SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(key, ids, fluids, false, false))
        );
        SectionTriangleMesh mesh = new SectionMeshBuilder().build(geometry);
        require(mesh.faceCount() == 6, "single voxel should produce 6 mesh faces");
        require(mesh.vertexCount() == 24, "single voxel should produce 24 duplicated vertices");
        require(mesh.triangleCount() == 12, "single voxel should produce 12 triangles");
        require(mesh.indexCount() == 36, "single voxel should produce 36 indices");

        short[] positions = mesh.vertexPositions();
        positions[0] = 99;
        require(mesh.vertexPositions()[0] != 99, "mesh vertex accessor must not expose internal array");
    }

    private static void buildsTriangleMeshDirectlyFromPrimitiveStaging() {
        SectionKey key = new SectionKey(0, 0, 1);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(1, 1, 1)] = 5;
        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(key, ids, fluids, false, false);
        SectionMesher mesher = new SectionMesher();
        SectionMeshBuilder builder = new SectionMeshBuilder();

        SectionTriangleMesh diagnosticMesh = builder.build(mesher.build(snapshot, 1, 1));
        SectionTriangleMesh workerMesh = builder.build(mesher.stage(snapshot, SectionNeighborhood.empty(key)));

        require(Arrays.equals(workerMesh.vertexPositions(), diagnosticMesh.vertexPositions()),
                "primitive staging must preserve packed cube vertex positions");
        require(Arrays.equals(workerMesh.indices(), diagnosticMesh.indices()),
                "primitive staging must preserve triangle topology");
        require(Arrays.equals(workerMesh.faceVoxelStateIds(), diagnosticMesh.faceVoxelStateIds()),
                "primitive staging must preserve block material identities");
        require(Arrays.equals(workerMesh.faceMapColors(), diagnosticMesh.faceMapColors()),
                "primitive staging must preserve map-color lighting");
        require(Arrays.equals(workerMesh.faceVertexLighting0(), diagnosticMesh.faceVertexLighting0())
                        && Arrays.equals(workerMesh.faceVertexLighting1(), diagnosticMesh.faceVertexLighting1())
                        && Arrays.equals(workerMesh.faceVertexLighting2(), diagnosticMesh.faceVertexLighting2())
                        && Arrays.equals(workerMesh.faceVertexLighting3(), diagnosticMesh.faceVertexLighting3()),
                "primitive staging must preserve all per-vertex lighting lanes");
        require(Arrays.equals(workerMesh.faceTextureIds(), diagnosticMesh.faceTextureIds())
                        && Arrays.equals(workerMesh.faceUv0(), diagnosticMesh.faceUv0())
                        && Arrays.equals(workerMesh.faceUv1(), diagnosticMesh.faceUv1())
                        && Arrays.equals(workerMesh.faceUv2(), diagnosticMesh.faceUv2())
                        && Arrays.equals(workerMesh.faceUv3(), diagnosticMesh.faceUv3()),
                "primitive staging must preserve texture and UV selection");
    }

    private static void workerMeshPublishesOneCompactMaterialIdentity() {
        int opaqueLighting = PackedVoxelLighting.packVertex(32, 48, 0.75F);
        int cutoutLighting = PackedVoxelLighting.packVertex(64, 80, 1.0F);
        int fluidLighting = PackedVoxelLighting.packVertex(96, 112, 1.0F);
        int visibleFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace opaqueFace = new SectionFace(
                1, 1, 1, FaceDirection.POSITIVE_Z, 101, 0,
                SectionVoxelSnapshot.packMapColorAndLight(0x224466, 3, 2), 4, visibleFlags, true,
                opaqueLighting, opaqueLighting, opaqueLighting, opaqueLighting
        );
        SectionFace cutoutFace = new SectionFace(
                2, 1, 1, FaceDirection.POSITIVE_Y, 102, 0,
                SectionVoxelSnapshot.packMapColorAndLight(0x55AA33, 7, 1), 9, visibleFlags, true,
                cutoutLighting, cutoutLighting, cutoutLighting, cutoutLighting
        );
        int fluidFlags = visibleFlags | SectionVoxelSnapshot.FLAG_LIQUID;
        SectionFace fluidOverlayFace = new SectionFace(
                3, 1, 1, FaceDirection.NEGATIVE_X, 103, 8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0), 12, fluidFlags, true,
                fluidLighting, fluidLighting, fluidLighting, fluidLighting
        ).withFluidOverlay(true);
        RtTextureCatalog.FaceTexture opaqueTexture = new RtTextureCatalog.FaceTexture(
                21, 1, 2, 3, 4, false, -1, false, true
        );
        RtTextureCatalog.FaceTexture cutoutTexture = new RtTextureCatalog.FaceTexture(
                22, 5, 6, 7, 8, false, -1, true, true
        );
        RtTextureCatalog.FaceTexture fluidTexture = new RtTextureCatalog.FaceTexture(
                23, 9, 10, 11, 12, true, false, true
        );
        RtTextureCatalog.FaceTexture overlayTexture = new RtTextureCatalog.FaceTexture(
                24, 13, 14, 15, 16, true, false, true
        );
        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (voxelTypeId, ignoredDirection) -> voxelTypeId == 102 ? cutoutTexture : opaqueTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredAmount, ignoredFlowing, overlay) ->
                        overlay ? overlayTexture : fluidTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(9, 3, 10),
                List.of(opaqueFace, cutoutFace, fluidOverlayFace),
                1,
                1
        ));

        RtSceneMaterialTable.SectionMaterial workerPublication = mesh.packedMaterialPublication();
        require(workerPublication != null && !workerPublication.meshBackedPublication(),
                "production mesh workers must seal one compact publication before queue handoff");
        require(RtSceneMaterialTable.SectionMaterial.fromMesh(mesh) == workerPublication,
                "material admission must share the worker publication identity without repacking");
        require(workerPublication.detachedPublication() == workerPublication,
                "stable material slots must reuse the same already-detached worker publication");
        require(workerPublication.matchesMesh(mesh),
                "worker packing must preserve every face field consumed by material matching");
        require(workerPublication.secondGeometryFaceOffset() == 2,
                "opaque and fluid faces must precede cutout faces in BLAS primitive order");
        int[] records = workerPublication.faceRecords();
        require(records[0] == 101 && records[12] == 103 && records[24] == 102,
                "compact worker records must follow opaque-then-cutout geometry order");
        require((records[12 + 1] & 0xFF) == 8
                        && ((records[12 + 1] >>> 16) & 0xFF) == 12
                        && (records[12 + 3] & 0x3FFF_FFFF) == 24,
                "fluid amount, light emission, and overlay texture must survive worker packing");
        require((records[24 + 3] & 0x4000_0000) != 0,
                "cutout classification must survive worker packing for any-hit geometry");
        require(records[8] == opaqueLighting && records[20] == fluidLighting && records[32] == cutoutLighting,
                "per-face vertex lighting must remain aligned after opaque/cutout reordering");
    }

    private static void keepsBakedModelLightingDirectionsWhenCubeFacesAreCulled() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int center = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        ids[center] = 77;
        flags[center] = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN
                | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;

        for (FaceDirection direction : FaceDirection.values()) {
            int neighborIndex = SectionVoxelSnapshot.localBlockIndex(
                    1 + direction.stepX(),
                    1 + direction.stepY(),
                    1 + direction.stepZ()
            );
            ids[neighborIndex] = 11;
            flags[neighborIndex] = SectionVoxelSnapshot.FLAG_OCCLUDES_NEIGHBORS;
        }

        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                key,
                ids,
                fluids,
                mapColors,
                lightEmissions,
                flags,
                false,
                false
        );
        SectionGeometrySnapshot cubeGeometry = new SectionMesher(
                VoxelMaterialClassifier.DEFAULT_CONSERVATIVE,
                voxelTypeId -> false
        ).build(snapshot, 2, 7);
        require(cubeGeometry.faceCount() == 0,
                "fully occluded generated cube should not emit visible faces");

        SectionGeometrySnapshot bakedGeometry = new SectionMesher(
                VoxelMaterialClassifier.DEFAULT_CONSERVATIVE,
                voxelTypeId -> voxelTypeId == 77
        ).build(snapshot, 2, 7);
        long bakedSourceFaces = bakedGeometry.faces().stream()
                .filter(face -> face.voxelTypeId() == 77)
                .count();
        long visibleBakedFaces = bakedGeometry.faces().stream()
                .filter(face -> face.voxelTypeId() == 77)
                .filter(SectionFace::faceVisible)
                .count();
        require(bakedSourceFaces == FaceDirection.values().length,
                "baked model blocks must keep all six lighting directions even when cube faces are culled");
        require(visibleBakedFaces == 0,
                "culled baked model direction sources must not masquerade as vanilla-visible faces");
    }

    private static void emitsBakedModelQuadsWithPerDirectionLightingAndVanillaCull() {
        int voxelTypeId = 77;
        RtTextureCatalog.FaceTexture texture = RtTextureCatalog.FaceTexture.missing();
        RtTextureCatalog.ModelQuads model = new RtTextureCatalog.ModelQuads(
                false,
                List.of(
                        new RtTextureCatalog.ModelQuad(
                                testQuadPositions(),
                                FaceDirection.NEGATIVE_X,
                                texture,
                                true
                        ),
                        new RtTextureCatalog.ModelQuad(
                                testQuadPositions(),
                                FaceDirection.POSITIVE_X,
                                texture,
                                true
                        ),
                        new RtTextureCatalog.ModelQuad(
                                testQuadPositions(),
                                FaceDirection.POSITIVE_Y,
                                texture,
                                false
                        )
                )
        );

        int hiddenNegativeXLight = PackedVoxelLighting.packVertex(16, 16, 0.25F);
        int positiveXLight = PackedVoxelLighting.packVertex(80, 96, 0.75F);
        int positiveYLight = PackedVoxelLighting.packVertex(144, 160, 1.0F);
        List<SectionFace> faces = List.of(
                litFace(FaceDirection.NEGATIVE_X, voxelTypeId, false, hiddenNegativeXLight),
                litFace(FaceDirection.POSITIVE_X, voxelTypeId, true, positiveXLight),
                litFace(FaceDirection.POSITIVE_Y, voxelTypeId, false, positiveYLight)
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> model,
                (ignoredBlockStateId, ignoredDirection) -> texture
        ).build(new SectionGeometrySnapshot(new SectionKey(0, 0, 0), faces, 1, 1));

        require(mesh.faceCount() == 2,
                "baked model builder must skip hidden directional quads and keep unculled quads");
        require(Byte.toUnsignedInt(mesh.faceDirections()[0]) == FaceDirection.POSITIVE_X.ordinal(),
                "first emitted baked quad should be the visible positive-X directional quad");
        require(Byte.toUnsignedInt(mesh.faceDirections()[1]) == FaceDirection.POSITIVE_Y.ordinal(),
                "second emitted baked quad should be the unculled positive-Y quad");
        require(mesh.faceVertexLighting0()[0] == positiveXLight,
                "directional baked quad must use its own direction lighting, not the first block face");
        require(mesh.faceVertexLighting0()[1] == positiveYLight,
                "unculled baked quad must prefer its geometric direction lighting");
    }

    private static void reusesCompleteSectionModelFactsDuringMeshBuild() {
        int voxelTypeId = 77;
        int blockIndex = SectionVoxelSnapshot.localBlockIndex(1, 1, 1);
        RtTextureCatalog.FaceTexture texture = RtTextureCatalog.FaceTexture.missing();
        List<RtTextureCatalog.ModelQuad> quads = new ArrayList<>(FaceDirection.values().length);
        List<SectionFace> faces = new ArrayList<>(FaceDirection.values().length);
        for (FaceDirection direction : FaceDirection.values()) {
            quads.add(new RtTextureCatalog.ModelQuad(testQuadPositions(), direction, texture, true));
            faces.add(litFace(direction, voxelTypeId, true, PackedVoxelLighting.packVertex(64, 80, 1.0F)));
        }
        RtTextureCatalog.ModelQuads model = new RtTextureCatalog.ModelQuads(true, quads);
        SectionModelFacts modelFacts = SectionModelFacts.complete(
                new int[]{blockIndex},
                new RtTextureCatalog.ModelQuads[]{model},
                1
        );
        AtomicInteger modelResolverCalls = new AtomicInteger();
        AtomicInteger faceResolverCalls = new AtomicInteger();

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> {
                    modelResolverCalls.incrementAndGet();
                    return RtTextureCatalog.ModelQuads.generatedFaceFallback();
                },
                (ignoredBlockStateId, ignoredDirection) -> {
                    faceResolverCalls.incrementAndGet();
                    return RtTextureCatalog.FaceTexture.missing();
                }
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                faces,
                1,
                1,
                modelFacts
        ));

        require(mesh.faceCount() == FaceDirection.values().length,
                "complete section model facts must preserve all generated cube faces");
        require(modelResolverCalls.get() == 0,
                "mesh build must not resolve a model already published by the mesher");
        require(faceResolverCalls.get() == 0,
                "mesh build must reuse directional textures already present in resolved model quads");
    }

    private static void emitsBakedModelQuadsWithVanillaPerQuadTintLayers() {
        int voxelTypeId = 78;
        RtTextureCatalog.FaceTexture blankLayerTexture = new RtTextureCatalog.FaceTexture(
                11,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                0,
                true,
                true
        );
        RtTextureCatalog.FaceTexture grassLayerTexture = new RtTextureCatalog.FaceTexture(
                12,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                1,
                true,
                true
        );
        RtTextureCatalog.FaceTexture blackLayerTexture = new RtTextureCatalog.FaceTexture(
                13,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                2,
                true,
                true
        );
        RtTextureCatalog.ModelQuads model = new RtTextureCatalog.ModelQuads(
                false,
                List.of(
                        new RtTextureCatalog.ModelQuad(testQuadPositions(), FaceDirection.POSITIVE_Y, blankLayerTexture, false),
                        new RtTextureCatalog.ModelQuad(testQuadPositions(), FaceDirection.POSITIVE_Y, grassLayerTexture, false),
                        new RtTextureCatalog.ModelQuad(testQuadPositions(), FaceDirection.POSITIVE_Y, blackLayerTexture, false)
                )
        );
        int baseMapColor = SectionVoxelSnapshot.packMapColorAndLight(0xAA8844, 15, 2);
        int vertexLighting = PackedVoxelLighting.packFlatVertex(baseMapColor, FaceDirection.POSITIVE_Y);
        SectionFace sourceFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                voxelTypeId,
                0,
                baseMapColor,
                SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                0x44AA22,
                0x000000,
                SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                0,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN,
                true,
                vertexLighting,
                vertexLighting,
                vertexLighting,
                vertexLighting
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> model,
                (ignoredBlockStateId, ignoredDirection) -> RtTextureCatalog.FaceTexture.missing()
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(sourceFace),
                1,
                1
        ));

        require(mesh.faceCount() == 3, "multi-tint baked model should emit all authored quads");
        require(mesh.faceTintFlags()[0] == 0,
                "vanilla blank tint layer must not multiply the first baked quad by fallback map color");
        require(SectionVoxelSnapshot.mapColorRgb(mesh.faceMapColors()[0]) == 0xAA8844,
                "blank tint layer should keep fallback map RGB for non-tinted shader paths");
        require(mesh.faceTintFlags()[1] == 1,
                "tint layer 1 baked quad must be marked tinted");
        require(SectionVoxelSnapshot.mapColorRgb(mesh.faceMapColors()[1]) == 0x44AA22,
                "tint layer 1 baked quad must use captured vanilla tint RGB");
        require(mesh.faceTintFlags()[2] == 1,
                "black tint layer is a valid vanilla tint and must not be dropped as missing");
        require(SectionVoxelSnapshot.mapColorRgb(mesh.faceMapColors()[2]) == 0x000000,
                "black tint layer baked quad must preserve black RGB");
    }

    private static void emitsBakedFlatCutoutQuadsAsMaskedGeometry() {
        int voxelTypeId = 79;
        RtTextureCatalog.FaceTexture cutoutTexture = new RtTextureCatalog.FaceTexture(
                14,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                0,
                true,
                true
        );
        RtTextureCatalog.ModelQuads flatModel = new RtTextureCatalog.ModelQuads(
                false,
                List.of(new RtTextureCatalog.ModelQuad(
                        new float[]{
                                0.0F, 0.01F, 0.0F,
                                1.0F, 0.01F, 0.0F,
                                1.0F, 0.01F, 1.0F,
                                0.0F, 0.01F, 1.0F
                        },
                        FaceDirection.POSITIVE_Y,
                        cutoutTexture,
                        false
                ))
        );
        int baseMapColor = SectionVoxelSnapshot.packMapColorAndLight(0x6B4A22, 15, 0);
        int vertexLighting = PackedVoxelLighting.packFlatVertex(baseMapColor, FaceDirection.POSITIVE_Y);
        SectionFace sourceFace = new SectionFace(
                4,
                5,
                6,
                FaceDirection.POSITIVE_Y,
                voxelTypeId,
                0,
                baseMapColor,
                0x8A5A2B,
                SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                0,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN,
                true,
                vertexLighting,
                vertexLighting,
                vertexLighting,
                vertexLighting
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> flatModel,
                (ignoredBlockStateId, ignoredDirection) -> RtTextureCatalog.FaceTexture.missing()
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(sourceFace),
                1,
                1
        ));

        require(mesh.faceCount() == 1, "flat cutout baked model should emit its authored quad");
        require(mesh.faceAlphaCutoutFlags()[0] == 1,
                "leaf-litter style alpha-zero baked quads must remain in masked geometry");
        require(mesh.faceTintFlags()[0] == 1,
                "flat cutout baked quads must still consume their vanilla tint layer");
        require(SectionVoxelSnapshot.mapColorRgb(mesh.faceMapColors()[0]) == 0x8A5A2B,
                "flat cutout baked quads must preserve captured vanilla tint RGB");
        List<SectionTriangleMesh> split = mesh.splitByAlphaCutout();
        require(split.size() == 1 && split.get(0).faceAlphaCutoutFlags()[0] == 1,
                "all-cutout flat foliage should stay masked after BLAS split preparation");
    }

    private static void preservesBakedTranslucentLayerWithoutCutoutClassification() {
        int voxelTypeId = 80;
        RtTextureCatalog.FaceTexture translucentTexture = new RtTextureCatalog.FaceTexture(
                15,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                false,
                -1,
                false,
                true,
                RtTextureCatalog.RENDER_LAYER_TRANSLUCENT
        );
        RtTextureCatalog.ModelQuads model = new RtTextureCatalog.ModelQuads(
                false,
                List.of(new RtTextureCatalog.ModelQuad(
                        new float[]{
                                0.0F, 0.0F, 0.0F,
                                1.0F, 0.0F, 0.0F,
                                1.0F, 1.0F, 0.0F,
                                0.0F, 1.0F, 0.0F
                        },
                        FaceDirection.POSITIVE_Z,
                        translucentTexture,
                        false
                ))
        );
        int mapColor = SectionVoxelSnapshot.packMapColorAndLight(0xffffff, 15, 0);
        int lighting = PackedVoxelLighting.packFlatVertex(mapColor, FaceDirection.POSITIVE_Z);
        SectionFace face = new SectionFace(
                0, 0, 0, FaceDirection.POSITIVE_Z, voxelTypeId, 0, mapColor, 0,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN,
                true, lighting, lighting, lighting, lighting
        );
        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> model,
                (ignoredBlockStateId, ignoredDirection) -> RtTextureCatalog.FaceTexture.missing()
        ).build(new SectionGeometrySnapshot(new SectionKey(0, 0, 0), List.of(face), 1, 1));

        require(mesh.faceRenderLayer(0) == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT,
                "non-fluid translucent model layer must survive RT mesh construction");
        require(!mesh.faceAlphaCutout(0),
                "translucent layer must remain independent from cutout any-hit classification");
        SectionTriangleMesh retained = mesh.splitByAlphaCutout().getFirst();
        require(retained.faceRenderLayer(0) == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT,
                "alpha-cutout partitioning must retain translucent material metadata");
        require(SectionRenderTrace.rt(mesh, 1L).quads().getFirst().layer()
                        == RtTextureCatalog.RENDER_LAYER_TRANSLUCENT,
                "RT trace must expose the retained translucent layer");
    }

    private static void tintsNonEmissiveLiquidParticleFallbacks() {
        RtTextureCatalog.FaceTexture untintedParticleTexture = new RtTextureCatalog.FaceTexture(
                7,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                false,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace waterLikeFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        );
        SectionFace lavaLikeFace = new SectionFace(
                2,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                92,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0xFF6600, 15, 15),
                15,
                liquidFlags
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> untintedParticleTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(waterLikeFace, lavaLikeFace),
                2,
                2
        ));

        require(mesh.faceCount() == 2, "liquid tint test should emit both generated fluid faces");
        require(mesh.faceTextureIds()[0] == 7 && mesh.faceTextureIds()[1] == 7,
                "liquid tinting must preserve the resolved fluid texture id");
        require(mesh.faceTintFlags()[0] == 1,
                "non-emissive liquid particle fallback must be tinted by captured Minecraft material color");
        require(mesh.faceTintFlags()[1] == 0,
                "emissive liquid fallback must keep its authored texture color instead of receiving water-style tint");
    }

    private static void resolvesLiquidFacesThroughFluidTextureResolver() {
        RtTextureCatalog.FaceTexture blockFallbackTexture = new RtTextureCatalog.FaceTexture(
                7,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                false,
                false,
                true
        );
        RtTextureCatalog.FaceTexture fluidTexture = new RtTextureCatalog.FaceTexture(
                41,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace waterFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> blockFallbackTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredFluidAmount, ignoredFlowingSurface, ignoredOverlaySide) -> fluidTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(waterFace),
                1,
                1
        ));

        require(mesh.faceTextureIds()[0] == 41,
                "liquid faces must resolve through FluidRenderer-style fluid texture resolver, not block particle fallback");
        require(mesh.faceTintFlags()[0] == 1,
                "fluid texture resolver tint flag must survive mesh build");
    }

    private static void resolvesFlowingFluidTopFacesAsFlowingMaterials() {
        RtTextureCatalog.FaceTexture stillTexture = new RtTextureCatalog.FaceTexture(
                11,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        RtTextureCatalog.FaceTexture flowingTexture = new RtTextureCatalog.FaceTexture(
                12,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace flowingTopFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        ).withFluidFlow(96, 0);

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> stillTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredFluidAmount, flowingSurface, ignoredOverlaySide) ->
                        flowingSurface ? flowingTexture : stillTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(flowingTopFace),
                1,
                1
        ));

        require(mesh.faceTextureIds()[0] == 12,
                "top fluid faces with vanilla flow vectors must resolve flowing material, not still material");
        float flowX = 96 / (float) Byte.MAX_VALUE;
        float angle = (float) Math.atan2(0.0F, flowX) - ((float) Math.PI / 2.0F);
        float sin = (float) Math.sin(angle) * 0.25F;
        float cos = (float) Math.cos(angle) * 0.25F;
        int vanillaU00 = RtTextureCatalog.packUv16(0.5F - cos - sin, 0.5F - cos + sin);
        int vanillaU01 = RtTextureCatalog.packUv16(0.5F - cos + sin, 0.5F + cos + sin);
        int vanillaU10 = RtTextureCatalog.packUv16(0.5F + cos + sin, 0.5F + cos - sin);
        int vanillaU11 = RtTextureCatalog.packUv16(0.5F + cos - sin, 0.5F - cos - sin);
        require(mesh.faceUv0()[0] == vanillaU01
                        && mesh.faceUv1()[0] == vanillaU10
                        && mesh.faceUv2()[0] == vanillaU11
                        && mesh.faceUv3()[0] == vanillaU00,
                "flowing top fluid UVs must use vanilla flow orientation remapped to RT generated vertex order");
    }

    private static void reordersStillFluidTopUvsToVanillaVertexOrder() {
        RtTextureCatalog.FaceTexture stillTexture = new RtTextureCatalog.FaceTexture(
                11,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace stillTopFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.POSITIVE_Y,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        );

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> stillTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredFluidAmount, ignoredFlowingSurface, ignoredOverlaySide) -> stillTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(stillTopFace),
                1,
                1
        ));

        require(mesh.faceUv0()[0] == RtTextureCatalog.packUv16(0.0F, 1.0F)
                        && mesh.faceUv1()[0] == RtTextureCatalog.packUv16(1.0F, 1.0F)
                        && mesh.faceUv2()[0] == RtTextureCatalog.packUv16(1.0F, 0.0F)
                        && mesh.faceUv3()[0] == RtTextureCatalog.packUv16(0.0F, 0.0F),
                "still fluid top UVs must be remapped from vanilla addFace order to RT generated vertex order");
    }

    private static void usesVanillaFluidSideUvsFromSurfaceHeights() {
        RtTextureCatalog.FaceTexture flowingTexture = new RtTextureCatalog.FaceTexture(
                12,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        int halfHeight = SectionFace.FLUID_HEIGHT_SCALE / 2;
        SectionFace sideFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.NEGATIVE_X,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        ).withFluidHeights(0, 0, halfHeight, SectionFace.FLUID_HEIGHT_SCALE);

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> flowingTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredFluidAmount, ignoredFlowingSurface, ignoredOverlaySide) -> flowingTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(sideFace),
                1,
                1
        ));

        int expectedTopV2 = RtTextureCatalog.packUv16(
                0.0F,
                (1.0F - halfHeight / (float) SectionFace.FLUID_HEIGHT_SCALE) * 0.5F
        );
        require(mesh.faceUv0()[0] == RtTextureCatalog.packUv16(0.5F, 0.5F)
                        && mesh.faceUv1()[0] == RtTextureCatalog.packUv16(0.0F, 0.5F)
                        && mesh.faceUv2()[0] == expectedTopV2
                        && mesh.faceUv3()[0] == RtTextureCatalog.packUv16(0.5F, 0.0F),
                "fluid side UVs must use vanilla half-flowing sprite V coordinates derived from surface heights");
    }

    private static void resolvesFluidOverlaySideFacesAsOverlayMaterials() {
        RtTextureCatalog.FaceTexture flowingTexture = new RtTextureCatalog.FaceTexture(
                12,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        RtTextureCatalog.FaceTexture overlayTexture = new RtTextureCatalog.FaceTexture(
                13,
                RtTextureCatalog.packUv16(0.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 0.0F),
                RtTextureCatalog.packUv16(1.0F, 1.0F),
                RtTextureCatalog.packUv16(0.0F, 1.0F),
                true,
                false,
                true
        );
        int liquidFlags = SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                | SectionVoxelSnapshot.FLAG_LIQUID
                | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN;
        SectionFace overlaySideFace = new SectionFace(
                1,
                1,
                1,
                FaceDirection.NEGATIVE_X,
                91,
                8,
                SectionVoxelSnapshot.packMapColorAndLight(0x3366CC, 15, 0),
                0,
                liquidFlags
        ).withFluidOverlay(true);

        SectionTriangleMesh mesh = new SectionMeshBuilder(
                ignored -> RtTextureCatalog.ModelQuads.generatedFaceFallback(),
                (ignoredBlockStateId, ignoredDirection) -> flowingTexture,
                (ignoredBlockStateId, ignoredDirection, ignoredFluidAmount, ignoredFlowingSurface, overlaySide) ->
                        overlaySide ? overlayTexture : flowingTexture
        ).build(new SectionGeometrySnapshot(
                new SectionKey(0, 0, 0),
                List.of(overlaySideFace),
                1,
                1
        ));

        require(mesh.faceTextureIds()[0] == 13,
                "fluid side faces marked for vanilla overlay must resolve the overlay material");
    }

    private static SectionFace litFace(
            FaceDirection direction,
            int voxelTypeId,
            boolean faceVisible,
            int vertexLighting
    ) {
        return new SectionFace(
                1,
                1,
                1,
                direction,
                voxelTypeId,
                0,
                SectionVoxelSnapshot.packMapColorAndLight(0x2255AA, 0, 0),
                0,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                        | SectionVoxelSnapshot.FLAG_LIGHT_KNOWN
                        | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN,
                faceVisible,
                vertexLighting,
                vertexLighting,
                vertexLighting,
                vertexLighting
        );
    }

    private static float[] testQuadPositions() {
        return new float[]{
                0.0F, 0.0F, 0.0F,
                1.0F, 0.0F, 0.0F,
                1.0F, 1.0F, 0.0F,
                0.0F, 1.0F, 0.0F
        };
    }

    private static void emitsOutwardTriangleWindingForEachFaceDirection() {
        SectionKey key = new SectionKey(0, 0, 0);
        List<SectionFace> faces = new ArrayList<>(FaceDirection.values().length);
        for (FaceDirection direction : FaceDirection.values()) {
            faces.add(new SectionFace(1, 1, 1, direction, 5, 0));
        }

        SectionTriangleMesh mesh = new SectionMeshBuilder().build(new SectionGeometrySnapshot(key, faces, 1, 1));
        short[] positions = mesh.vertexPositions();
        int[] indices = mesh.indices();
        byte[] directions = mesh.faceDirections();

        for (int faceIndex = 0; faceIndex < faces.size(); faceIndex++) {
            int indexBase = faceIndex * 6;
            int[] normal = triangleNormal(positions, indices[indexBase], indices[indexBase + 1], indices[indexBase + 2]);
            FaceDirection direction = FaceDirection.values()[Byte.toUnsignedInt(directions[faceIndex])];
            require(Integer.signum(normal[0]) == direction.stepX()
                            && Integer.signum(normal[1]) == direction.stepY()
                            && Integer.signum(normal[2]) == direction.stepZ(),
                    "mesh winding normal mismatch for " + direction);
        }
    }

    private static int[] triangleNormal(short[] positions, int first, int second, int third) {
        int firstBase = first * 3;
        int secondBase = second * 3;
        int thirdBase = third * 3;

        int ax = positions[secondBase] - positions[firstBase];
        int ay = positions[secondBase + 1] - positions[firstBase + 1];
        int az = positions[secondBase + 2] - positions[firstBase + 2];
        int bx = positions[thirdBase] - positions[firstBase];
        int by = positions[thirdBase + 1] - positions[firstBase + 1];
        int bz = positions[thirdBase + 2] - positions[firstBase + 2];

        return new int[]{
                ay * bz - az * by,
                az * bx - ax * bz,
                ax * by - ay * bx
        };
    }

    private static void appliesGeometryBatchesToMeshCache() {
        SectionKey key = new SectionKey(9, 10, 11);
        SectionGeometrySnapshot geometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(key, 41)));
        SectionMeshCache cache = new SectionMeshCache();
        SectionMeshCache.ApplyResult result = cache.apply(Map.of(key, geometry), Set.of(), false);

        require(result.builtInBatch() == 1, "mesh cache should build one section");
        require(result.trianglesInBatch() == 3072, "filled section should produce 3072 triangles");
        require(cache.snapshot(key).triangleCount() == 3072, "cached mesh triangle count mismatch");
        require(result.builtMeshes().get(key).triangleCount() == 3072, "mesh apply result should expose built mesh");

        SectionMeshCache.ApplyResult fullResync = cache.apply(Map.of(), Set.of(), true);
        require(fullResync.builtMeshes().isEmpty(), "full resync without geometry should not expose built meshes");
        require(cache.summary().cachedSections() == 0, "full resync should clear mesh cache");
        require(cache.summary().cachedEstimatedBytes() == 0L, "full resync should clear mesh byte estimate");
    }

    private static void releasesTransferredCpuMeshWithoutForgettingRenderableOwnership() {
        SectionKey key = new SectionKey(44, 0, 44);
        SectionMeshCache cache = new SectionMeshCache();
        cache.applyPrepared(Map.of(key, singleFaceMesh(key, 73)), Set.of(), false);

        require(cache.releaseTransferredToRt(Set.of(key)) == 1,
                "an active exact BLAS handoff should release one CPU staging mesh");
        require(cache.summary().cachedRenderableSections() == 0,
                "CPU staging release must decrement the exact cached renderable count");
        require(!cache.snapshotCachedSectionKeys().contains(key),
                "released CPU staging must not remain retained by the mesh cache");
        require(cache.snapshotKnownRenderableSections().sectionKeys().contains(key),
                "native-owned terrain must remain renderable after CPU staging release");
        require(cache.snapshotRenderableBackfill(Set.of(), 8, Long.MAX_VALUE).isEmpty(),
                "released staging must not be resubmitted while native ownership is still authoritative");
    }

    private static void tracksMeshCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SectionKey key = new SectionKey(6, 7, 8);
        SectionGeometrySnapshot geometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(key, 55)));
        SectionMeshCache cache = new SectionMeshCache(new SectionMeshBuilder(), budget);

        SectionMeshCache.ApplyResult result = cache.apply(Map.of(key, geometry), Set.of(), false);
        require(result.cachedEstimatedBytes() > 0L, "mesh cache should track cached bytes");
        require(result.overBudget(), "tiny mesh budget should be exceeded");

        SectionMeshCache.ApplyResult removal = cache.apply(Map.of(), Set.of(key), false);
        require(removal.builtMeshes().isEmpty(), "removal-only mesh batch should not expose built meshes");
        require(removal.cachedEstimatedBytes() == 0L, "mesh removal should subtract cached bytes");
        require(!removal.overBudget(), "empty mesh cache should not be over budget");
    }

    private static void evictsSupersededRenderableMeshStagingWhenBudgetIsExceeded() {
        SectionKey first = new SectionKey(13, 0, 14);
        SectionKey second = new SectionKey(13, 1, 14);
        SectionGeometrySnapshot firstGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(first, 31)));
        SectionTriangleMesh firstMesh = new SectionMeshBuilder().build(firstGeometry);
        SceneCacheBudget budget = new SceneCacheBudget(
                1L,
                1L,
                firstMesh.estimatedBytes()
        );
        SectionMeshCache cache = new SectionMeshCache(new SectionMeshBuilder(), budget);

        cache.applyPrepared(Map.of(first, firstMesh), Set.of(), false);
        SectionGeometrySnapshot secondGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 32)));
        SectionTriangleMesh secondMesh = new SectionMeshBuilder().build(secondGeometry);
        SectionMeshCache.ApplyResult secondResult = cache.applyPrepared(
                Map.of(second, secondMesh),
                Set.of(),
                false
        );

        require(cache.snapshot(first) == null,
                "superseded renderable CPU staging must be evicted when the mesh budget is exceeded");
        require(cache.snapshot(second) != null, "new mesh staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 1, "mesh budget must evict the oldest unprotected staging payload");
        require(secondResult.cachedSections() == 1, "mesh cache must retain only the current protected staging mesh");
        require(!secondResult.overBudget(), "evicting old staging must bring cached mesh bytes back within budget");
        require(secondResult.knownRenderableSections() == 2,
                "CPU staging eviction must not retire renderable topology ownership");
        require(secondResult.builtMeshes().containsKey(second), "mesh apply result must still expose this frame's RT payload");
    }

    private static void tracksKnownRenderableMeshSectionsAcrossBudgetPressure() {
        SectionKey first = new SectionKey(14, 0, 15);
        SectionKey second = new SectionKey(14, 1, 15);
        SectionTriangleMesh firstMesh = new SectionMeshBuilder().build(
                new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(first, 61)))
        );
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, firstMesh.estimatedBytes());
        SectionMeshCache cache = new SectionMeshCache(new SectionMeshBuilder(), budget);

        cache.applyPrepared(Map.of(first, firstMesh), Set.of(), false);
        SectionTriangleMesh secondMesh = new SectionMeshBuilder().build(
                new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 62)))
        );
        cache.applyPrepared(Map.of(second, secondMesh), Set.of(), false);

        SectionMeshCache.Summary afterBudgetPressure = cache.summary();
        require(afterBudgetPressure.cachedSections() == 1,
                "the byte budget must evict old renderable CPU staging instead of retaining it indefinitely");
        require(afterBudgetPressure.cachedRenderableSections() == 1,
                "cached renderable sections should describe only retained heavyweight staging");
        require(afterBudgetPressure.knownRenderableSections() == 2,
                "known renderable sections must preserve topology independently from retained staging");

        cache.applyPrepared(Map.of(), Set.of(first), false);
        require(cache.summary().cachedRenderableSections() == 1,
                "explicit removal must decrement the exact cached renderable count");
        require(cache.summary().knownRenderableSections() == 1, "explicit removal must clear known renderable coverage");

        cache.applyPrepared(Map.of(), Set.of(), true);
        require(cache.summary().cachedRenderableSections() == 0,
                "full resync must clear the exact cached renderable count");
        require(cache.summary().knownRenderableSections() == 0, "full resync must clear known renderable coverage");
    }

    private static void tracksResolvedEmptyTopologyAcrossStagingRelease() {
        SectionKey renderable = new SectionKey(14, 2, 15);
        SectionKey empty = new SectionKey(14, 3, 15);
        SectionMeshCache cache = new SectionMeshCache();
        SectionMeshCache.RenderableSectionsSnapshot initial = cache.snapshotKnownRenderableSections();

        cache.applyPrepared(
                Map.of(renderable, singleFaceMesh(renderable, 63)),
                Set.of(),
                false
        );
        cache.applyPrepared(
                Map.of(empty, emptyMesh(empty)),
                Set.of(),
                false
        );
        SectionMeshCache.RenderableSectionsSnapshot built = cache.snapshotKnownRenderableSections();
        require(initial.revision() == 0L && built.revision() == cache.knownTopologyRevision(),
                "multiple producer batches must coalesce into the next consumed topology publication");
        require(cache.snapshotKnownRenderableSections() == built,
                "unchanged topology reads must reuse the immutable publication");
        require(built.sectionKeys().equals(Set.of(renderable)),
                "zero-triangle topology must not become renderable coverage");
        require(built.resolvedSectionKeys().equals(Set.of(renderable, empty)),
                "both renderable and empty mesh results must publish resolved topology");

        cache.releaseTransferredToRt(Set.of(renderable, empty));
        require(cache.snapshotKnownRenderableSections().resolvedSectionKeys().equals(Set.of(renderable, empty)),
                "CPU staging release must not forget completed topology");

        cache.applyPrepared(Map.of(), Set.of(empty), false);
        require(cache.snapshotKnownRenderableSections().resolvedSectionKeys().equals(Set.of(renderable)),
                "explicit removal must retire resolved empty topology");
        cache.applyPrepared(Map.of(), Set.of(), true);
        require(cache.snapshotKnownRenderableSections().resolvedSectionKeys().isEmpty(),
                "full resync must clear resolved topology");
    }

    private static void distinguishesTopologyLedgerFromRecoverableOutputOwnership() {
        SectionKey cachedRenderable = new SectionKey(31, 1, 32);
        SectionKey transferredRenderable = new SectionKey(31, 2, 32);
        SectionKey resolvedEmpty = new SectionKey(31, 3, 32);
        SectionKey unresolved = new SectionKey(31, 4, 32);
        SectionMeshCache cache = new SectionMeshCache();
        cache.applyPrepared(
                Map.of(
                        cachedRenderable, singleFaceMesh(cachedRenderable, 81),
                        transferredRenderable, singleFaceMesh(transferredRenderable, 82),
                        resolvedEmpty, emptyMesh(resolvedEmpty)
                ),
                Set.of(),
                false
        );
        cache.releaseTransferredToRt(Set.of(transferredRenderable, resolvedEmpty));

        Set<SectionKey> requested = Set.of(
                cachedRenderable,
                transferredRenderable,
                resolvedEmpty,
                unresolved
        );
        require(
                cache.sectionsRequiringSourceRecovery(requested, key -> false)
                        .equals(Set.of(transferredRenderable, unresolved)),
                "a renderable topology ledger without CPU/native payload must request source recovery"
        );
        require(
                cache.sectionsRequiringSourceRecovery(requested, transferredRenderable::equals)
                        .equals(Set.of(unresolved)),
                "native ownership must satisfy transferred renderable output without reviving CPU staging"
        );

        SectionMeshCache exactTransfer = new SectionMeshCache();
        exactTransfer.applyPrepared(
                Map.of(cachedRenderable, singleFaceMesh(cachedRenderable, 83)),
                Set.of(),
                false
        );
        require(exactTransfer.releaseTransferredToRt(key -> false) == 0
                        && exactTransfer.snapshot(cachedRenderable) != null,
                "compact source-only ownership must not release exact CPU staging");
        require(exactTransfer.releaseTransferredToRt(cachedRenderable::equals) == 1
                        && exactTransfer.snapshot(cachedRenderable) == null,
                "exact queued/recording/GPU/active ownership must release transferred staging");
    }

    private static void snapshotsRenderableMeshBackfillFromRetainedCpuStaging() {
        SectionKey first = new SectionKey(15, 0, 16);
        SectionKey empty = new SectionKey(15, 1, 16);
        SectionKey second = new SectionKey(15, 2, 16);
        SectionTriangleMesh firstMesh = singleFaceMesh(first, 71);
        SectionTriangleMesh emptyMesh = emptyMesh(empty);
        SectionTriangleMesh secondMesh = singleFaceMesh(second, 72);
        Map<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        meshes.put(first, firstMesh);
        meshes.put(empty, emptyMesh);
        meshes.put(second, secondMesh);

        SectionMeshCache cache = new SectionMeshCache();
        cache.applyPrepared(meshes, Set.of(), false);

        PackedSectionMembership eligiblePublication = PackedSectionMembership.canonicalDistinct(
                List.of(first, second)
        );
        require(SectionMeshCache.immutableBackfillMembership(eligiblePublication) == eligiblePublication,
                "backfill must retain a generation-owned packed membership identity");
        require(SectionMeshCache.immutableBackfillMembership(Set.of(second)) != eligiblePublication,
                "changed backfill membership must publish a different immutable identity");
        try {
            SectionMeshCache.immutableBackfillMembership(List.of(first, first));
            throw new AssertionError("external backfill collections must reject duplicate coordinates");
        } catch (IllegalArgumentException expected) {
            // Expected: compatibility collections retain full membership validation.
        }

        SectionMeshCache.BackfillBatch excludingFirst = cache.snapshotRenderableBackfill(
                Set.of(first),
                8,
                Long.MAX_VALUE
        );
        require(excludingFirst.meshes().size() == 1, "RT mesh backfill should skip excluded and empty sections");
        require(excludingFirst.meshes().containsKey(second), "RT mesh backfill should include retained renderable CPU mesh");
        require(!excludingFirst.meshes().containsKey(first), "RT mesh backfill must not resend excluded mesh");
        require(!excludingFirst.meshes().containsKey(empty), "RT mesh backfill must not submit air-only mesh");
        require(excludingFirst.trianglesInBatch() == secondMesh.triangleCount(), "backfill triangle count mismatch");
        require(excludingFirst.estimatedBytesInBatch() == secondMesh.estimatedBytes(), "backfill byte count mismatch");
        require(excludingFirst.cacheSummary().cachedRenderableSections() == 2,
                "backfill summary should describe current renderable CPU staging");

        SectionMeshCache.BackfillBatch oneSection = cache.snapshotRenderableBackfill(
                Set.of(),
                1,
                Long.MAX_VALUE
        );
        require(oneSection.meshes().size() == 1, "RT mesh backfill should respect section count budget");

        SectionMeshCache.BackfillBatch oversized = cache.snapshotRenderableBackfill(
                Set.of(),
                8,
                1L
        );
        require(oversized.meshes().size() == 1, "RT mesh backfill must not stall on a single oversized section");
        require(oversized.estimatedBytesInBatch() > 1L, "oversized backfill should report real mesh bytes");
    }

    private static void appliesSectionRemovalsAcrossCaches() {
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache materialCache = new SectionMaterialCache();
        SectionGeometryCache geometryCache = new SectionGeometryCache();
        SectionMeshCache meshCache = new SectionMeshCache();
        ChunkKey chunkKey = new ChunkKey(3, 5);
        SectionKey sectionKey = new SectionKey(3, 4, 5);

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 4, List.of(filledSection(sectionKey, 77))));
        SceneUpdateBatch loadBatch = database.drainPendingUpdates();
        SectionMaterialCache.ApplyResult materialLoad = materialCache.apply(loadBatch);
        SectionGeometryCache.ApplyResult geometryLoad = geometryCache.apply(
                materialLoad.encodedSections(),
                loadBatch.removedSections(),
                loadBatch.fullResyncRequested()
        );
        meshCache.apply(geometryLoad.geometrySections(), loadBatch.removedSections(), loadBatch.fullResyncRequested());
        require(materialCache.snapshot(sectionKey) != null, "material cache should contain loaded section");
        require(geometryCache.snapshot(sectionKey) != null, "geometry cache should contain loaded section");
        require(meshCache.snapshot(sectionKey) != null, "mesh cache should contain loaded section");

        database.unloadChunk(chunkKey.x(), chunkKey.z());
        SceneUpdateBatch unloadBatch = database.drainPendingUpdates();
        SectionMaterialCache.ApplyResult materialUnload = materialCache.apply(unloadBatch);
        SectionGeometryCache.ApplyResult geometryUnload = geometryCache.apply(
                materialUnload.encodedSections(),
                unloadBatch.removedSections(),
                unloadBatch.fullResyncRequested()
        );
        SectionMeshCache.ApplyResult meshUnload = meshCache.apply(
                geometryUnload.geometrySections(),
                unloadBatch.removedSections(),
                unloadBatch.fullResyncRequested()
        );

        require(materialUnload.removedInBatch() == 1, "material cache should remove unloaded section");
        require(geometryUnload.removedInBatch() == 1, "geometry cache should remove unloaded section");
        require(meshUnload.removedInBatch() == 1, "mesh cache should remove unloaded section");
        require(materialUnload.cachedEstimatedBytes() == 0L, "material unload should clear cached bytes");
        require(geometryUnload.cachedEstimatedBytes() == 0L, "geometry unload should clear cached bytes");
        require(meshUnload.cachedEstimatedBytes() == 0L, "mesh unload should clear cached bytes");
        require(materialCache.snapshot(sectionKey) == null, "material cache should not retain unloaded section");
        require(geometryCache.snapshot(sectionKey) == null, "geometry cache should not retain unloaded section");
        require(meshCache.snapshot(sectionKey) == null, "mesh cache should not retain unloaded section");
    }

    private static void ignoresSupersededQueuedTasksForCpuBuildPressure() {
        require(
                AsyncSectionBuildPipeline.currentTaskPressure(3, 40, 0) == 3,
                "stale queued section builds must not consume new CPU submission headroom"
        );
        require(
                AsyncSectionBuildPipeline.currentTaskPressure(0, 40, 4) == 4,
                "actively executing stale work should still be visible as worker pressure"
        );
        require(
                AsyncSectionBuildPipeline.currentTaskPressure(7, 2, 4) == 7,
                "latest per-section work should remain the dominant pressure signal"
        );
    }

    private static void retainsOnlyLatestCompletedCpuBuildPerSection() {
        SectionKey key = new SectionKey(4, 5, 6);
        try (AsyncSectionBuildPipeline pipeline = new AsyncSectionBuildPipeline(1)) {
            pipeline.submit(new SectionVoxelSnapshot(
                    key,
                    new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                    new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                    true,
                    false
            ), 1L);
            awaitCompletedCpuBuilds(pipeline, 1);

            pipeline.submit(new SectionVoxelSnapshot(
                    key,
                    new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                    new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                    true,
                    false
            ), 2L);
            awaitCompletedCpuBuilds(pipeline, 1);

            List<AsyncSectionBuildPipeline.CompletedSectionBuild> completed = pipeline.drainCompleted(8);
            require(completed.size() == 1,
                    "completed CPU mailbox must retain one immutable result per section");
            require(completed.getFirst().generation() == 2L,
                    "a newer Minecraft dirty generation must evict an undrained older completion");
        }
    }

    private static void awaitCompletedCpuBuilds(AsyncSectionBuildPipeline pipeline, int expected) {
        long deadlineNanos = System.nanoTime() + 2_000_000_000L;
        while (pipeline.completedSectionBuildsWaiting() < expected && System.nanoTime() < deadlineNanos) {
            Thread.onSpinWait();
        }
        require(pipeline.completedSectionBuildsWaiting() >= expected,
                "async CPU section build did not complete before the test deadline");
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key, int voxelTypeId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(ids, voxelTypeId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static byte[] fullShadeBrightnesses() {
        byte[] values = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(values, (byte) 255);
        return values;
    }

    private static SectionVoxelSnapshot singleVoxelSection(
            SectionKey key,
            int x,
            int y,
            int z,
            int voxelTypeId
    ) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(x, y, z)] = voxelTypeId;
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static SectionVoxelSnapshot singleLiquidVoxelSection(
            SectionKey key,
            int x,
            int y,
            int z,
            int voxelTypeId,
            int mediumAmount
    ) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
        ids[index] = voxelTypeId;
        fluids[index] = (byte) mediumAmount;
        flags[index] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;
        return new SectionVoxelSnapshot(key, ids, fluids, mapColors, lightEmissions, flags, false, true);
    }

    private static SectionVoxelSnapshot singleLiquidVoxelSection(
            SectionKey key,
            int x,
            int y,
            int z,
            int fluidBlockStateId,
            int mediumTypeId,
            int mediumAmount
    ) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidTypes = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] fluidMapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] shadeBrightnesses = fullShadeBrightnesses();
        int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
        ids[index] = fluidBlockStateId;
        fluidIds[index] = fluidBlockStateId;
        fluidTypes[index] = mediumTypeId;
        fluids[index] = (byte) mediumAmount;
        flags[index] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN;
        return new SectionVoxelSnapshot(
                key,
                ids,
                fluidIds,
                fluidTypes,
                fluids,
                mapColors,
                fluidMapColors,
                lightEmissions,
                flags,
                shadeBrightnesses,
                false,
                true
        );
    }

    private static SectionBoundarySnapshot boundaryWithGeometrySample(
            int x,
            int y,
            int z,
            int voxelTypeId,
            int materialFlags
    ) {
        int geometrySamples = SectionBoundarySnapshot.geometrySampleCount();
        int lightSamples = SectionBoundarySnapshot.lightSampleCount();
        int[] voxelTypeIds = new int[geometrySamples];
        int[] fluidBlockStateIds = new int[geometrySamples];
        int[] mediumTypeIds = new int[geometrySamples];
        byte[] mediumAmounts = new byte[geometrySamples];
        byte[] geometryMaterialFlags = new byte[geometrySamples];
        Arrays.fill(
                geometryMaterialFlags,
                (byte) (SectionVoxelSnapshot.FLAG_AIR
                        | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                        | SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT)
        );
        int geometryIndex = SectionBoundarySnapshot.geometrySampleIndex(x, y, z);
        voxelTypeIds[geometryIndex] = voxelTypeId;
        geometryMaterialFlags[geometryIndex] = (byte) materialFlags;

        int[] packedMapColors = new int[lightSamples];
        byte[] lightEmissions = new byte[lightSamples];
        byte[] lightMaterialFlags = new byte[lightSamples];
        byte[] shadeBrightnesses = new byte[lightSamples];
        Arrays.fill(
                lightMaterialFlags,
                (byte) (SectionVoxelSnapshot.FLAG_AIR
                        | SectionVoxelSnapshot.FLAG_OCCLUSION_KNOWN
                        | SectionVoxelSnapshot.FLAG_AO_TRANSLUCENT)
        );
        Arrays.fill(shadeBrightnesses, (byte) 255);
        int lightIndex = SectionBoundarySnapshot.lightSampleIndex(x, y, z);
        lightMaterialFlags[lightIndex] = (byte) materialFlags;
        return new SectionBoundarySnapshot(
                voxelTypeIds,
                fluidBlockStateIds,
                mediumTypeIds,
                mediumAmounts,
                geometryMaterialFlags,
                packedMapColors,
                lightEmissions,
                lightMaterialFlags,
                shadeBrightnesses
        );
    }

    private static SectionTriangleMesh singleFaceMesh(SectionKey key, int voxelTypeId) {
        return new SectionTriangleMesh(
                key,
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{voxelTypeId},
                new byte[]{0},
                new byte[]{0}
        );
    }

    private static SectionTriangleMesh emptyMesh(SectionKey key) {
        return new SectionTriangleMesh(
                key,
                new short[0],
                new int[0],
                new int[0],
                new byte[0],
                new byte[0]
        );
    }

    private static SceneUpdateBatch singleSectionBatch(SectionKey key, SectionVoxelSnapshot snapshot) {
        return new SceneUpdateBatch(
                Set.of(key),
                Set.of(key.chunkKey()),
                Set.of(),
                Set.of(),
                Map.of(key, snapshot),
                false,
                1L,
                0L,
                0L,
                1L,
                0L,
                0L,
                0L
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectFailure(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected source cache ownership contract failure");
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
