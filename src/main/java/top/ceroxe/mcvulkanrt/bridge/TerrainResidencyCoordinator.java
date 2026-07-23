package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Sole Minecraft-bridge owner of terrain residency and live ray geometry.
 *
 * <p>Packet callbacks mutate loaded/source facts in O(1). The render boundary
 * resolves those facts against the camera window and publishes one immutable
 * snapshot. Geometry mutations update the mutable truth immediately and
 * coalesce their net deltas until the next read/publication boundary. Since
 * {@link #snapshot()} flushes pending truth, consumers cannot observe stale
 * ownership while a packet burst pays for at most one full immutable copy.</p>
 */
final class TerrainResidencyCoordinator {
    private final LinkedHashSet<ChunkKey> loadedChunks = new LinkedHashSet<>();
    private final LinkedHashSet<ChunkKey> residentChunks = new LinkedHashSet<>();
    private final LinkedHashMap<ChunkKey, Boolean> pendingMembership = new LinkedHashMap<>();
    private final Map<ChunkKey, Set<SectionKey>> sectionsByChunk = new LinkedHashMap<>();
    private final LinkedHashSet<SectionKey> residentGeometry = new LinkedHashSet<>();
    private final LinkedHashSet<ChunkKey> pendingEnteredChunks = new LinkedHashSet<>();
    private final LinkedHashSet<ChunkKey> pendingRetiredChunks = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingEnteredSections = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingRetiredSections = new LinkedHashSet<>();
    private PackedSectionMembership geometryMembership = PackedSectionMembership.empty();

    private TerrainResidencySnapshot snapshot = TerrainResidencySnapshot.empty();
    private long lastPolledRevision;
    private ChunkKey cameraChunk;
    private int radius = -1;
    private ChunkKey truthProbeCameraChunk;
    private int truthProbeRadius = -1;
    private boolean initialized;

    synchronized boolean loaded(ChunkKey key) {
        Objects.requireNonNull(key, "key");
        if (!loadedChunks.add(key)) {
            return false;
        }
        pendingMembership.put(key, Boolean.TRUE);
        return true;
    }

    synchronized boolean unloaded(ChunkKey key) {
        Objects.requireNonNull(key, "key");
        if (!loadedChunks.remove(key)) {
            return false;
        }
        pendingMembership.put(key, Boolean.FALSE);
        return true;
    }

    /**
     * Publishes an authoritative unload immediately when Minecraft removes a
     * cached chunk. Waiting for the next camera-window scan leaves a real
     * interval in which a renderer can legitimately retain terrain that the
     * client cache has already retired.
     */
    synchronized Publication unloadedAndPublish(ChunkKey key) {
        boolean changed = unloaded(key);
        if (changed && initialized) {
            publishPendingMembership(cameraChunk, radius);
            pendingMembership.clear();
            publishPending();
        }
        return pollPublication();
    }

    synchronized boolean replaceChunkGeometry(ChunkKey chunkKey, Set<SectionKey> sectionKeys) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        Set<SectionKey> immutableKeys = immutableChunkSections(chunkKey, sectionKeys);
        Set<SectionKey> previous = sectionsByChunk.put(chunkKey, immutableKeys);
        if (immutableKeys.equals(previous) || !residentChunks.contains(chunkKey)) {
            return false;
        }

        LinkedHashSet<SectionKey> retired = new LinkedHashSet<>();
        LinkedHashSet<SectionKey> entered = new LinkedHashSet<>();
        if (previous != null) {
            retired.addAll(previous);
            retired.removeAll(immutableKeys);
        }
        entered.addAll(immutableKeys);
        if (previous != null) {
            entered.removeAll(previous);
        }
        residentGeometry.removeAll(retired);
        residentGeometry.addAll(entered);
        accumulateDelta(entered, retired, pendingEnteredSections, pendingRetiredSections);
        return true;
    }

    synchronized boolean updateSectionGeometry(SectionKey key, boolean ownsGeometry) {
        Objects.requireNonNull(key, "key");
        ChunkKey chunkKey = key.chunkKey();
        Set<SectionKey> current = sectionsByChunk.getOrDefault(chunkKey, Set.of());
        Set<SectionKey> next = updatedChunkGeometry(current, key, ownsGeometry);
        if (next == current) {
            return false;
        }
        sectionsByChunk.put(chunkKey, next);
        if (!residentChunks.contains(chunkKey)) {
            return false;
        }
        if (ownsGeometry) {
            residentGeometry.add(key);
            accumulateEntered(key, pendingEnteredSections, pendingRetiredSections);
        } else {
            residentGeometry.remove(key);
            accumulateRetired(key, pendingEnteredSections, pendingRetiredSections);
        }
        return true;
    }

    static Set<SectionKey> updatedChunkGeometry(
            Set<SectionKey> current,
            SectionKey key,
            boolean ownsGeometry
    ) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(key, "key");
        if (current.contains(key) == ownsGeometry) {
            return current;
        }
        LinkedHashSet<SectionKey> updated = new LinkedHashSet<>(current);
        if (ownsGeometry) {
            updated.add(key);
        } else {
            updated.remove(key);
        }
        return Set.copyOf(updated);
    }

    synchronized boolean removeChunkGeometry(ChunkKey chunkKey) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        Set<SectionKey> removed = sectionsByChunk.remove(chunkKey);
        if (removed == null || !residentGeometry.removeAll(removed)) {
            return false;
        }
        accumulateDelta(Set.of(), removed, pendingEnteredSections, pendingRetiredSections);
        return true;
    }

    /** Returns only newly covered cache columns; no full-window probe occurs for a stationary camera. */
    synchronized Set<ChunkKey> nextTruthProbeColumns(ChunkKey nextCameraChunk, int nextRadius) {
        validateWindow(nextCameraChunk, nextRadius);
        if (nextCameraChunk.equals(truthProbeCameraChunk) && nextRadius == truthProbeRadius) {
            /*
             * The cache membership probe is edge-triggered. Recreating every
             * key in a stationary 32-chunk window allocates 4,225 short-lived
             * records per extraction frame despite there being no new column to
             * validate.
             */
            return Set.of();
        }
        LinkedHashSet<ChunkKey> columns = new LinkedHashSet<>();
        for (int chunkZ = nextCameraChunk.z() - nextRadius; chunkZ <= nextCameraChunk.z() + nextRadius; chunkZ++) {
            for (int chunkX = nextCameraChunk.x() - nextRadius; chunkX <= nextCameraChunk.x() + nextRadius; chunkX++) {
                ChunkKey key = new ChunkKey(chunkX, chunkZ);
                if (truthProbeCameraChunk == null
                        || !withinDistance(key, truthProbeCameraChunk, truthProbeRadius)) {
                    columns.add(key);
                }
            }
        }
        truthProbeCameraChunk = nextCameraChunk;
        truthProbeRadius = nextRadius;
        return Set.copyOf(columns);
    }

    synchronized Publication refresh(ChunkKey nextCameraChunk, int nextRadius) {
        validateWindow(nextCameraChunk, nextRadius);
        boolean rebuild = !initialized || !nextCameraChunk.equals(cameraChunk) || nextRadius != radius;
        if (rebuild) {
            publishWindowDelta(residentChunksWithin(nextCameraChunk, nextRadius));
        } else if (!pendingMembership.isEmpty()) {
            publishPendingMembership(nextCameraChunk, nextRadius);
        }
        if (rebuild || !pendingMembership.isEmpty()) {
            pendingMembership.clear();
            cameraChunk = nextCameraChunk;
            radius = nextRadius;
            initialized = true;
        }
        publishPending();
        return pollPublication();
    }

    synchronized TerrainResidencySnapshot snapshot() {
        publishPending();
        return snapshot;
    }

    synchronized void clear() {
        loadedChunks.clear();
        residentChunks.clear();
        pendingMembership.clear();
        sectionsByChunk.clear();
        residentGeometry.clear();
        pendingEnteredChunks.clear();
        pendingRetiredChunks.clear();
        pendingEnteredSections.clear();
        pendingRetiredSections.clear();
        snapshot = TerrainResidencySnapshot.empty();
        geometryMembership = PackedSectionMembership.empty();
        lastPolledRevision = 0L;
        cameraChunk = null;
        radius = -1;
        truthProbeCameraChunk = null;
        truthProbeRadius = -1;
        initialized = false;
    }

    private LinkedHashSet<ChunkKey> residentChunksWithin(ChunkKey nextCameraChunk, int nextRadius) {
        LinkedHashSet<ChunkKey> next = new LinkedHashSet<>();
        for (ChunkKey key : loadedChunks) {
            if (withinDistance(key, nextCameraChunk, nextRadius)) {
                next.add(key);
            }
        }
        return next;
    }

    private void publishPendingMembership(ChunkKey nextCameraChunk, int nextRadius) {
        LinkedHashSet<ChunkKey> enteredChunks = new LinkedHashSet<>();
        LinkedHashSet<ChunkKey> retiredChunks = new LinkedHashSet<>();
        for (Map.Entry<ChunkKey, Boolean> change : pendingMembership.entrySet()) {
            boolean shouldBeResident = change.getValue() && withinDistance(change.getKey(), nextCameraChunk, nextRadius);
            if (shouldBeResident) {
                if (residentChunks.add(change.getKey())) {
                    enteredChunks.add(change.getKey());
                }
            } else if (residentChunks.remove(change.getKey())) {
                retiredChunks.add(change.getKey());
            }
        }
        publishMembershipDelta(enteredChunks, retiredChunks);
    }

    private void publishWindowDelta(Set<ChunkKey> nextResident) {
        LinkedHashSet<ChunkKey> enteredChunks = new LinkedHashSet<>();
        for (ChunkKey key : nextResident) {
            if (!residentChunks.contains(key)) {
                enteredChunks.add(key);
            }
        }
        LinkedHashSet<ChunkKey> retiredChunks = new LinkedHashSet<>();
        for (ChunkKey key : residentChunks) {
            if (!nextResident.contains(key)) {
                retiredChunks.add(key);
            }
        }
        if (enteredChunks.isEmpty() && retiredChunks.isEmpty()) {
            return;
        }

        for (ChunkKey key : retiredChunks) {
            residentChunks.remove(key);
        }
        residentChunks.addAll(enteredChunks);
        publishMembershipDelta(enteredChunks, retiredChunks);
    }

    private void publishMembershipDelta(Set<ChunkKey> enteredChunks, Set<ChunkKey> retiredChunks) {
        if (enteredChunks.isEmpty() && retiredChunks.isEmpty()) {
            return;
        }

        LinkedHashSet<SectionKey> enteredSections = new LinkedHashSet<>();
        for (ChunkKey key : enteredChunks) {
            enteredSections.addAll(sectionsByChunk.getOrDefault(key, Set.of()));
        }
        LinkedHashSet<SectionKey> retiredSections = new LinkedHashSet<>();
        for (ChunkKey key : retiredChunks) {
            retiredSections.addAll(sectionsByChunk.getOrDefault(key, Set.of()));
        }
        residentGeometry.removeAll(retiredSections);
        residentGeometry.addAll(enteredSections);
        accumulateDelta(enteredChunks, retiredChunks, pendingEnteredChunks, pendingRetiredChunks);
        accumulateDelta(enteredSections, retiredSections, pendingEnteredSections, pendingRetiredSections);
    }

    private void publishPending() {
        if (pendingEnteredChunks.isEmpty()
                && pendingRetiredChunks.isEmpty()
                && pendingEnteredSections.isEmpty()
                && pendingRetiredSections.isEmpty()) {
            return;
        }
        geometryMembership = geometryMembership.withDelta(
                pendingEnteredSections,
                pendingRetiredSections
        );
        snapshot = TerrainResidencySnapshot.fromChunkGeometry(
                snapshot,
                snapshot.revision() + 1L,
                residentChunks,
                sectionsByChunk,
                geometryMembership,
                pendingEnteredChunks,
                pendingRetiredChunks,
                pendingEnteredSections,
                pendingRetiredSections
        );
        pendingEnteredChunks.clear();
        pendingRetiredChunks.clear();
        pendingEnteredSections.clear();
        pendingRetiredSections.clear();
    }

    private static <T> void accumulateDelta(
            Set<T> entered,
            Set<T> retired,
            Set<T> pendingEntered,
            Set<T> pendingRetired
    ) {
        for (T value : entered) {
            accumulateEntered(value, pendingEntered, pendingRetired);
        }
        for (T value : retired) {
            accumulateRetired(value, pendingEntered, pendingRetired);
        }
    }

    private static <T> void accumulateEntered(T value, Set<T> pendingEntered, Set<T> pendingRetired) {
        if (!pendingRetired.remove(value)) {
            pendingEntered.add(value);
        }
    }

    private static <T> void accumulateRetired(T value, Set<T> pendingEntered, Set<T> pendingRetired) {
        if (!pendingEntered.remove(value)) {
            pendingRetired.add(value);
        }
    }

    private Publication pollPublication() {
        boolean changed = snapshot.revision() != lastPolledRevision;
        lastPolledRevision = snapshot.revision();
        return new Publication(snapshot, changed);
    }

    private static Set<SectionKey> immutableChunkSections(ChunkKey chunkKey, Set<SectionKey> sectionKeys) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        for (SectionKey key : sectionKeys) {
            if (key == null || !key.chunkKey().equals(chunkKey)) {
                throw new IllegalArgumentException("section key belongs to a different chunk: " + key);
            }
        }
        return Set.copyOf(sectionKeys);
    }

    private static void validateWindow(ChunkKey camera, int radius) {
        Objects.requireNonNull(camera, "camera");
        if (radius < 1) {
            throw new IllegalArgumentException("resident radius must be positive");
        }
    }

    private static boolean withinDistance(ChunkKey key, ChunkKey camera, int radius) {
        return Math.abs((long) key.x() - camera.x()) <= radius
                && Math.abs((long) key.z() - camera.z()) <= radius;
    }

    record Publication(TerrainResidencySnapshot snapshot, boolean changed) {
        Publication {
            Objects.requireNonNull(snapshot, "snapshot");
        }
    }
}
