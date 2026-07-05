package top.ceroxe.mcvulkanrt.renderer.scene;

public final class SceneDatabaseSelfTest {
    private SceneDatabaseSelfTest() {
    }

    public static void main(String[] args) {
        drainsPendingUpdatesAtomically();
        handlesNegativeBlockCoordinates();
        expandsSmallRangesAndProtectsHugeRanges();
        handlesRangeNearIntegerLimit();
        repeatedKeysCanBeMarkedAfterDrain();
        drainsChunkSnapshotsWithDirtyBatch();
        protectsSectionVoxelSnapshotImmutability();
        protectsSectionSnapshotAccessorImmutability();
        encodesSectionSnapshotsAsPaletteRle();
        protectsEncodedSnapshotAccessorImmutability();
        appliesSceneBatchesToMaterialCache();
        buildsConservativeSectionGeometry();
        appliesEncodedSectionsToGeometryCache();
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

    private static void appliesEncodedSectionsToGeometryCache() {
        SectionKey key = new SectionKey(1, 2, 3);
        SectionEncodedSnapshot encoded = SectionEncodedSnapshot.encode(filledSection(key, 9));
        SectionGeometryCache cache = new SectionGeometryCache();
        SectionGeometryCache.ApplyResult result = cache.apply(java.util.Map.of(key, encoded), false);

        require(result.builtInBatch() == 1, "geometry cache should build one section");
        require(result.facesInBatch() == 1536, "filled 16x16x16 section should expose only outer cube faces");
        require(cache.snapshot(key).faceCount() == 1536, "cached geometry face count mismatch");

        cache.apply(java.util.Map.of(), true);
        require(cache.summary().cachedSections() == 0, "full resync should clear geometry cache");
    }

    private static SectionVoxelSnapshot filledSection(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        byte[] fluids = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        java.util.Arrays.fill(ids, blockStateId);
        return new SectionVoxelSnapshot(key, ids, fluids, false, false);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
