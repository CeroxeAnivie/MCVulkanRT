package top.ceroxe.mcvulkanrt.renderer.scene;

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
        unloadsChunkSnapshotsWithRemovalBatch();
        replacesChunkSnapshotAndRemovesStaleSections();
        omittedChunkSnapshotSectionsRemoveStaleSections();
        replacesSingleBlockMutationSectionSnapshot();
        removesSingleBlockMutationSectionSnapshotWhenItTurnsEmpty();
        protectsSectionVoxelSnapshotImmutability();
        protectsSectionSnapshotAccessorImmutability();
        encodesSectionSnapshotsAsPaletteRle();
        protectsEncodedSnapshotAccessorImmutability();
        reportsMaterialFactsForEncodedSections();
        appliesSceneBatchesToMaterialCache();
        tracksMaterialCacheBudgetPressure();
        evictsOldMaterialStagingWhenBudgetIsExceeded();
        buildsConservativeSectionGeometry();
        cullsFacesAcrossSectionBoundaries();
        cullsInternalSameLiquidFacesDuringMeshing();
        cullsSameLiquidFacesAcrossSectionBoundaries();
        separatesWaterloggedBlockFacesFromFluidFaces();
        marksNeighborSectionsDirtyWhenBoundaryDependenciesChange();
        buildsSnapshotGeometryEquivalentToEncodedGeometry();
        preservesRendererMaterialFactsThroughMeshing();
        usesExteriorPackedLightForVisibleFaces();
        usesAdjacentExteriorPackedLightWhenDirectExteriorLightIsStale();
        skipsInvisibleNonFluidBlocksDuringMeshing();
        appliesEncodedSectionsToGeometryCache();
        tracksGeometryCacheBudgetPressure();
        evictsOldGeometryStagingWhenBudgetIsExceeded();
        buildsTriangleMeshFromSectionGeometry();
        keepsBakedModelLightingDirectionsWhenCubeFacesAreCulled();
        emitsBakedModelQuadsWithPerDirectionLightingAndVanillaCull();
        emitsOutwardTriangleWindingForEachFaceDirection();
        appliesGeometryBatchesToMeshCache();
        tracksMeshCacheBudgetPressure();
        retainsRenderableMeshStagingWhenBudgetIsExceeded();
        tracksKnownRenderableMeshSectionsAcrossBudgetPressure();
        snapshotsRenderableMeshBackfillFromRetainedCpuStaging();
        appliesSectionRemovalsAcrossCaches();
        ignoresSupersededQueuedTasksForCpuBuildPressure();
        System.out.println("SceneDatabaseSelfTest passed");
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
        database.replaceChunkSnapshot(new ChunkSnapshot(new ChunkKey(8, 9), -4, java.util.List.of(section)));

        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.dirtySections().contains(sectionKey), "chunk snapshot should dirty its section");
        require(batch.dirtyChunks().contains(new ChunkKey(8, 9)), "chunk snapshot should dirty its chunk");
        require(batch.sectionSnapshots().get(sectionKey).blockStateIdAt(15, 15, 15) == 42,
                "chunk snapshot block state id missing from batch");
        require(batch.totalChunkSnapshotReplacements() == 1L, "chunk snapshot total mismatch");
    }

    private static void unloadsChunkSnapshotsWithRemovalBatch() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(8, 9);
        SectionKey bottom = new SectionKey(8, -4, 9);
        SectionKey top = new SectionKey(8, -3, 9);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, -4,
                java.util.List.of(filledSection(bottom, 42), filledSection(top, 43))));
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
                java.util.List.of(filledSection(stale, 11), filledSection(retained, 12))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 1, java.util.List.of(filledSection(retained, 13))));
        SceneUpdateBatch batch = database.drainPendingUpdates();
        require(batch.removedSections().contains(stale), "replacement should emit stale section removal");
        require(!batch.removedSections().contains(retained), "replacement must not remove incoming section");
        require(batch.sectionSnapshots().get(retained).blockStateIdAt(0, 0, 0) == 13,
                "replacement should keep latest incoming section snapshot");
        require(batch.totalSectionSnapshotRemovals() == 1L, "stale replacement removal total mismatch");
    }

    private static void omittedChunkSnapshotSectionsRemoveStaleSections() {
        SceneDatabase database = new SceneDatabase();
        ChunkKey chunkKey = new ChunkKey(15, 16);
        SectionKey oldSolid = new SectionKey(15, 0, 16);
        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, java.util.List.of(filledSection(oldSolid, 91))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, java.util.List.of()));
        SceneUpdateBatch batch = database.drainPendingUpdates();

        require(batch.removedSections().contains(oldSolid),
                "omitted section in replacement snapshot should remove stale cached section");
        require(batch.sectionSnapshotCount() == 0,
                "empty replacement snapshot should not emit a synthetic air section");
        require(batch.totalSectionSnapshotRemovals() == 1L,
                "omitted replacement removal total mismatch");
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
        require(batch.sectionSnapshots().get(key).blockStateIdAt(0, 0, 0) == 71,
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
        require(snapshot.blockStateIdAt(0, 0, 0) == 7, "section snapshot must copy input block state ids");
    }

    private static void protectsSectionSnapshotAccessorImmutability() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[0] = 13;
        SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(key, ids, fluids, false, false);

        int[] exported = snapshot.blockStateIds();
        exported[0] = 21;
        require(snapshot.blockStateIdAt(0, 0, 0) == 13, "section snapshot accessor must not expose internal array");
    }

    private static void encodesSectionSnapshotsAsPaletteRle() {
        SectionKey key = new SectionKey(2, 3, 4);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, 11);
        java.util.Arrays.fill(ids, SectionVoxelSnapshot.BLOCKS_PER_SECTION / 2,
                SectionVoxelSnapshot.BLOCKS_PER_SECTION, 12);
        fluids[SectionVoxelSnapshot.localBlockIndex(15, 15, 15)] = 8;

        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(new SectionVoxelSnapshot(key, ids, fluids, false, true));
        require(encoded.paletteSize() == 3, "palette should distinguish block/fluid material combinations");
        require(encoded.runCount() == 3, "RLE should preserve linear material runs");
        require(encoded.blockStateIdAt(0, 0, 0) == 11, "encoded first block mismatch");
        require(encoded.blockStateIdAt(0, 8, 0) == 12, "encoded second half block mismatch");
        require(encoded.fluidAmountAt(15, 15, 15) == 8, "encoded fluid amount mismatch");
    }

    private static void protectsEncodedSnapshotAccessorImmutability() {
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(new SectionKey(0, 0, 0), 31));
        int[] palette = encoded.blockStatePalette();
        int[] runs = encoded.runLengths();
        palette[0] = 99;
        runs[0] = 1;

        require(encoded.blockStateIdAt(0, 0, 0) == 31, "encoded palette accessor must not expose internal array");
        require(encoded.runLengths()[0] == SectionVoxelSnapshot.BLOCKS_PER_SECTION,
                "encoded run accessor must not expose internal array");
    }

    private static void reportsMaterialFactsForEncodedSections() {
        SectionKey key = new SectionKey(0, 0, 0);
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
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
        database.replaceChunkSnapshot(new ChunkSnapshot(new ChunkKey(3, 5), 4, java.util.List.of(filledSection(key, 77))));

        SceneUpdateBatch batch = database.drainPendingUpdates();
        SectionMaterialCache.ApplyResult result = cache.apply(batch);
        require(result.encodedInBatch() == 1, "material cache should encode one section");
        require(result.cachedSections() == 1, "material cache should contain one section");
        require(cache.snapshot(key).blockStateIdAt(15, 15, 15) == 77, "cached encoded section mismatch");

        database.requestFullResync();
        cache.apply(database.drainPendingUpdates());
        require(cache.summary().cachedSections() == 0, "full resync batch should clear material cache");
    }

    private static void tracksMaterialCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SceneDatabase database = new SceneDatabase();
        SectionMaterialCache cache = new SectionMaterialCache(budget);
        ChunkKey chunkKey = new ChunkKey(7, 8);
        SectionKey key = new SectionKey(7, 0, 8);

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, java.util.List.of(filledSection(key, 11))));
        SectionMaterialCache.ApplyResult first = cache.apply(database.drainPendingUpdates());
        require(first.cachedEstimatedBytes() > 0L, "material cache should track cached bytes");
        require(first.overBudget(), "tiny material budget should be exceeded");

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 0, java.util.List.of(filledSection(key, 12))));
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

        cache.applyPrepared(singleSectionBatch(first, filledSection(first, 11)), java.util.Map.of(first, firstEncoded));
        SectionEncodedSnapshot secondEncoded = SectionEncodedSnapshot.encode(filledSection(second, 12));
        SectionMaterialCache.ApplyResult secondResult = cache.applyPrepared(
                singleSectionBatch(second, filledSection(second, 12)),
                java.util.Map.of(second, secondEncoded)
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
                java.util.Map.of(FaceDirection.POSITIVE_X, right)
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
        flags[first] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
        flags[second] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;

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
                java.util.Map.of(FaceDirection.POSITIVE_X, right)
        );

        require(isolated.faceCount() == 6, "isolated boundary liquid voxel should expose all six faces");
        require(withNeighbor.faceCount() == 5,
                "same-liquid neighbor section should hide the shared liquid boundary face");
        require(withNeighbor.faces().stream().noneMatch(face -> face.direction() == FaceDirection.POSITIVE_X),
                "positive-X same-liquid boundary face should be removed");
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
                | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;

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

        require(geometry.faces().stream().anyMatch(face -> face.blockStateId() == plantBlockStateId),
                "waterlogged plant block model faces should still be emitted");
        require(geometry.faces().stream().noneMatch(face ->
                        face.blockStateId() == plantBlockStateId
                                && (face.fluidAmount() > 0
                                || (face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0)),
                "waterlogged plant block faces must not inherit fluid material state");
        require(geometry.faces().stream().anyMatch(face ->
                        face.blockStateId() == waterBlockStateId
                                && face.fluidAmount() == 8
                                && face.direction() == FaceDirection.POSITIVE_Y
                                && (face.materialFlags() & SectionVoxelSnapshot.FLAG_LIQUID) != 0),
                "waterlogged plant voxels must still emit an independent fluid top face");

        SectionTriangleMesh mesh = new SectionMeshBuilder().build(geometry);
        int[] meshBlockIds = mesh.faceBlockStateIds();
        byte[] meshFluidAmounts = mesh.faceFluidAmounts();
        byte[] meshMaterialFlags = mesh.faceMaterialFlags();
        boolean sawPlantMeshFace = false;
        boolean sawFluidMeshFace = false;
        for (int face = 0; face < mesh.faceCount(); face++) {
            int fluidAmount = Byte.toUnsignedInt(meshFluidAmounts[face]);
            int materialFlags = Byte.toUnsignedInt(meshMaterialFlags[face]);
            if (meshBlockIds[face] == plantBlockStateId) {
                sawPlantMeshFace = true;
                require(fluidAmount == 0, "plant mesh face must not carry fluid amount");
                require((materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) == 0,
                        "plant mesh face must not carry liquid flag");
            }
            if (meshBlockIds[face] == waterBlockStateId && fluidAmount == 8) {
                sawFluidMeshFace = true;
                require((materialFlags & SectionVoxelSnapshot.FLAG_LIQUID) != 0,
                        "fluid mesh face must carry liquid flag");
            }
        }
        require(sawPlantMeshFace, "waterlogged plant mesh faces should survive mesh build");
        require(sawFluidMeshFace, "waterlogged fluid mesh faces should survive mesh build");
    }

    private static void marksNeighborSectionsDirtyWhenBoundaryDependenciesChange() {
        SceneDatabase database = new SceneDatabase();
        SectionKey left = new SectionKey(30, 0, 31);
        SectionKey right = new SectionKey(31, 0, 31);

        database.replaceChunkSnapshot(new ChunkSnapshot(left.chunkKey(), 0, java.util.List.of(filledSection(left, 11))));
        database.drainPendingUpdates();

        database.replaceChunkSnapshot(new ChunkSnapshot(right.chunkKey(), 0, java.util.List.of(filledSection(right, 12))));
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
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        flags[exteriorLightIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;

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
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        flags[staleExteriorIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;
        flags[adjacentExteriorIndex] = SectionVoxelSnapshot.FLAG_AIR
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN;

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
        SectionGeometryCache.ApplyResult result = cache.apply(java.util.Map.of(key, encoded), java.util.Set.of(), false);

        require(result.builtInBatch() == 1, "geometry cache should build one section");
        require(result.facesInBatch() == 1536, "filled 16x16x16 section should expose only outer cube faces");
        require(cache.snapshot(key).faceCount() == 1536, "cached geometry face count mismatch");

        cache.apply(java.util.Map.of(), java.util.Set.of(), true);
        require(cache.summary().cachedSections() == 0, "full resync should clear geometry cache");
        require(cache.summary().cachedEstimatedBytes() == 0L, "full resync should clear geometry byte estimate");
    }

    private static void tracksGeometryCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SectionKey key = new SectionKey(4, 5, 6);
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(key, 33));
        SectionGeometryCache cache = new SectionGeometryCache(new SectionMesher(), budget);

        SectionGeometryCache.ApplyResult result = cache.apply(java.util.Map.of(key, encoded), java.util.Set.of(), false);
        require(result.cachedEstimatedBytes() > 0L, "geometry cache should track cached bytes");
        require(result.overBudget(), "tiny geometry budget should be exceeded");

        SectionGeometryCache.ApplyResult removal = cache.apply(java.util.Map.of(), java.util.Set.of(key), false);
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

        cache.applyPrepared(java.util.Map.of(first, firstGeometry), java.util.Set.of(), false);
        SectionGeometrySnapshot secondGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 22)));
        SectionGeometryCache.ApplyResult secondResult = cache.applyPrepared(
                java.util.Map.of(second, secondGeometry),
                java.util.Set.of(),
                false
        );

        require(cache.snapshot(first) == null, "old geometry staging should be evicted under budget pressure");
        require(cache.snapshot(second) != null, "new geometry staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 1, "geometry eviction count mismatch");
        require(secondResult.cachedSections() == 1, "geometry cache should stay bounded after eviction");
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
                | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN
                | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;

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
                blockStateId -> false
        ).build(snapshot, 2, 7);
        require(cubeGeometry.faceCount() == 0,
                "fully occluded generated cube should not emit visible faces");

        SectionGeometrySnapshot bakedGeometry = new SectionMesher(
                VoxelMaterialClassifier.DEFAULT_CONSERVATIVE,
                blockStateId -> blockStateId == 77
        ).build(snapshot, 2, 7);
        long bakedSourceFaces = bakedGeometry.faces().stream()
                .filter(face -> face.blockStateId() == 77)
                .count();
        long visibleBakedFaces = bakedGeometry.faces().stream()
                .filter(face -> face.blockStateId() == 77)
                .filter(SectionFace::faceVisible)
                .count();
        require(bakedSourceFaces == FaceDirection.values().length,
                "baked model blocks must keep all six lighting directions even when cube faces are culled");
        require(visibleBakedFaces == 0,
                "culled baked model direction sources must not masquerade as vanilla-visible faces");
    }

    private static void emitsBakedModelQuadsWithPerDirectionLightingAndVanillaCull() {
        int blockStateId = 77;
        RtTextureCatalog.FaceTexture texture = RtTextureCatalog.FaceTexture.missing();
        RtTextureCatalog.ModelQuads model = new RtTextureCatalog.ModelQuads(
                false,
                java.util.List.of(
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

        int hiddenNegativeXLight = VanillaQuadLighting.packVertex(16, 16, 0.25F);
        int positiveXLight = VanillaQuadLighting.packVertex(80, 96, 0.75F);
        int positiveYLight = VanillaQuadLighting.packVertex(144, 160, 1.0F);
        java.util.List<SectionFace> faces = java.util.List.of(
                litFace(FaceDirection.NEGATIVE_X, blockStateId, false, hiddenNegativeXLight),
                litFace(FaceDirection.POSITIVE_X, blockStateId, true, positiveXLight),
                litFace(FaceDirection.POSITIVE_Y, blockStateId, false, positiveYLight)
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

    private static SectionFace litFace(
            FaceDirection direction,
            int blockStateId,
            boolean faceVisible,
            int vertexLighting
    ) {
        return new SectionFace(
                1,
                1,
                1,
                direction,
                blockStateId,
                0,
                SectionVoxelSnapshot.packMapColorAndLight(0x2255AA, 0, 0),
                0,
                SectionVoxelSnapshot.FLAG_RENDER_SHAPE_VISIBLE
                        | SectionVoxelSnapshot.FLAG_VANILLA_LIGHT_KNOWN
                        | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN,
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
        java.util.List<SectionFace> faces = new java.util.ArrayList<>(FaceDirection.values().length);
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
        SectionMeshCache.ApplyResult result = cache.apply(java.util.Map.of(key, geometry), java.util.Set.of(), false);

        require(result.builtInBatch() == 1, "mesh cache should build one section");
        require(result.trianglesInBatch() == 3072, "filled section should produce 3072 triangles");
        require(cache.snapshot(key).triangleCount() == 3072, "cached mesh triangle count mismatch");
        require(result.builtMeshes().get(key).triangleCount() == 3072, "mesh apply result should expose built mesh");

        SectionMeshCache.ApplyResult fullResync = cache.apply(java.util.Map.of(), java.util.Set.of(), true);
        require(fullResync.builtMeshes().isEmpty(), "full resync without geometry should not expose built meshes");
        require(cache.summary().cachedSections() == 0, "full resync should clear mesh cache");
        require(cache.summary().cachedEstimatedBytes() == 0L, "full resync should clear mesh byte estimate");
    }

    private static void tracksMeshCacheBudgetPressure() {
        SceneCacheBudget budget = new SceneCacheBudget(1L, 1L, 1L);
        SectionKey key = new SectionKey(6, 7, 8);
        SectionGeometrySnapshot geometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(key, 55)));
        SectionMeshCache cache = new SectionMeshCache(new SectionMeshBuilder(), budget);

        SectionMeshCache.ApplyResult result = cache.apply(java.util.Map.of(key, geometry), java.util.Set.of(), false);
        require(result.cachedEstimatedBytes() > 0L, "mesh cache should track cached bytes");
        require(result.overBudget(), "tiny mesh budget should be exceeded");

        SectionMeshCache.ApplyResult removal = cache.apply(java.util.Map.of(), java.util.Set.of(key), false);
        require(removal.builtMeshes().isEmpty(), "removal-only mesh batch should not expose built meshes");
        require(removal.cachedEstimatedBytes() == 0L, "mesh removal should subtract cached bytes");
        require(!removal.overBudget(), "empty mesh cache should not be over budget");
    }

    private static void retainsRenderableMeshStagingWhenBudgetIsExceeded() {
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

        cache.applyPrepared(java.util.Map.of(first, firstMesh), java.util.Set.of(), false);
        SectionGeometrySnapshot secondGeometry = new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 32)));
        SectionTriangleMesh secondMesh = new SectionMeshBuilder().build(secondGeometry);
        SectionMeshCache.ApplyResult secondResult = cache.applyPrepared(
                java.util.Map.of(second, secondMesh),
                java.util.Set.of(),
                false
        );

        require(cache.snapshot(first) != null, "renderable mesh staging must survive budget pressure for RT backfill");
        require(cache.snapshot(second) != null, "new mesh staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 0, "renderable mesh staging must not be evicted");
        require(secondResult.cachedSections() == 2, "mesh cache must retain all renderable RT backfill sources");
        require(secondResult.overBudget(), "retaining renderable mesh staging should report budget pressure");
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

        cache.applyPrepared(java.util.Map.of(first, firstMesh), java.util.Set.of(), false);
        SectionTriangleMesh secondMesh = new SectionMeshBuilder().build(
                new SectionMesher().build(SectionEncodedSnapshot.encode(filledSection(second, 62)))
        );
        cache.applyPrepared(java.util.Map.of(second, secondMesh), java.util.Set.of(), false);

        SectionMeshCache.Summary afterBudgetPressure = cache.summary();
        require(afterBudgetPressure.cachedSections() == 2, "renderable CPU staging must remain available for RT backfill");
        require(afterBudgetPressure.cachedRenderableSections() == 2,
                "cached renderable sections should describe retained RT backfill staging");
        require(afterBudgetPressure.knownRenderableSections() == 2,
                "known renderable sections must match retained RT backfill coverage");

        cache.applyPrepared(java.util.Map.of(), java.util.Set.of(first), false);
        require(cache.summary().knownRenderableSections() == 1, "explicit removal must clear known renderable coverage");

        cache.applyPrepared(java.util.Map.of(), java.util.Set.of(), true);
        require(cache.summary().knownRenderableSections() == 0, "full resync must clear known renderable coverage");
    }

    private static void snapshotsRenderableMeshBackfillFromRetainedCpuStaging() {
        SectionKey first = new SectionKey(15, 0, 16);
        SectionKey empty = new SectionKey(15, 1, 16);
        SectionKey second = new SectionKey(15, 2, 16);
        SectionTriangleMesh firstMesh = singleFaceMesh(first, 71);
        SectionTriangleMesh emptyMesh = emptyMesh(empty);
        SectionTriangleMesh secondMesh = singleFaceMesh(second, 72);
        java.util.Map<SectionKey, SectionTriangleMesh> meshes = new java.util.LinkedHashMap<>();
        meshes.put(first, firstMesh);
        meshes.put(empty, emptyMesh);
        meshes.put(second, secondMesh);

        SectionMeshCache cache = new SectionMeshCache();
        cache.applyPrepared(meshes, java.util.Set.of(), false);

        SectionMeshCache.BackfillBatch excludingFirst = cache.snapshotRenderableBackfill(
                java.util.Set.of(first),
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
                java.util.Set.of(),
                1,
                Long.MAX_VALUE
        );
        require(oneSection.meshes().size() == 1, "RT mesh backfill should respect section count budget");

        SectionMeshCache.BackfillBatch oversized = cache.snapshotRenderableBackfill(
                java.util.Set.of(),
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

        database.replaceChunkSnapshot(new ChunkSnapshot(chunkKey, 4, java.util.List.of(filledSection(sectionKey, 77))));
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

    private static SectionVoxelSnapshot filledSection(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, blockStateId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static SectionVoxelSnapshot singleVoxelSection(
            SectionKey key,
            int x,
            int y,
            int z,
            int blockStateId
    ) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[SectionVoxelSnapshot.localBlockIndex(x, y, z)] = blockStateId;
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static SectionVoxelSnapshot singleLiquidVoxelSection(
            SectionKey key,
            int x,
            int y,
            int z,
            int blockStateId,
            int fluidAmount
    ) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] flags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
        ids[index] = blockStateId;
        fluids[index] = (byte) fluidAmount;
        flags[index] = SectionVoxelSnapshot.FLAG_LIQUID | SectionVoxelSnapshot.FLAG_VANILLA_OCCLUSION_KNOWN;
        return new SectionVoxelSnapshot(key, ids, fluids, mapColors, lightEmissions, flags, false, true);
    }

    private static SectionTriangleMesh singleFaceMesh(SectionKey key, int blockStateId) {
        return new SectionTriangleMesh(
                key,
                new short[]{
                        0, 0, 0,
                        1, 0, 0,
                        1, 1, 0,
                        0, 1, 0,
                },
                new int[]{0, 1, 2, 0, 2, 3},
                new int[]{blockStateId},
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
                java.util.Set.of(key),
                java.util.Set.of(key.chunkKey()),
                java.util.Set.of(),
                java.util.Set.of(),
                java.util.Map.of(key, snapshot),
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

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
