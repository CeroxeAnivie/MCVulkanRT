package top.ceroxe.mcvulkanrt.bridge.runtime;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Converts Minecraft resource-reload futures into render-boundary generations.
 *
 * <p>Minecraft may return the same pending future to several callers. Identity deduplication is
 * therefore part of correctness, not an optimization. Completion callbacks only advance a
 * counter; they never touch renderer or Minecraft-owned caches from the reload executor.</p>
 */
public final class ResourceReloadTracker {
    private final Set<CompletableFuture<Void>> observedFutures =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private long lifecycleEpoch = 1L;
    private long completedGeneration;
    private long consumedGeneration;

    /** Observes one returned future exactly once for the current client lifecycle. */
    public void observe(CompletableFuture<Void> reload) {
        CompletableFuture<Void> checked = Objects.requireNonNull(reload, "reload");
        long observedEpoch;
        synchronized (this) {
            if (!observedFutures.add(checked)) {
                return;
            }
            observedEpoch = lifecycleEpoch;
        }
        checked.whenComplete((ignored, failure) -> {
            if (failure == null) {
                recordSuccess(observedEpoch);
            }
        });
    }

    /**
     * Coalesces all successful completions observed since the previous render boundary.
     *
     * @return the number of successful reload generations consumed by this boundary
     */
    public synchronized long drainSuccessfulGenerations() {
        long drained = Math.subtractExact(completedGeneration, consumedGeneration);
        consumedGeneration = completedGeneration;
        return drained;
    }

    /** Invalidates callbacks owned by the previous Minecraft client lifecycle. */
    public synchronized void resetClient() {
        lifecycleEpoch = next(lifecycleEpoch, "resource reload lifecycle epoch");
        observedFutures.clear();
        completedGeneration = 0L;
        consumedGeneration = 0L;
    }

    private synchronized void recordSuccess(long observedEpoch) {
        if (observedEpoch != lifecycleEpoch) {
            return;
        }
        completedGeneration = next(completedGeneration, "resource reload generation");
    }

    private static long next(long value, String name) {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException(name + " exhausted");
        }
        return value + 1L;
    }
}
