package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Renderer-owned scene database 的第一块地基。
 *
 * <p>这里不保存 Minecraft 对象引用，只保存 renderer 后端真正需要的稳定坐标键。
 * 这能防止未来 Vulkan resource 生命周期被 Minecraft world/chunk 对象生命周期拖着走。</p>
 */
public final class SceneDatabase {
    private static final long MAX_SECTION_RANGE_EXPANSION = 4096L;
    private static final String REBUILD_ON_RENDER_DIRTY_PROPERTY =
            "mcvulkanrt.scene.rebuildOnRenderDirty.enabled";
    public static final int DEFAULT_MAX_RESIDENT_SECTION_SNAPSHOTS =
            SceneCacheBudget.DEFAULT.maxRtCachedMeshSections();
    private static final String MAX_RESIDENT_SECTION_SNAPSHOTS_PROPERTY =
            "mcvulkanrt.scene.maxResidentSectionSnapshots";

    private final Object lock = new Object();
    private final Set<SectionKey> dirtySections = new HashSet<>();
    private final Set<ChunkKey> dirtyChunks = new HashSet<>();
    private final Set<SectionKey> removedSections = new HashSet<>();
    private final Set<ChunkKey> unloadedChunks = new HashSet<>();
    private final Map<SectionKey, SectionVoxelSnapshot> sectionSnapshots =
            new LinkedHashMap<>(16, 0.75f, true);
    private final Map<SectionKey, Integer> sectionSourceFlags = new HashMap<>();
    private final int maxResidentSectionSnapshots;
    private Set<ChunkKey> visibleResidentChunks = Set.of();
    private Set<ChunkKey> streamingResidentChunks = Set.of();
    private long sectionDirtyMarks;
    private long blockMutationMarks;
    private long chunkPacketReplacementMarks;
    private long chunkSnapshotReplacements;
    private long chunkUnloadMarks;
    private long sectionSnapshotRemovals;
    private long fullResyncRequests;
    private boolean fullResyncRequested;
    private int pendingSourceFlags;
    private long overCapacityEvictionPasses;
    private long evictedResidentSections;
    private long blockedEvictionPasses;
    private EvictionClassification lastBlockedEviction = EvictionClassification.empty();

    public SceneDatabase() {
        this(configuredResidentSectionCapacity());
    }

    public static int configuredResidentSectionCapacity() {
        return positiveIntProperty(
                MAX_RESIDENT_SECTION_SNAPSHOTS_PROPERTY,
                DEFAULT_MAX_RESIDENT_SECTION_SNAPSHOTS
        );
    }

    SceneDatabase(int maxResidentSectionSnapshots) {
        if (maxResidentSectionSnapshots <= 0) {
            throw new IllegalArgumentException("maxResidentSectionSnapshots must be positive");
        }
        this.maxResidentSectionSnapshots = maxResidentSectionSnapshots;
    }

    public boolean hasPendingUpdates() {
        synchronized (lock) {
            return fullResyncRequested
                    || !dirtySections.isEmpty()
                    || !dirtyChunks.isEmpty()
                    || !removedSections.isEmpty()
                    || !unloadedChunks.isEmpty();
        }
    }

    public void markSectionDirty(int sectionX, int sectionY, int sectionZ) {
        synchronized (lock) {
            markSectionDirtyLocked(sectionX, sectionY, sectionZ, SceneUpdateBatch.sourceFlagsForRenderDirty());
        }
    }

    public void markRenderSectionDirty(int sectionX, int sectionY, int sectionZ) {
        synchronized (lock) {
            if (rebuildOnRenderDirtyEnabled()) {
                markSectionDirtyLocked(sectionX, sectionY, sectionZ, SceneUpdateBatch.sourceFlagsForRenderDirty());
                return;
            }
            sectionDirtyMarks++;
        }
    }

    public void markSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                      int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);

        if (sectionRangeExceedsExpansionLimit(minX, minY, minZ, maxX, maxY, maxZ)) {
            /*
             * 异常巨大的 range 不能靠无限展开硬扛，否则一个畸形事件就能把 renderer
             * 的内存和日志拖垮。后续真实 extraction 会把这个标记升级为全量重建。
             */
            requestFullResync();
            return;
        }

        synchronized (lock) {
            for (long x = minX; x <= maxX; x++) {
                for (long y = minY; y <= maxY; y++) {
                    for (long z = minZ; z <= maxZ; z++) {
                        markSectionDirtyLocked(
                                (int) x,
                                (int) y,
                                (int) z,
                                SceneUpdateBatch.sourceFlagsForRenderDirty()
                        );
                    }
                }
            }
        }
    }

    public void markRenderSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                            int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        if (rebuildOnRenderDirtyEnabled()) {
            markSectionRangeDirty(sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ);
            return;
        }

        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);
        synchronized (lock) {
            sectionDirtyMarks += cappedSectionRangeVolume(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    public void markBlockMutation(int blockX, int blockY, int blockZ) {
        synchronized (lock) {
            markSectionDirtyLocked(
                    Math.floorDiv(blockX, 16),
                    Math.floorDiv(blockY, 16),
                    Math.floorDiv(blockZ, 16),
                    SceneUpdateBatch.sourceFlagsForBlockMutation()
            );
            blockMutationMarks++;
            pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForBlockMutation();
        }
    }

    public void replaceBlockMutationSectionSnapshot(SectionVoxelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        synchronized (lock) {
            blockMutationMarks++;
            replaceSectionSnapshotLocked(snapshot, SceneUpdateBatch.sourceFlagsForBlockMutation());
        }
    }

    public void replaceRenderDirtySectionSnapshot(SectionVoxelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        synchronized (lock) {
            replaceSectionSnapshotLocked(snapshot, SceneUpdateBatch.sourceFlagsForRenderDirty());
        }
    }

    public void removeBlockMutationSectionSnapshot(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            blockMutationMarks++;
            removeSectionSnapshotLocked(key, SceneUpdateBatch.sourceFlagsForBlockMutation());
        }
    }

    public void removeRenderDirtySectionSnapshot(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            removeSectionSnapshotLocked(key, SceneUpdateBatch.sourceFlagsForRenderDirty());
        }
    }

    public void markChunkPacketReplacement(int chunkX, int chunkZ) {
        synchronized (lock) {
            ChunkKey chunkKey = new ChunkKey(chunkX, chunkZ);
            if (!unloadedChunks.contains(chunkKey)) {
                dirtyChunks.add(chunkKey);
            }
            chunkPacketReplacementMarks++;
            pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForChunkStreaming();
        }
    }

    public void replaceChunkSnapshot(ChunkSnapshot snapshot) {
        synchronized (lock) {
            ChunkKey chunkKey = snapshot.chunkKey();
            unloadedChunks.remove(chunkKey);
            Set<SectionKey> incomingSections = new HashSet<>();
            boolean changed = false;
            for (SectionVoxelSnapshot section : snapshot.sections()) {
                incomingSections.add(section.key());
                changed |= replaceSectionSnapshotLocked(section, SceneUpdateBatch.sourceFlagsForChunkStreaming());
            }
            int removed = removeStaleChunkSectionsLocked(
                    chunkKey,
                    incomingSections,
                    SceneUpdateBatch.sourceFlagsForChunkStreaming()
            );
            sectionSnapshotRemovals += removed;
            if (changed || removed > 0) {
                dirtyChunks.add(chunkKey);
            }
            chunkSnapshotReplacements++;
        }
    }

    public void replaceStreamingChunkSnapshot(ChunkSnapshot snapshot) {
        synchronized (lock) {
            ChunkKey chunkKey = snapshot.chunkKey();
            unloadedChunks.remove(chunkKey);
            Set<SectionKey> incomingSections = new HashSet<>();
            boolean changed = false;
            for (SectionVoxelSnapshot section : snapshot.sections()) {
                incomingSections.add(section.key());
                changed |= replaceSectionSnapshotLocked(section, SceneUpdateBatch.sourceFlagsForChunkStreaming());
            }
            int removed = removeStaleChunkSectionsLocked(
                    chunkKey,
                    incomingSections,
                    SceneUpdateBatch.sourceFlagsForChunkStreaming()
            );
            sectionSnapshotRemovals += removed;
            if (changed || removed > 0) {
                dirtyChunks.add(chunkKey);
            }
            chunkSnapshotReplacements++;
        }
    }

    public void replaceStreamingChunkSnapshots(Collection<ChunkSnapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        if (snapshots.isEmpty()) {
            return;
        }
        synchronized (lock) {
            Set<SectionKey> neighborDirtySources = new HashSet<>();
            for (ChunkSnapshot snapshot : snapshots) {
                Objects.requireNonNull(snapshot, "snapshot");
                ChunkKey chunkKey = snapshot.chunkKey();
                unloadedChunks.remove(chunkKey);
                Set<SectionKey> incomingSections = new HashSet<>();
                boolean changed = false;
                for (SectionVoxelSnapshot section : snapshot.sections()) {
                    incomingSections.add(section.key());
                    changed |= replaceSectionSnapshotLocked(
                            section,
                            SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                            false,
                            neighborDirtySources,
                            false
                    );
                }
                int removed = removeChunkSectionsLocked(
                        chunkKey,
                        incomingSections,
                        SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                        false,
                        neighborDirtySources
                );
                sectionSnapshotRemovals += removed;
                if (changed || removed > 0) {
                    dirtyChunks.add(chunkKey);
                }
                chunkSnapshotReplacements++;
            }
            for (SectionKey key : neighborDirtySources) {
                markExistingNeighborSectionsDirtyLocked(key, SceneUpdateBatch.sourceFlagsForChunkStreaming());
            }
            evictNonResidentSourcesLocked();
        }
    }

    /**
     * Merges an authoritative foreground subset without applying full-column stale removal.
     *
     * <p>A Minecraft frustum publication names section coordinates, not whole vertical chunk columns.
     * Treating that subset as a complete {@link ChunkSnapshot} would delete resident sections that were
     * simply outside the current foreground transaction. Requested keys omitted from the extracted payload
     * are genuine air/removal results and are removed explicitly.</p>
     */
    public void replaceForegroundSectionSnapshots(
            Collection<ChunkSnapshot> snapshots,
            Set<SectionKey> requestedSectionKeys
    ) {
        Objects.requireNonNull(snapshots, "snapshots");
        Objects.requireNonNull(requestedSectionKeys, "requestedSectionKeys");
        if (snapshots.isEmpty() && requestedSectionKeys.isEmpty()) {
            return;
        }
        synchronized (lock) {
            Set<SectionKey> suppliedSectionKeys = new HashSet<>();
            Set<SectionKey> neighborDirtySources = new HashSet<>();
            Set<ChunkKey> touchedChunks = new HashSet<>();
            for (ChunkSnapshot snapshot : snapshots) {
                Objects.requireNonNull(snapshot, "snapshot");
                ChunkKey chunkKey = snapshot.chunkKey();
                touchedChunks.add(chunkKey);
                unloadedChunks.remove(chunkKey);
                for (SectionVoxelSnapshot section : snapshot.sections()) {
                    if (!section.key().chunkKey().equals(chunkKey)) {
                        throw new IllegalArgumentException("foreground section must belong to its chunk snapshot");
                    }
                    if (!requestedSectionKeys.contains(section.key())) {
                        throw new IllegalArgumentException("foreground payload must be present in requestedSectionKeys");
                    }
                    suppliedSectionKeys.add(section.key());
                    replaceSectionSnapshotLocked(
                            section,
                            SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                            false,
                            neighborDirtySources,
                            false
                    );
                }
            }
            for (SectionKey requestedKey : requestedSectionKeys) {
                if (!touchedChunks.contains(requestedKey.chunkKey())) {
                    throw new IllegalArgumentException("requested foreground section has no owning chunk snapshot");
                }
                if (!suppliedSectionKeys.contains(requestedKey)) {
                    removeSectionSnapshotLocked(requestedKey, SceneUpdateBatch.sourceFlagsForChunkStreaming());
                }
            }
            for (SectionKey key : neighborDirtySources) {
                markExistingNeighborSectionsDirtyLocked(key, SceneUpdateBatch.sourceFlagsForChunkStreaming());
            }
            chunkSnapshotReplacements += touchedChunks.size();
            evictNonResidentSourcesLocked();
        }
    }

    public void unloadChunk(int chunkX, int chunkZ) {
        synchronized (lock) {
            ChunkKey chunkKey = new ChunkKey(chunkX, chunkZ);
            dirtyChunks.remove(chunkKey);
            removeDirtySectionsLocked(chunkKey);
            unloadedChunks.add(chunkKey);
            sectionSnapshotRemovals += removeChunkSectionsLocked(
                    chunkKey,
                    SceneUpdateBatch.sourceFlagsForChunkStreaming()
            );
            chunkUnloadMarks++;
            pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForChunkStreaming();
        }
    }

    public void requestFullResync() {
        synchronized (lock) {
            fullResyncRequested = true;
            fullResyncRequests++;
            pendingSourceFlags = SceneUpdateBatch.sourceFlagsForFullResync(pendingSourceFlags);
        }
    }

    public SceneUpdateBatch snapshotPendingUpdates() {
        synchronized (lock) {
            return batchLocked();
        }
    }

    public Set<SectionKey> snapshotPendingSectionKeys() {
        synchronized (lock) {
            Set<SectionKey> pendingKeys = new HashSet<>(dirtySections);
            pendingKeys.addAll(removedSections);
            return Set.copyOf(pendingKeys);
        }
    }

    public Map<SectionKey, Integer> snapshotPendingSectionSourceFlags() {
        synchronized (lock) {
            Map<SectionKey, Integer> pending = new HashMap<>();
            for (SectionKey key : dirtySections) {
                pending.put(key, sectionSourceFlags.getOrDefault(key, 0));
            }
            for (SectionKey key : removedSections) {
                pending.merge(
                        key,
                        SceneUpdateBatch.sourceFlagsForRemoval(sectionSourceFlags.getOrDefault(key, 0)),
                        (left, right) -> left | right
                );
            }
            return Map.copyOf(pending);
        }
    }

    public OwnershipSnapshot ownershipSnapshot() {
        synchronized (lock) {
            Set<SectionKey> residentKeys = Set.copyOf(sectionSnapshots.keySet());
            long primitivePayloadBytes = 0L;
            for (SectionVoxelSnapshot snapshot : sectionSnapshots.values()) {
                primitivePayloadBytes = Math.addExact(primitivePayloadBytes, snapshot.primitivePayloadBytes());
            }
            EvictionClassification classification = classifyEvictionOwnershipLocked();
            return new OwnershipSnapshot(
                    residentKeys,
                    visibleResidentChunks,
                    streamingResidentChunks,
                    maxResidentSectionSnapshots,
                    primitivePayloadBytes,
                    classification,
                    overCapacityEvictionPasses,
                    evictedResidentSections,
                    blockedEvictionPasses,
                    lastBlockedEviction
            );
        }
    }

    public void updateResidentSectionPins(Set<SectionKey> visibleSectionKeys) {
        Objects.requireNonNull(visibleSectionKeys, "visibleSectionKeys");
        synchronized (lock) {
            Set<ChunkKey> visibleChunkKeys = new HashSet<>();
            for (SectionKey visibleSectionKey : visibleSectionKeys) {
                visibleChunkKeys.add(visibleSectionKey.chunkKey());
            }
            visibleResidentChunks = Set.copyOf(visibleChunkKeys);
            evictNonResidentSourcesLocked();
        }
    }

    public void updateResidentChunkPins(Set<ChunkKey> residentChunkKeys) {
        Objects.requireNonNull(residentChunkKeys, "residentChunkKeys");
        synchronized (lock) {
            streamingResidentChunks = Set.copyOf(residentChunkKeys);
            evictNonResidentSourcesLocked();
        }
    }

    int residentSectionCount() {
        synchronized (lock) {
            return sectionSnapshots.size();
        }
    }

    boolean hasResidentSection(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            return sectionSnapshots.containsKey(key);
        }
    }

    /**
     * Returns the latest renderer-owned generation for deferred worker submission.
     * The pending scheduler stores only section identity and ordering metadata, so
     * this lookup prevents a second long-lived copy of every 16x16x16 voxel payload.
     */
    public SectionVoxelSnapshot snapshotResidentSection(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            return sectionSnapshots.get(key);
        }
    }

    /**
     * Indicates whether a chunk still owns any renderer source after bounded LRU
     * eviction. Packet history alone is insufficient to reuse a source generation.
     */
    public boolean hasResidentChunkSource(ChunkKey chunkKey) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        synchronized (lock) {
            for (SectionKey key : sectionSnapshots.keySet()) {
                if (chunkKey.equals(key.chunkKey())) {
                    return true;
                }
            }
            return false;
        }
    }

    public SectionNeighborhood snapshotSectionNeighborhood(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            Map<SectionKey, SectionVoxelSnapshot> neighbors = new HashMap<>();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        SectionKey neighborKey = new SectionKey(key.x() + dx, key.y() + dy, key.z() + dz);
                        SectionVoxelSnapshot snapshot = sectionSnapshots.get(neighborKey);
                        if (snapshot != null) {
                            neighbors.put(neighborKey, snapshot);
                        }
                    }
                }
            }
            return SectionNeighborhood.fromSnapshots(key, neighbors);
        }
    }

    public Map<FaceDirection, SectionVoxelSnapshot> snapshotNeighborSections(SectionKey key) {
        return faceNeighbors(snapshotSectionNeighborhood(key));
    }

    public SceneUpdateBatch drainPendingUpdates() {
        synchronized (lock) {
            SceneUpdateBatch batch = batchLocked();
            dirtySections.clear();
            dirtyChunks.clear();
            removedSections.clear();
            unloadedChunks.clear();
            sectionSourceFlags.clear();
            fullResyncRequested = false;
            pendingSourceFlags = 0;
            return batch;
        }
    }

    public void clear() {
        synchronized (lock) {
            dirtySections.clear();
            dirtyChunks.clear();
            removedSections.clear();
            unloadedChunks.clear();
            sectionSnapshots.clear();
            sectionSourceFlags.clear();
            visibleResidentChunks = Set.of();
            streamingResidentChunks = Set.of();
            fullResyncRequested = false;
            pendingSourceFlags = 0;
            lastBlockedEviction = EvictionClassification.empty();
        }
    }

    public String summary() {
        return snapshotPendingUpdates().summary();
    }

    private void markSectionDirtyLocked(int sectionX, int sectionY, int sectionZ, int sourceFlags) {
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        ChunkKey chunkKey = key.chunkKey();
        sectionDirtyMarks++;
        pendingSourceFlags |= sourceFlags;
        if (unloadedChunks.contains(chunkKey)) {
            return;
        }
        dirtySections.add(key);
        dirtyChunks.add(chunkKey);
        mergeSectionSourceFlags(key, sourceFlags);
    }

    private boolean replaceSectionSnapshotLocked(SectionVoxelSnapshot snapshot, int sourceFlags) {
        return replaceSectionSnapshotLocked(snapshot, sourceFlags, true, null, true);
    }

    private boolean replaceSectionSnapshotLocked(
            SectionVoxelSnapshot snapshot,
            int sourceFlags,
            boolean markNeighborsImmediately,
            Set<SectionKey> deferredNeighborDirtySources,
            boolean evictAfterReplace
    ) {
        SectionKey key = snapshot.key();
        ChunkKey chunkKey = key.chunkKey();
        if (unloadedChunks.contains(chunkKey)) {
            return false;
        }
        SectionVoxelSnapshot previous = sectionSnapshots.get(key);
        if (previous != null && previous.hasSameVoxelContent(snapshot)) {
            return false;
        }
        int effectiveSourceFlags = SceneUpdateBatch.sourceFlagsForDirectContent(sourceFlags);
        boolean materialOnly = previous != null && previous.hasSameGeometryContent(snapshot);
        if (materialOnly) {
            effectiveSourceFlags = SceneUpdateBatch.sourceFlagsForMaterialOnly(effectiveSourceFlags);
        }
        pendingSourceFlags |= effectiveSourceFlags;
        sectionSnapshots.put(key, snapshot);
        dirtySections.add(key);
        dirtyChunks.add(chunkKey);
        removedSections.remove(key);
        mergeSectionSourceFlags(key, effectiveSourceFlags);
        if (!materialOnly) {
            if (markNeighborsImmediately) {
                markExistingNeighborSectionsDirtyLocked(key, sourceFlags);
            } else {
                Objects.requireNonNull(deferredNeighborDirtySources, "deferredNeighborDirtySources").add(key);
            }
        }
        if (evictAfterReplace) {
            evictNonResidentSourcesLocked();
        }
        return true;
    }

    private void evictNonResidentSourcesLocked() {
        if (sectionSnapshots.size() > maxResidentSectionSnapshots) {
            overCapacityEvictionPasses++;
        }
        while (sectionSnapshots.size() > maxResidentSectionSnapshots) {
            boolean evicted = false;
            Iterator<Map.Entry<SectionKey, SectionVoxelSnapshot>> iterator = sectionSnapshots.entrySet().iterator();
            while (iterator.hasNext()) {
                SectionKey key = iterator.next().getKey();
                if (visibleResidentChunks.contains(key.chunkKey())
                        || streamingResidentChunks.contains(key.chunkKey())) {
                    continue;
                }
                iterator.remove();
                dirtySections.remove(key);
                sectionSourceFlags.remove(key);
                if (!unloadedChunks.contains(key.chunkKey())) {
                    removedSections.add(key);
                    dirtyChunks.add(key.chunkKey());
                    pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForChunkStreaming();
                    sectionSnapshotRemovals++;
                }
                evicted = true;
                evictedResidentSections++;
                break;
            }
            if (!evicted) {
                blockedEvictionPasses++;
                lastBlockedEviction = classifyEvictionOwnershipLocked();
                return;
            }
        }
    }

    private EvictionClassification classifyEvictionOwnershipLocked() {
        int evictable = 0;
        int visibleOnly = 0;
        int streamingOnly = 0;
        int both = 0;
        for (SectionKey key : sectionSnapshots.keySet()) {
            boolean visible = visibleResidentChunks.contains(key.chunkKey());
            boolean streaming = streamingResidentChunks.contains(key.chunkKey());
            if (visible && streaming) {
                both++;
            } else if (visible) {
                visibleOnly++;
            } else if (streaming) {
                streamingOnly++;
            } else {
                evictable++;
            }
        }
        return new EvictionClassification(evictable, visibleOnly, streamingOnly, both);
    }

    public record OwnershipSnapshot(
            Set<SectionKey> residentSectionKeys,
            Set<ChunkKey> visibleChunkPins,
            Set<ChunkKey> streamingChunkPins,
            int sectionCapacity,
            long primitivePayloadBytes,
            EvictionClassification currentClassification,
            long overCapacityEvictionPasses,
            long evictedSections,
            long blockedEvictionPasses,
            EvictionClassification lastBlockedClassification
    ) {
        public OwnershipSnapshot {
            residentSectionKeys = Set.copyOf(Objects.requireNonNull(residentSectionKeys, "residentSectionKeys"));
            visibleChunkPins = Set.copyOf(Objects.requireNonNull(visibleChunkPins, "visibleChunkPins"));
            streamingChunkPins = Set.copyOf(Objects.requireNonNull(streamingChunkPins, "streamingChunkPins"));
            currentClassification = Objects.requireNonNull(currentClassification, "currentClassification");
            lastBlockedClassification = Objects.requireNonNull(lastBlockedClassification, "lastBlockedClassification");
            if (sectionCapacity <= 0 || primitivePayloadBytes < 0L || overCapacityEvictionPasses < 0L
                    || evictedSections < 0L || blockedEvictionPasses < 0L) {
                throw new IllegalArgumentException("scene ownership values must be valid");
            }
            if (currentClassification.totalSections() != residentSectionKeys.size()) {
                throw new IllegalArgumentException("scene ownership classification must cover every resident section");
            }
        }

        public int overCapacitySections() {
            return Math.max(0, residentSectionKeys.size() - sectionCapacity);
        }

        public String asLogFragment() {
            return "sceneOwnership{residentSections=" + residentSectionKeys.size()
                    + "/" + sectionCapacity
                    + ", payloadBytes=" + primitivePayloadBytes
                    + ", visiblePins=" + visibleChunkPins.size()
                    + ", streamingPins=" + streamingChunkPins.size()
                    + ", pinOverlap=" + intersectionSize(visibleChunkPins, streamingChunkPins)
                    + ", overCapacitySections=" + overCapacitySections()
                    + ", current=" + currentClassification.asLogFragment()
                    + ", evictionPasses=" + overCapacityEvictionPasses
                    + ", evicted=" + evictedSections
                    + ", blocked=" + blockedEvictionPasses
                    + ", lastBlocked=" + lastBlockedClassification.asLogFragment()
                    + "}";
        }

        private static int intersectionSize(Set<ChunkKey> left, Set<ChunkKey> right) {
            Set<ChunkKey> smaller = left.size() <= right.size() ? left : right;
            Set<ChunkKey> larger = smaller == left ? right : left;
            int matches = 0;
            for (ChunkKey key : smaller) {
                if (larger.contains(key)) {
                    matches++;
                }
            }
            return matches;
        }
    }

    public record EvictionClassification(int evictable, int visibleOnly, int streamingOnly, int bothPinned) {
        public EvictionClassification {
            if (evictable < 0 || visibleOnly < 0 || streamingOnly < 0 || bothPinned < 0) {
                throw new IllegalArgumentException("eviction ownership counts must not be negative");
            }
        }

        static EvictionClassification empty() {
            return new EvictionClassification(0, 0, 0, 0);
        }

        public int totalSections() {
            return evictable + visibleOnly + streamingOnly + bothPinned;
        }

        public String asLogFragment() {
            return "evictable:" + evictable
                    + ",visibleOnly:" + visibleOnly
                    + ",streamingOnly:" + streamingOnly
                    + ",both:" + bothPinned;
        }
    }

    private void removeSectionSnapshotLocked(SectionKey key, int sourceFlags) {
        ChunkKey chunkKey = key.chunkKey();
        pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForRemoval(sourceFlags);
        if (unloadedChunks.contains(chunkKey)) {
            return;
        }
        dirtySections.remove(key);
        if (sectionSnapshots.remove(key) != null) {
            removedSections.add(key);
            dirtyChunks.add(chunkKey);
            mergeSectionSourceFlags(key, SceneUpdateBatch.sourceFlagsForRemoval(sourceFlags));
            sectionSnapshotRemovals++;
            markExistingNeighborSectionsDirtyLocked(key, sourceFlags);
        }
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey) {
        return removeChunkSectionsLocked(chunkKey, Set.of(), 0);
    }

    private int removeStaleChunkSectionsLocked(
            ChunkKey chunkKey,
            Set<SectionKey> retainedSections,
            int sourceFlags
    ) {
        return removeChunkSectionsLocked(chunkKey, retainedSections, sourceFlags);
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey, int sourceFlags) {
        return removeChunkSectionsLocked(chunkKey, Set.of(), sourceFlags);
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey, Set<SectionKey> retainedSections, int sourceFlags) {
        return removeChunkSectionsLocked(chunkKey, retainedSections, sourceFlags, true, null);
    }

    private int removeChunkSectionsLocked(
            ChunkKey chunkKey,
            Set<SectionKey> retainedSections,
            int sourceFlags,
            boolean markNeighborsImmediately,
            Set<SectionKey> deferredNeighborDirtySources
    ) {
        int removedCount = 0;
        List<SectionKey> removedKeys = new ArrayList<>();
        Iterator<Map.Entry<SectionKey, SectionVoxelSnapshot>> iterator = sectionSnapshots.entrySet().iterator();
        while (iterator.hasNext()) {
            SectionKey sectionKey = iterator.next().getKey();
            if (!sectionKey.chunkKey().equals(chunkKey) || retainedSections.contains(sectionKey)) {
                continue;
            }
            iterator.remove();
            dirtySections.remove(sectionKey);
            removedSections.add(sectionKey);
            mergeSectionSourceFlags(sectionKey, SceneUpdateBatch.sourceFlagsForRemoval(sourceFlags));
            removedKeys.add(sectionKey);
            removedCount++;
        }
        if (removedCount > 0) {
            pendingSourceFlags |= SceneUpdateBatch.sourceFlagsForRemoval(sourceFlags);
        }
        if (markNeighborsImmediately) {
            for (SectionKey removedKey : removedKeys) {
                markExistingNeighborSectionsDirtyLocked(removedKey, sourceFlags);
            }
        } else if (!removedKeys.isEmpty()) {
            Objects.requireNonNull(deferredNeighborDirtySources, "deferredNeighborDirtySources").addAll(removedKeys);
        }
        return removedCount;
    }

    private void markExistingNeighborSectionsDirtyLocked(SectionKey key, int sourceFlags) {
        int neighborSourceFlags = SceneUpdateBatch.sourceFlagsForNeighborDependency(sourceFlags);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    SectionKey neighborKey = new SectionKey(key.x() + dx, key.y() + dy, key.z() + dz);
                    if (sectionSnapshots.containsKey(neighborKey)) {
                        dirtySections.add(neighborKey);
                        dirtyChunks.add(neighborKey.chunkKey());
                        pendingSourceFlags |= neighborSourceFlags;
                        mergeSectionSourceFlags(neighborKey, neighborSourceFlags);
                    }
                }
            }
        }
    }

    private void removeDirtySectionsLocked(ChunkKey chunkKey) {
        Iterator<SectionKey> iterator = dirtySections.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().chunkKey().equals(chunkKey)) {
                iterator.remove();
            }
        }
    }

    private void mergeSectionSourceFlags(SectionKey key, int sourceFlags) {
        int sanitized = sanitizeSourceFlags(sourceFlags);
        if (sanitized == 0) {
            return;
        }
        sectionSourceFlags.merge(key, sanitized, (left, right) -> sanitizeSourceFlags(left | right));
    }

    private SceneUpdateBatch batchLocked() {
        Map<SectionKey, SectionVoxelSnapshot> changedSnapshots = new HashMap<>();
        Map<SectionKey, Integer> changedSourceFlags = new HashMap<>();
        for (SectionKey key : dirtySections) {
            SectionVoxelSnapshot snapshot = sectionSnapshots.get(key);
            if (snapshot != null) {
                changedSnapshots.put(key, snapshot);
            }
            int sourceFlags = sectionSourceFlags.getOrDefault(key, 0);
            if (sourceFlags != 0) {
                changedSourceFlags.put(key, sourceFlags);
            }
        }
        for (SectionKey key : removedSections) {
            int sourceFlags = sectionSourceFlags.getOrDefault(key, 0);
            if (sourceFlags != 0) {
                changedSourceFlags.put(key, sourceFlags);
            }
        }

        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                removedSections,
                unloadedChunks,
                changedSnapshots,
                fullResyncRequested,
                sectionDirtyMarks,
                blockMutationMarks,
                chunkPacketReplacementMarks,
                chunkSnapshotReplacements,
                chunkUnloadMarks,
                sectionSnapshotRemovals,
                fullResyncRequests,
                pendingSourceFlags,
                changedSourceFlags
        );
    }

    private static int sanitizeSourceFlags(int sourceFlags) {
        return sourceFlags
                & (SceneUpdateBatch.SOURCE_RENDER_DIRTY
                | SceneUpdateBatch.SOURCE_BLOCK_MUTATION
                | SceneUpdateBatch.SOURCE_CHUNK_STREAMING
                | SceneUpdateBatch.SOURCE_SECTION_REMOVAL
                | SceneUpdateBatch.SOURCE_FULL_RESYNC
                | SceneUpdateBatch.SOURCE_MATERIAL_ONLY
                | SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY
                | SceneUpdateBatch.SOURCE_DIRECT_CONTENT);
    }

    private static Map<FaceDirection, SectionVoxelSnapshot> faceNeighbors(SectionNeighborhood neighborhood) {
        Map<FaceDirection, SectionVoxelSnapshot> neighbors = new HashMap<>();
        SectionKey center = neighborhood.centerKey();
        for (FaceDirection direction : FaceDirection.values()) {
            SectionVoxelSnapshot snapshot = neighborhood.snapshots().get(new SectionKey(
                    center.x() + direction.stepX(),
                    center.y() + direction.stepY(),
                    center.z() + direction.stepZ()
            ));
            if (snapshot != null) {
                neighbors.put(direction, snapshot);
            }
        }
        return Map.copyOf(neighbors);
    }

    private static long axisLength(int minInclusive, int maxInclusive) {
        return (long) maxInclusive - minInclusive + 1L;
    }

    private static boolean sectionRangeExceedsExpansionLimit(int minX, int minY, int minZ,
                                                            int maxX, int maxY, int maxZ) {
        long xLength = axisLength(minX, maxX);
        long yLength = axisLength(minY, maxY);
        long zLength = axisLength(minZ, maxZ);

        if (xLength > MAX_SECTION_RANGE_EXPANSION) {
            return true;
        }
        if (yLength > MAX_SECTION_RANGE_EXPANSION / xLength) {
            return true;
        }
        long xyLength = xLength * yLength;
        return zLength > MAX_SECTION_RANGE_EXPANSION / xyLength;
    }

    private static long cappedSectionRangeVolume(int minX, int minY, int minZ,
                                                 int maxX, int maxY, int maxZ) {
        long xLength = axisLength(minX, maxX);
        long yLength = axisLength(minY, maxY);
        long zLength = axisLength(minZ, maxZ);
        if (xLength > MAX_SECTION_RANGE_EXPANSION) {
            return MAX_SECTION_RANGE_EXPANSION;
        }
        long xy = xLength * Math.min(yLength, Math.max(1L, MAX_SECTION_RANGE_EXPANSION / xLength));
        if (xy >= MAX_SECTION_RANGE_EXPANSION) {
            return MAX_SECTION_RANGE_EXPANSION;
        }
        return Math.min(MAX_SECTION_RANGE_EXPANSION, xy * zLength);
    }

    private static boolean rebuildOnRenderDirtyEnabled() {
        return Boolean.getBoolean(REBUILD_ON_RENDER_DIRTY_PROPERTY);
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
