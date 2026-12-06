package top.ceroxe.mcvulkanrt.terrain;

import com.google.common.collect.Comparators;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/** Local play only. The client owns the frame budgets; the sender owns vanilla's pending set. */
public final class LocalChunkPacing {
    public enum Work { LOAD, UNLOAD }

    private static final int FRONTIER_LOADS = 8, BACKLOG_LOADS = 64;
    private static final int BACKLOG_DIVISOR = 8;
    private static final long LOAD_FRAME_NS = 1_000_000, UNLOAD_FRAME_NS = 500_000;
    private static final int LOAD_FRAME_CAP = 12, UNLOAD_FRAME_CAP = 32;
    private static final int CATCH_UP_AFTER_FRAMES = 3;
    private static final long BACKLOG_SEND_NS = 4_000_000;
    private long loadCostNs = 200_000;
    private long loadLightNs, unloadLightNs;
    private long loadNs, unloadNs;
    private int loads, unloads;
    private int deferredFrames;
    private boolean yielded;

    /** Reset per drain, not per simulation tick (several ticks can run in one frame). */
    public void beginFrame() {
        deferredFrames = yielded ? Math.min(CATCH_UP_AFTER_FRAMES, deferredFrames + 1) : 0;
        yielded = false;
        loadNs = unloadNs = 0;
        loads = unloads = 0;
    }

    public boolean shouldDefer(Work work) {
        int allowance = deferredFrames == CATCH_UP_AFTER_FRAMES ? 2 : 1;
        boolean full = switch (work) {
            case LOAD -> loads >= allowance * LOAD_FRAME_CAP || loadNs >= allowance * LOAD_FRAME_NS;
            case UNLOAD -> unloads >= allowance * UNLOAD_FRAME_CAP || unloadNs >= allowance * UNLOAD_FRAME_NS;
        };
        yielded |= full;
        return full;
    }

    public void applied(Work work, long nanos) {
        if (work == Work.LOAD) {
            loads++;
            loadNs += nanos + loadLightNs;
            loadCostNs = smooth(loadCostNs, nanos);
        } else {
            unloads++;
            unloadNs += nanos + unloadLightNs;
        }
    }

    // Chunk lighting is enqueued by the packet and run later, in FIFO order. Measure the
    // callback itself (never its queue wait) and reserve that cost on subsequent admissions.
    public Runnable timeLightWork(Work work, Runnable update) {
        return () -> {
            long start = System.nanoTime();
            update.run();
            lightApplied(work, System.nanoTime() - start);
        };
    }

    void lightApplied(Work work, long nanos) {
        if (work == Work.LOAD) loadLightNs = smooth(loadLightNs, nanos);
        else unloadLightNs = smooth(unloadLightNs, nanos);
    }

    private static long smooth(long previous, long sample) {
        return previous + (sample - previous) / (sample > previous ? 2 : 8);
    }

    /** Local ACK: loads that fit the larger catch-up allowance, not time between packet arrivals. */
    public int requestedBatch() {
        return (int) Math.clamp(BACKLOG_SEND_NS / Math.max(1, loadCostNs + loadLightNs), 1, BACKLOG_LOADS);
    }

    public static int sendLimit(int pending, float requested) {
        int demand = Math.max(FRONTIER_LOADS, pending / BACKLOG_DIVISOR);
        return Math.min(pending, Math.min(demand, Math.clamp((int) requested, 1, BACKLOG_LOADS)));
    }

    /** Select only ready columns. Unready and unselected keys must stay pending for tracking. */
    public static <T> List<T> takeNearest(LongSet pending, int limit, LongFunction<T> lookup,
            ToIntFunction<T> distance, ToLongFunction<T> key) {
        List<T> batch = pending.longStream().mapToObj(lookup).filter(Objects::nonNull)
                .collect(Comparators.least(limit, Comparator.comparingInt(distance)));
        for (T chunk : batch) pending.remove(key.applyAsLong(chunk));
        return batch;
    }

    public interface Client {
        LocalChunkPacing mcvulkanrt$localChunkPacing();
    }
}
