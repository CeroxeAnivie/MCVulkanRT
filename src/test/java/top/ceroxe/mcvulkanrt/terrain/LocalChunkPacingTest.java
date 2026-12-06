package top.ceroxe.mcvulkanrt.terrain;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.mcvulkanrt.terrain.LocalChunkPacing.Work.LOAD;
import static top.ceroxe.mcvulkanrt.terrain.LocalChunkPacing.Work.UNLOAD;

class LocalChunkPacingTest {
    @Test void spentTimeStopsOnlyItsOwnLaneAndOversizeOperationsStillProgress() {
        var pacing = new LocalChunkPacing();
        pacing.beginFrame();
        assertFalse(pacing.shouldDefer(LOAD));
        pacing.applied(LOAD, 3_000_000);
        assertTrue(pacing.shouldDefer(LOAD));
        assertFalse(pacing.shouldDefer(UNLOAD));
        pacing.applied(UNLOAD, 400_000);
        assertFalse(pacing.shouldDefer(UNLOAD));
        pacing.applied(UNLOAD, 100_000);
        assertTrue(pacing.shouldDefer(UNLOAD));
        pacing.beginFrame();
        assertFalse(pacing.shouldDefer(LOAD));
        assertFalse(pacing.shouldDefer(UNLOAD));
    }

    @Test void backlogRaisesTheFrameCapButNeverEnablesAnUnlimitedDrain() {
        var pacing = new LocalChunkPacing();
        for (int frame = 0; frame < 25; frame++) {
            pacing.beginFrame();
            assertEquals(frame < 3 ? 12 : 24, fillFrame(pacing, LOAD, 0));
            assertEquals(frame < 3 ? 32 : 64, fillFrame(pacing, UNLOAD, 0));
        }
        pacing.beginFrame(); // Queue empties before another packet needs deferring.
        pacing.applied(LOAD, 1);
        pacing.beginFrame();
        assertEquals(12, fillFrame(pacing, LOAD, 1));
    }

    @Test void catchUpAlsoHasHardTimeAllowancesAtNonzeroCost() {
        var pacing = new LocalChunkPacing();
        for (int frame = 0; frame < 20; frame++) {
            pacing.beginFrame();
            assertEquals(frame < 3 ? 2 : 4, fillFrame(pacing, LOAD, 500_000));
            assertEquals(frame < 3 ? 1 : 2, fillFrame(pacing, UNLOAD, 500_000));
        }
    }

    @Test void ackReflectsMainThreadWorkAndReservesOnlyTheMatchingDeferredLightCost() {
        var pacing = new LocalChunkPacing();
        int initial = pacing.requestedBatch();
        pacing.applied(LOAD, 2_000_000);
        int costlyLoad = pacing.requestedBatch();
        assertTrue(costlyLoad < initial);
        pacing.lightApplied(UNLOAD, 4_000_000);
        assertEquals(costlyLoad, pacing.requestedBatch());
        pacing.lightApplied(LOAD, 2_000_000);
        assertTrue(pacing.requestedBatch() < costlyLoad);
        pacing.beginFrame();
        assertEquals(1, fillFrame(pacing, UNLOAD, 1));
        assertEquals(1, fillFrame(pacing, LOAD, 1));
        for (int i = 0; i < 200; i++) {
            pacing.applied(LOAD, 1);
            pacing.lightApplied(LOAD, 1);
        }
        assertEquals(64, pacing.requestedBatch());
        pacing.applied(LOAD, 100_000_000);
        assertEquals(1, pacing.requestedBatch());
    }

    @Test void deferredLightRunsExactlyOnceAtVanillaExecutionTimeAndPropagatesFailure() {
        var pacing = new LocalChunkPacing();
        var calls = new ArrayList<String>();
        Runnable add = pacing.timeLightWork(LOAD, () -> calls.add("added"));
        Runnable drop = pacing.timeLightWork(UNLOAD, () -> calls.add("removed"));
        assertTrue(calls.isEmpty());
        add.run();
        drop.run();
        assertEquals(List.of("added", "removed"), calls);
        var failure = new IllegalStateException("unload");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> pacing.timeLightWork(UNLOAD, () -> { throw failure; }).run()));
    }

    @Test void nearestReadyColumnsWinAndUnselectedKeysSurviveDirectionChanges() {
        var pending = new LongOpenHashSet(new long[] { 0, -1, 2, 5, 9 });
        assertEquals(List.of(-1L, 2L), LocalChunkPacing.takeNearest(pending, 2,
                k -> k == 0 ? null : Long.valueOf(k), k -> Math.toIntExact(k * k), k -> k));
        assertEquals(new LongOpenHashSet(new long[] { 0, 5, 9 }), pending);
        assertEquals(List.of(9L, 5L), LocalChunkPacing.takeNearest(pending, 2,
                Long::valueOf, k -> Math.toIntExact((9 - k) * (9 - k)), k -> k));
        assertEquals(List.of(0L), LocalChunkPacing.takeNearest(pending, 8, Long::valueOf, k -> 0, k -> k));
        assertTrue(pending.isEmpty());
    }

    @Test void frontierAndJoinAreLimitedByBothDemandAndClientCapacity() {
        assertEquals(0, LocalChunkPacing.sendLimit(0, 64));
        assertEquals(2, LocalChunkPacing.sendLimit(2, 64));
        assertEquals(8, LocalChunkPacing.sendLimit(65, 64));
        assertEquals(16, LocalChunkPacing.sendLimit(128, 64));
        assertEquals(64, LocalChunkPacing.sendLimit(4225, Float.MAX_VALUE));
        assertEquals(3, LocalChunkPacing.sendLimit(4225, 3));
        assertEquals(1, LocalChunkPacing.sendLimit(4225, Float.NaN));
    }

    @Test void aSlowCrossingPreservesUnloadReloadDeltaAndAckOrderAcrossFrames() {
        record Event(String name, LocalChunkPacing.Work work, long ns) {}
        var wire = List.of(new Event("drop A", UNLOAD, 1_500_000), new Event("drop B", UNLOAD, 2),
                new Event("load A", LOAD, 2_000_000), new Event("edit A", null, 0),
                new Event("load C", LOAD, 1), new Event("ack", null, 0));
        var queue = new ArrayDeque<>(wire);
        var appliedAt = new ArrayList<Integer>();
        var applied = new ArrayList<Event>();
        var pacing = new LocalChunkPacing();
        for (int frame = 0; !queue.isEmpty() && frame < 10; frame++) {
            pacing.beginFrame();
            while (!queue.isEmpty()) {
                Event head = queue.element();
                if (head.work != null && pacing.shouldDefer(head.work)) break;
                applied.add(queue.remove());
                appliedAt.add(frame);
                if (head.work != null) pacing.applied(head.work, head.ns);
            }
        }
        assertEquals(wire, applied);
        assertEquals(List.of(0, 1, 1, 1, 2, 2), appliedAt);
    }

    private static int fillFrame(LocalChunkPacing pacing, LocalChunkPacing.Work work, long ns) {
        int count = 0;
        while (!pacing.shouldDefer(work)) {
            assertTrue(++count <= 64, "no per-frame cap");
            pacing.applied(work, ns);
        }
        return count;
    }
}
