package top.ceroxe.mcvulkanrt.minecraft.terrain;

import top.ceroxe.mcvulkanrt.minecraft.world.McCompileLane;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Fixed-memory owner-thread backlog with same-section supersession and bounded interactive bias.
 *
 * <p>Player work may evict one background request when full, but that loss is always reported as
 * resync-required. A configurable interactive burst then forces one background dequeue, preventing
 * either streaming pressure or continuous digging from starving the other class indefinitely.</p>
 */
public final class McCompileRequestBacklog<S> {
    private final Thread ownerThread;
    private final int capacity;
    private final int maxInteractiveBurst;
    private final LinkedHashMap<RequestKey, McSectionCompileRequest<S>> interactive = new LinkedHashMap<>();
    private final LinkedHashMap<RequestKey, McSectionCompileRequest<S>> background = new LinkedHashMap<>();
    private int interactiveStreak;

    public McCompileRequestBacklog(Thread ownerThread, int capacity, int maxInteractiveBurst) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (capacity <= 0 || maxInteractiveBurst <= 0) {
            throw new IllegalArgumentException("backlog capacity and interactive burst must be positive");
        }
        this.capacity = capacity;
        this.maxInteractiveBurst = maxInteractiveBurst;
    }

    public McBacklogOfferResult<S> offer(McSectionCompileRequest<S> request) {
        requireOwnerThread();
        McSectionCompileRequest<S> checked = Objects.requireNonNull(request, "request");
        RequestKey key = RequestKey.from(checked);
        McSectionCompileRequest<S> previous = interactive.remove(key);
        if (previous == null) {
            previous = background.remove(key);
        }
        if (previous != null) {
            queueFor(checked).put(key, checked);
            return new McBacklogOfferResult<>(McBacklogOfferOutcome.REPLACED_SUPERSEDED, previous);
        }
        if (sizeUnchecked() < capacity) {
            queueFor(checked).put(key, checked);
            return new McBacklogOfferResult<>(McBacklogOfferOutcome.ENQUEUED, null);
        }
        if (checked.interactive() && !background.isEmpty()) {
            McSectionCompileRequest<S> evicted = removeFirst(background);
            interactive.put(key, checked);
            return new McBacklogOfferResult<>(
                    McBacklogOfferOutcome.EVICTED_BACKGROUND_RESYNC_REQUIRED,
                    evicted
            );
        }
        return new McBacklogOfferResult<>(McBacklogOfferOutcome.REJECTED_RESYNC_REQUIRED, checked);
    }

    public McSectionCompileRequest<S> poll() {
        requireOwnerThread();
        if (!interactive.isEmpty()
                && (interactiveStreak < maxInteractiveBurst || background.isEmpty())) {
            interactiveStreak++;
            return removeFirst(interactive);
        }
        if (!background.isEmpty()) {
            interactiveStreak = 0;
            return removeFirst(background);
        }
        interactiveStreak = 0;
        return null;
    }

    public int size() {
        requireOwnerThread();
        return sizeUnchecked();
    }

    private LinkedHashMap<RequestKey, McSectionCompileRequest<S>> queueFor(
            McSectionCompileRequest<S> request
    ) {
        return request.interactive() ? interactive : background;
    }

    private int sizeUnchecked() {
        return interactive.size() + background.size();
    }

    private static <K, V> V removeFirst(LinkedHashMap<K, V> queue) {
        var iterator = queue.entrySet().iterator();
        Map.Entry<K, V> first = iterator.next();
        V value = first.getValue();
        iterator.remove();
        return value;
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("compile backlog accessed from non-owner thread");
        }
    }

    private record RequestKey(SectionKey sectionKey, McCompileLane lane) {
        private static RequestKey from(McSectionCompileRequest<?> request) {
            return new RequestKey(
                    request.ticket().sectionRevision().sectionKey(),
                    request.ticket().lane()
            );
        }
    }
}
