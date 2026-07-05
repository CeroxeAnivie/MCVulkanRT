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

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
