package top.ceroxe.mcvulkanrt.terrain;

import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkBuildDispatchTest {
    @Test void reservesOnlyAvailableWorkAndDrainsAfterHotReduction() {
        var f = new Fixture();
        f.dispatch.request();
        assertEquals(3, f.workers.size());
        f.dispatch.request();
        assertEquals(3, f.workers.size());
        f.limit = 1;
        f.runAll();
        assertEquals(0, f.queued);
        assertEquals(3, f.buffers);
        assertEquals(1, f.maxReservedDuringBuild);
    }

    @Test void waitsForBuffersAndLeavesQueuedWorkIntactWhenClosed() {
        var f = new Fixture();
        f.buffers = 0;
        f.dispatch.request();
        assertTrue(f.workers.isEmpty());
        f.buffers = 1;
        f.dispatch.request();
        assertEquals(1, f.workers.size());
        f.open = false;
        f.runAll();
        assertEquals(5, f.queued);
        assertEquals(1, f.buffers);
    }

    private static final class Fixture {
        final ArrayDeque<Runnable> workers = new ArrayDeque<>();
        boolean open = true;
        int queued = 5, buffers = 3, limit, maxReservedDuringBuild;
        final ChunkBuildDispatch<Integer> dispatch = new ChunkBuildDispatch<>(workers::add,
                () -> buffers == 0 ? null : --buffers, pack -> buffers++, pack -> {
                    queued--;
                    maxReservedDuringBuild = Math.max(maxReservedDuringBuild, workers.size() + 1);
                }, () -> open, () -> queued, () -> buffers, () -> limit);

        void runAll() {
            for (int i = 0; i < 20 && !workers.isEmpty(); i++) workers.remove().run();
            assertTrue(workers.isEmpty(), "workers kept submitting without work");
        }
    }
}
