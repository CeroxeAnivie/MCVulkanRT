package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;

public final class IdentityResourceTableSelfTest {
    private IdentityResourceTableSelfTest() {
    }

    public static void main(String[] args) {
        verifyPersistentAndTransientRangesRemainDistinct();
        verifyTransientResourcesDrainAtSubmissionBoundaries();
        verifyTransientBackingSurvivesSubmissionDrain();
        System.out.println("IDENTITY_RESOURCE_TABLE_OK");
    }

    private static void verifyPersistentAndTransientRangesRemainDistinct() {
        IdentityResourceTable table = new IdentityResourceTable(8);
        Object persistent = new Object();
        Object transientBuffer = new Object();
        SemanticResourceId persistentId = table.addBuffer(persistent, 1024L);
        SemanticResourceId transientId = table.addTransientBuffer(transientBuffer, 4096L, 256L);

        require(table.require(persistent).equals(persistentId), "persistent buffer identity changed");
        require(table.bufferOffset(persistent, 96L, 32L) == 96L,
                "persistent buffer offset was unexpectedly rebased");
        require(table.require(transientBuffer).equals(transientId), "transient buffer identity changed");
        require(table.bufferOffset(transientBuffer, 4096L, 64L) == 0L,
                "transient allocation base was not normalized");
        require(table.bufferOffset(transientBuffer, 4224L, 64L) == 128L,
                "transient subrange was not normalized exactly");
        require(table.bufferPhysicalOffset(transientBuffer, 128L, 64L) == 4224L,
                "transient logical range did not resolve to its backing coordinate");
        require(table.bufferPhysicalOffset(persistent, 96L, 32L) == 96L,
                "persistent physical coordinate was unexpectedly rebased");
        expectFailure(() -> table.bufferOffset(transientBuffer, 4095L, 1L),
                "range before a transient allocation was accepted");
        expectFailure(() -> table.bufferOffset(transientBuffer, 4288L, 65L),
                "range beyond a transient allocation was accepted");
    }

    private static void verifyTransientResourcesDrainAtSubmissionBoundaries() {
        IdentityResourceTable table = new IdentityResourceTable(4);
        Object persistent = new Object();
        Object firstTransient = new Object();
        Object secondTransient = new Object();
        table.addBuffer(persistent, 32L);
        SemanticResourceId firstId = table.addTransientBuffer(firstTransient, 64L, 16L);
        SemanticResourceId secondId = table.addTransientBuffer(secondTransient, 128L, 24L);

        require(table.transientCount() == 2 && table.size() == 3, "transient resources were not tracked");
        require(table.removeLastTransientBuffer().equals(secondId), "transient drain order changed");
        require(table.removeLastTransientBuffer().equals(firstId), "transient drain lost a resource");
        require(!table.hasTransientBuffers() && table.size() == 1,
                "submission drain retained transient identities");
        expectFailure(() -> table.require(firstTransient), "drained transient identity remained accessible");
        table.remove(persistent);
        require(table.size() == 0, "persistent resource close did not empty the table");
    }

    private static void verifyTransientBackingSurvivesSubmissionDrain() {
        IdentityResourceTable table = new IdentityResourceTable(8);
        Object backing = new Object();
        SemanticResourceId backingId = table.addTransientBacking(backing, 524288L);
        Object slice = new Object();
        SemanticResourceId sliceId = table.addTransientBuffer(slice, 32L, 16L);

        require(table.size() == 2 && table.transientCount() == 1,
                "transient backing was incorrectly placed in the slice drain list");
        require(table.removeLastTransientBuffer().equals(sliceId),
                "transient slice drain changed when a backing block was registered");
        require(table.require(backing).equals(backingId),
                "transient backing was released at the submission boundary");
        require(table.remove(backing).equals(backingId) && table.size() == 0,
                "transient backing did not close at its allocator lifetime boundary");
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
