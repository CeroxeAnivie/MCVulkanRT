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
        appliesSceneBatchesToMaterialCache();
        tracksMaterialCacheBudgetPressure();
        evictsOldMaterialStagingWhenBudgetIsExceeded();
        buildsConservativeSectionGeometry();
        buildsSnapshotGeometryEquivalentToEncodedGeometry();
        appliesEncodedSectionsToGeometryCache();
        tracksGeometryCacheBudgetPressure();
        evictsOldGeometryStagingWhenBudgetIsExceeded();
        buildsTriangleMeshFromSectionGeometry();
        emitsOutwardTriangleWindingForEachFaceDirection();
        appliesGeometryBatchesToMeshCache();
        tracksMeshCacheBudgetPressure();
        evictsOldMeshStagingWhenBudgetIsExceeded();
        appliesSectionRemovalsAcrossCaches();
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
            require(normal[0] == direction.stepX()
                            && normal[1] == direction.stepY()
                            && normal[2] == direction.stepZ(),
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

    private static void evictsOldMeshStagingWhenBudgetIsExceeded() {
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

        require(cache.snapshot(first) == null, "old mesh staging should be evicted under budget pressure");
        require(cache.snapshot(second) != null, "new mesh staging must survive the frame that produced it");
        require(secondResult.evictedInBatch() == 1, "mesh eviction count mismatch");
        require(secondResult.cachedSections() == 1, "mesh cache should stay bounded after eviction");
        require(secondResult.builtMeshes().containsKey(second), "evicted cache must still expose this frame's RT payload");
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

    private static SectionVoxelSnapshot filledSection(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, blockStateId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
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
