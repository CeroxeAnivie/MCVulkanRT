package top.ceroxe.mcvulkanrt.bridge.material;

import java.util.Objects;

/**
 * Orders baked-model resource generations without retaining Minecraft model data.
 *
 * <p>Object identity alone cannot establish temporal order: a worker may observe generation A,
 * resource reload may publish B, and the A worker may return last. This owner issues a monotonic
 * lease before the worker dereferences the model source. A late worker can finish its private
 * result, but {@link #isCurrent(Lease)} prevents it from clearing or repopulating B's caches.</p>
 */
final class VanillaMaterialGenerationOwner {
    private long epoch = 1L;
    private Object activeIdentity;

    synchronized long snapshotEpoch() {
        return epoch;
    }

    synchronized Acquisition acquire(long observedEpoch, Object generationIdentity) {
        Object checkedIdentity = Objects.requireNonNull(generationIdentity, "generationIdentity");
        if (observedEpoch != epoch) {
            return new Acquisition(new Lease(observedEpoch, checkedIdentity, false), false);
        }
        if (activeIdentity == checkedIdentity) {
            return new Acquisition(new Lease(epoch, checkedIdentity, true), false);
        }
        epoch = Math.addExact(epoch, 1L);
        activeIdentity = checkedIdentity;
        return new Acquisition(new Lease(epoch, checkedIdentity, true), true);
    }

    synchronized void invalidate() {
        epoch = Math.addExact(epoch, 1L);
        activeIdentity = null;
    }

    synchronized boolean isCurrent(Lease lease) {
        Objects.requireNonNull(lease, "lease");
        return lease.current && lease.epoch == epoch && lease.generationIdentity == activeIdentity;
    }

    record Acquisition(Lease lease, boolean transitioned) {
        Acquisition {
            lease = Objects.requireNonNull(lease, "lease");
            if (transitioned && !lease.current) {
                throw new IllegalArgumentException("a stale material lease cannot transition ownership");
            }
        }
    }

    record Lease(long epoch, Object generationIdentity, boolean current) {
        Lease {
            if (epoch <= 0L) {
                throw new IllegalArgumentException("material generation epoch must be positive");
            }
            generationIdentity = Objects.requireNonNull(generationIdentity, "generationIdentity");
        }
    }
}
