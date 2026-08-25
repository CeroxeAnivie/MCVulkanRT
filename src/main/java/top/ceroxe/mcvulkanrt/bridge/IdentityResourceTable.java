package top.ceroxe.mcvulkanrt.bridge;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;

/**
 * Bounded identity table for live Minecraft GPU handles.
 *
 * <p>Identity is used only to identify a native handle's lifetime. Content
 * equality is decided by the semantic asset store, never by this table.</p>
 */
final class IdentityResourceTable {
    private static final int INITIAL_TRANSIENT_CAPACITY = 64;

    private final int maximumEntries;
    private final Map<Object, Entry> entries = new IdentityHashMap<>();
    private Object[] transientHandles = new Object[INITIAL_TRANSIENT_CAPACITY];
    private int transientCount;
    private long nextValue = 1L;

    IdentityResourceTable(int maximumEntries) {
        if (maximumEntries <= 0) throw new IllegalArgumentException("Resource-table capacity must be positive");
        this.maximumEntries = maximumEntries;
    }

    SemanticResourceId add(Object handle) {
        return add(handle, 0L, -1L, false);
    }

    SemanticResourceId addBuffer(Object handle, long byteSize) {
        if (byteSize < 0L) throw new IllegalArgumentException("Buffer size must be non-negative");
        return add(handle, 0L, byteSize, false);
    }

    SemanticResourceId addTransientBuffer(Object handle, long sourceOffset, long byteSize) {
        if (sourceOffset < 0L || byteSize < 0L) {
            throw new IllegalArgumentException("Transient buffer range must be non-negative");
        }
        // Grow the side index before publishing the identity-table entry. If
        // allocation fails, callers must observe no partially registered
        // transient whose lifetime can no longer be drained at submission.
        ensureTransientCapacity();
        SemanticResourceId id = add(handle, sourceOffset, byteSize, true);
        transientHandles[transientCount++] = handle;
        return id;
    }

    /**
     * Registers a transient allocator backing block. Unlike an allocation
     * slice, the block is not drained at the next submit: its allocator owns
     * the backing handle until rotation closes it.
     */
    SemanticResourceId addTransientBacking(Object handle, long byteSize) {
        if (byteSize < 0L) throw new IllegalArgumentException("Transient backing size must be non-negative");
        return add(handle, 0L, byteSize, false);
    }

    private SemanticResourceId add(Object handle, long bufferBaseOffset, long bufferByteSize,
            boolean transientBuffer) {
        Objects.requireNonNull(handle, "handle");
        if (entries.containsKey(handle)) throw new IllegalStateException("Resource handle was registered twice");
        if (entries.size() >= maximumEntries) {
            throw new IllegalStateException("Resource-table capacity exceeded: " + maximumEntries);
        }
        if (nextValue == Long.MAX_VALUE) throw new IllegalStateException("Resource id space exhausted");
        SemanticResourceId id = new SemanticResourceId(nextValue++);
        entries.put(handle, new Entry(id, bufferBaseOffset, bufferByteSize, transientBuffer));
        return id;
    }

    SemanticResourceId require(Object handle) {
        return requireEntry(handle).id;
    }

    long bufferOffset(Object handle, long sourceOffset, long byteLength) {
        Entry entry = requireEntry(handle);
        if (entry.bufferByteSize < 0L) throw new IllegalStateException("Resource handle is not a buffer");
        if (sourceOffset < entry.bufferBaseOffset || byteLength < 0L) {
            throw new IllegalArgumentException("Buffer range precedes its logical allocation");
        }
        long logicalOffset = sourceOffset - entry.bufferBaseOffset;
        if (logicalOffset > entry.bufferByteSize - byteLength) {
            throw new IllegalArgumentException("Buffer range exceeds its logical allocation");
        }
        return logicalOffset;
    }

    /**
     * Resolves a resource-relative range back to the backing allocation's
     * physical coordinate. Semantic events intentionally use logical offsets,
     * while a borrowed mapped view exposes the complete backing buffer. Keeping
     * this conversion in the identity table prevents adapters from accidentally
     * reading the beginning of a backing buffer for a non-zero transient slice.
     */
    long bufferPhysicalOffset(Object handle, long logicalOffset, long byteLength) {
        Entry entry = requireEntry(handle);
        if (entry.bufferByteSize < 0L) throw new IllegalStateException("Resource handle is not a buffer");
        if (logicalOffset < 0L || byteLength < 0L
                || logicalOffset > entry.bufferByteSize - byteLength) {
            throw new IllegalArgumentException("Buffer range exceeds its logical allocation");
        }
        return Math.addExact(entry.bufferBaseOffset, logicalOffset);
    }

    long bufferSize(Object handle) {
        Entry entry = requireEntry(handle);
        if (entry.bufferByteSize < 0L) throw new IllegalStateException("Resource handle is not a buffer");
        return entry.bufferByteSize;
    }

    boolean isTransientBuffer(Object handle) {
        Entry entry = requireEntry(handle);
        if (entry.bufferByteSize < 0L) throw new IllegalStateException("Resource handle is not a buffer");
        return entry.transientBuffer;
    }

    SemanticResourceId remove(Object handle) {
        Object checkedHandle = Objects.requireNonNull(handle, "handle");
        Entry entry = entries.remove(checkedHandle);
        if (entry == null) throw new IllegalStateException("Resource handle was not registered");
        if (entry.transientBuffer) removeTransientHandle(checkedHandle);
        return entry.id;
    }

    boolean hasTransientBuffers() {
        return transientCount != 0;
    }

    int transientCount() {
        return transientCount;
    }

    SemanticResourceId removeLastTransientBuffer() {
        if (transientCount == 0) throw new IllegalStateException("No transient buffer is registered");
        int index = --transientCount;
        Object handle = transientHandles[index];
        transientHandles[index] = null;
        Entry entry = entries.remove(handle);
        if (entry == null || !entry.transientBuffer) {
            throw new IllegalStateException("Transient resource table is inconsistent");
        }
        return entry.id;
    }

    int size() {
        return entries.size();
    }

    private Entry requireEntry(Object handle) {
        Entry entry = entries.get(Objects.requireNonNull(handle, "handle"));
        if (entry == null) throw new IllegalStateException("Unregistered resource handle");
        return entry;
    }

    private void ensureTransientCapacity() {
        if (transientCount < transientHandles.length) return;
        int expanded = Math.min(maximumEntries, Math.multiplyExact(transientHandles.length, 2));
        if (expanded <= transientHandles.length) {
            throw new IllegalStateException("Transient resource-table capacity exceeded: " + maximumEntries);
        }
        Object[] replacement = new Object[expanded];
        System.arraycopy(transientHandles, 0, replacement, 0, transientCount);
        transientHandles = replacement;
    }

    private void removeTransientHandle(Object handle) {
        for (int i = transientCount - 1; i >= 0; --i) {
            if (transientHandles[i] != handle) continue;
            int moved = transientCount - i - 1;
            if (moved > 0) System.arraycopy(transientHandles, i + 1, transientHandles, i, moved);
            transientHandles[--transientCount] = null;
            return;
        }
        throw new IllegalStateException("Transient resource handle was not tracked");
    }

    private record Entry(SemanticResourceId id, long bufferBaseOffset, long bufferByteSize,
            boolean transientBuffer) {
    }
}
