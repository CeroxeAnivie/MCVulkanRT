package top.ceroxe.mcvulkanrt.renderer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Evidence-gated generation retirement used by the G3 retained scene.
 *
 * <p>The table contains only live generations.  A retired generation is removed immediately so
 * replacement cannot grow native/Java bookkeeping over time.  Generation numbers are monotonic
 * for one lifecycle (as are API resource versions); the high-water mark prevents a retired
 * generation from being published again without retaining an unbounded tombstone set.</p>
 */
public final class G3GenerationLifecycle implements AutoCloseable {
    private final int maximum;
    private final Map<Long, State> entries = new LinkedHashMap<>();
    private final Map<Long, Integer> activeReferences = new LinkedHashMap<>();
    private long highestRetiredGeneration;
    private boolean closed;

    public G3GenerationLifecycle(int maximum) {
        if (maximum <= 0) throw new IllegalArgumentException("maximum must be positive");
        this.maximum = maximum;
    }

    public synchronized void publish(long generation) {
        guard();
        if (generation <= 0L) throw new IllegalArgumentException("generation must be positive");
        if (generation <= highestRetiredGeneration) {
            throw new IllegalStateException("retired generation cannot be republished: " + generation);
        }
        State previous = entries.get(generation);
        if (previous == State.RETIRED) throw new IllegalStateException("retired generation cannot be republished");
        if (previous == null && entries.size() >= maximum) throw new IllegalStateException("generation table limit exceeded");
        entries.put(generation, State.RESIDENT);
    }

    public synchronized void commandAccepted(long generation) { transition(generation, State.RESIDENT, State.IN_FLIGHT); }
    public synchronized void gpuCompleted(long generation) { transition(generation, State.IN_FLIGHT, State.COMPLETE); }

    public synchronized void retire(long generation) {
        guard();
        State state = require(generation);
        if (state != State.COMPLETE) throw new IllegalStateException("generation is not GPU-complete: " + generation);
        if (activeReferences.getOrDefault(generation, 0) != 0) {
            throw new IllegalStateException("active AS still references generation: " + generation);
        }
        entries.remove(generation);
        activeReferences.remove(generation);
        highestRetiredGeneration = Math.max(highestRetiredGeneration, generation);
    }

    public synchronized boolean active(long generation) {
        State state = entries.get(generation);
        return state != null && state != State.RETIRED;
    }
    public synchronized State state(long generation) { return require(generation); }
    public synchronized int size() { return entries.size(); }

    /** Marks a completed generation as referenced by the accepted TLAS/scene. */
    public synchronized void retainActive(long generation) {
        guard();
        if (require(generation) != State.COMPLETE) {
            throw new IllegalStateException("only a GPU-complete generation can become active: " + generation);
        }
        activeReferences.merge(generation, 1, Math::addExact);
    }

    /** Releases one accepted-scene reference before the generation is retired. */
    public synchronized void releaseActive(long generation) {
        guard();
        if (require(generation) != State.COMPLETE) {
            throw new IllegalStateException("active reference has no completed generation: " + generation);
        }
        int count = activeReferences.getOrDefault(generation, 0);
        if (count <= 0) throw new IllegalStateException("active AS reference underflow: " + generation);
        if (count == 1) activeReferences.remove(generation);
        else activeReferences.put(generation, count - 1);
    }

    public synchronized int activeReferences(long generation) {
        return activeReferences.getOrDefault(generation, 0);
    }

    public synchronized long highestRetiredGeneration() { return highestRetiredGeneration; }

    public synchronized void rollback(long generation) {
        guard();
        State state = entries.get(generation);
        if (state == State.IN_FLIGHT) throw new IllegalStateException("in-flight generation cannot rollback");
        if (state == State.RESIDENT) entries.remove(generation);
        if (state == State.COMPLETE) {
            throw new IllegalStateException("completed generation cannot rollback; retire it after scene release: " + generation);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        for (Map.Entry<Long, State> entry : entries.entrySet()) {
            if (entry.getValue() == State.IN_FLIGHT || activeReferences.getOrDefault(entry.getKey(), 0) != 0) {
                throw new IllegalStateException("cannot close lifecycle while a generation is in use: " + entry.getKey());
            }
        }
        closed = true;
        entries.clear();
        activeReferences.clear();
    }
    private void transition(long generation, State expected, State next) {
        guard();
        if (require(generation) != expected) throw new IllegalStateException("generation evidence order mismatch: " + generation);
        entries.put(generation, next);
    }
    private State require(long generation) {
        State value = entries.get(generation);
        if (value == null) throw new IllegalArgumentException("unknown generation: " + generation);
        return value;
    }
    private void guard() { if (closed) throw new IllegalStateException("generation lifecycle is closed"); }
    public enum State { RESIDENT, IN_FLIGHT, COMPLETE, RETIRED }
}
