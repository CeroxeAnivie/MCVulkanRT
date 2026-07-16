package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SectionMeshCache {
    private final Object lock = new Object();
    private final SectionMeshBuilder builder;
    private final SceneCacheBudget budget;
    private final Map<SectionKey, SectionTriangleMesh> sections = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<SectionKey> knownRenderableSections = new LinkedHashSet<>();
    /*
     * A built zero-triangle mesh is a completed topology result, not missing
     * work. Keep that fact after CPU staging eviction/transfer so generation
     * admission can omit the section from TLAS membership without rebuilding it.
     */
    private final Set<SectionKey> knownResolvedSections = new LinkedHashSet<>();
    /* Lazily frozen once per consumed topology revision, coalescing producer batches. */
    private RenderableSectionsSnapshot publishedRenderableSections =
            new RenderableSectionsSnapshot(0L, Set.of(), Set.of());
    private long appliedBatches;
    private long builtSections;
    private long removedSections;
    private long evictedSections;
    private long totalTrianglesBuilt;
    private long totalEstimatedBytes;
    private long cachedEstimatedBytes;
    private long peakCachedEstimatedBytes;
    private long fullResyncClears;
    private long knownTopologyRevision;
    private int cachedRenderableSectionCount;

    public SectionMeshCache() {
        this(new SectionMeshBuilder(), SceneCacheBudget.DEFAULT);
    }

    public SectionMeshCache(SectionMeshBuilder builder) {
        this(builder, SceneCacheBudget.DEFAULT);
    }

    public SectionMeshCache(SectionMeshBuilder builder, SceneCacheBudget budget) {
        this.builder = Objects.requireNonNull(builder, "builder");
        this.budget = Objects.requireNonNull(budget, "budget");
    }

    public ApplyResult apply(
            Map<SectionKey, SectionGeometrySnapshot> geometrySections,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(geometrySections, "geometrySections");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        Map<SectionKey, SectionTriangleMesh> builtMeshesInBatch = new LinkedHashMap<>();
        for (SectionGeometrySnapshot geometry : geometrySections.values()) {
            SectionTriangleMesh mesh = builder.build(geometry);
            builtMeshesInBatch.put(mesh.key(), mesh);
        }
        return applyPrepared(builtMeshesInBatch, removedSectionKeys, fullResyncRequested);
    }

    public ApplyResult applyPrepared(
            Map<SectionKey, SectionTriangleMesh> builtMeshesInBatch,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(builtMeshesInBatch, "builtMeshesInBatch");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        for (Map.Entry<SectionKey, SectionTriangleMesh> entry : builtMeshesInBatch.entrySet()) {
            if (!entry.getKey().equals(entry.getValue().key())) {
                throw new IllegalArgumentException("builtMeshesInBatch key must match mesh key");
            }
        }

        int builtInBatch = 0;
        int removedInBatch = 0;
        int evictedInBatch = 0;
        int trianglesInBatch = 0;
        long estimatedBytesInBatch = 0L;
        synchronized (lock) {
            if (fullResyncRequested) {
                sections.clear();
                knownTopologyRevision++;
                knownRenderableSections.clear();
                knownResolvedSections.clear();
                cachedEstimatedBytes = 0L;
                cachedRenderableSectionCount = 0;
                fullResyncClears++;
            } else {
                removedInBatch = removeSections(removedSectionKeys);
            }

            for (Map.Entry<SectionKey, SectionTriangleMesh> entry : builtMeshesInBatch.entrySet()) {
                SectionTriangleMesh mesh = entry.getValue();
                replaceSection(entry.getKey(), mesh);
                builtInBatch++;
                trianglesInBatch += mesh.triangleCount();
                estimatedBytesInBatch += mesh.estimatedBytes();
            }
            evictedInBatch = evictUntilWithinBudget(builtMeshesInBatch.keySet());

            if (fullResyncRequested || !builtMeshesInBatch.isEmpty() || !removedSectionKeys.isEmpty()) {
                appliedBatches++;
            }
            builtSections += builtInBatch;
            removedSections += removedInBatch;
            totalTrianglesBuilt += trianglesInBatch;
            totalEstimatedBytes += estimatedBytesInBatch;
            return new ApplyResult(
                    appliedBatches,
                    builtInBatch,
                    removedInBatch,
                    trianglesInBatch,
                    estimatedBytesInBatch,
                    sections.size(),
                    knownRenderableSections.size(),
                    removedSections,
                    evictedInBatch,
                    evictedSections,
                    cachedEstimatedBytes,
                    peakCachedEstimatedBytes,
                    budget.meshBytes(),
                    cachedEstimatedBytes > budget.meshBytes(),
                    totalTrianglesBuilt,
                    totalEstimatedBytes,
                    fullResyncClears,
                    builtMeshesInBatch
            );
        }
    }

    public SectionTriangleMesh snapshot(SectionKey key) {
        synchronized (lock) {
            return sections.get(key);
        }
    }

    public long knownTopologyRevision() {
        synchronized (lock) {
            return knownTopologyRevision;
        }
    }

    public RenderableSectionsSnapshot snapshotKnownRenderableSections() {
        synchronized (lock) {
            if (publishedRenderableSections.revision() != knownTopologyRevision) {
                publishRenderableSections();
            }
            return publishedRenderableSections;
        }
    }

    public Set<SectionKey> snapshotCachedSectionKeys() {
        synchronized (lock) {
            return Set.copyOf(sections.keySet());
        }
    }

    /**
     * Releases CPU geometry after native exact-BLAS ownership is observable.
     * The renderable-key ledger intentionally remains: it records that the
     * section has a valid renderer representation, while RendererCore uses
     * native ownership (rather than this cache) to decide whether a rebuild is
     * required after eviction or device loss.
     */
    public int releaseTransferredToRt(Set<SectionKey> activeSectionKeys) {
        Objects.requireNonNull(activeSectionKeys, "activeSectionKeys");
        if (activeSectionKeys.isEmpty()) {
            return 0;
        }
        synchronized (lock) {
            int released = 0;
            for (SectionKey key : activeSectionKeys) {
                SectionTriangleMesh removed = sections.remove(key);
                if (removed != null) {
                    cachedEstimatedBytes = Math.max(0L, cachedEstimatedBytes - removed.estimatedBytes());
                    if (removed.triangleCount() > 0) {
                        cachedRenderableSectionCount--;
                    }
                    released++;
                }
            }
            return released;
        }
    }

    public BackfillBatch snapshotRenderableBackfill(
            Set<SectionKey> excludedSectionKeys,
            int maxSections,
            long maxEstimatedBytes
    ) {
        return snapshotRenderableBackfill(excludedSectionKeys, Set.of(), maxSections, maxEstimatedBytes);
    }

    public BackfillBatch snapshotRenderableBackfill(
            Set<SectionKey> excludedSectionKeys,
            Set<SectionKey> eligibleSectionKeys,
            int maxSections,
            long maxEstimatedBytes
    ) {
        Objects.requireNonNull(excludedSectionKeys, "excludedSectionKeys");
        Objects.requireNonNull(eligibleSectionKeys, "eligibleSectionKeys");
        if (maxSections <= 0) {
            throw new IllegalArgumentException("maxSections must be positive");
        }
        if (maxEstimatedBytes <= 0L) {
            throw new IllegalArgumentException("maxEstimatedBytes must be positive");
        }

        Set<SectionKey> excluded = Set.copyOf(excludedSectionKeys);
        Set<SectionKey> eligible = Set.copyOf(eligibleSectionKeys);
        synchronized (lock) {
            Map<SectionKey, SectionTriangleMesh> selected = new LinkedHashMap<>();
            int trianglesInBatch = 0;
            long estimatedBytesInBatch = 0L;
            /*
             * RT backfill only needs renderable meshes. Iterating the full LRU
             * map repeatedly makes stable worlds pay for empty and stale staging
             * entries every frame. Keep the authority in the mesh map, but drive
             * the scan from the compact renderable-key set.
             */
            for (SectionKey key : knownRenderableSections) {
                if (excluded.contains(key)) {
                    continue;
                }
                if (!eligible.isEmpty() && !eligible.contains(key)) {
                    continue;
                }

                SectionTriangleMesh mesh = sections.get(key);
                if (mesh == null || mesh.triangleCount() <= 0) {
                    continue;
                }

                long meshBytes = mesh.estimatedBytes();
                if (!selected.isEmpty()
                        && (selected.size() >= maxSections
                        || estimatedBytesInBatch + meshBytes > maxEstimatedBytes)) {
                    break;
                }

                selected.put(key, mesh);
                trianglesInBatch += mesh.triangleCount();
                estimatedBytesInBatch += meshBytes;
                if (selected.size() >= maxSections || estimatedBytesInBatch >= maxEstimatedBytes) {
                    break;
                }
            }
            return new BackfillBatch(selected, trianglesInBatch, estimatedBytesInBatch, summaryLocked());
        }
    }

    public Summary summary() {
        synchronized (lock) {
            return summaryLocked();
        }
    }

    private void replaceSection(SectionKey key, SectionTriangleMesh mesh) {
        SectionTriangleMesh previous = sections.put(key, mesh);
        if (previous != null) {
            cachedEstimatedBytes -= previous.estimatedBytes();
        }
        boolean wasRenderable = knownRenderableSections.contains(key);
        boolean isRenderable = mesh.triangleCount() > 0;
        boolean wasCachedRenderable = previous != null && previous.triangleCount() > 0;
        if (wasCachedRenderable != isRenderable) {
            cachedRenderableSectionCount += isRenderable ? 1 : -1;
        }
        boolean topologyChanged = knownResolvedSections.add(key);
        if (isRenderable) {
            knownRenderableSections.add(key);
        } else {
            knownRenderableSections.remove(key);
        }
        if (wasRenderable != isRenderable) {
            topologyChanged = true;
        }
        if (topologyChanged) {
            knownTopologyRevision++;
        }
        cachedEstimatedBytes += mesh.estimatedBytes();
        peakCachedEstimatedBytes = Math.max(peakCachedEstimatedBytes, cachedEstimatedBytes);
    }

    private int removeSections(Set<SectionKey> removedSectionKeys) {
        int removedInBatch = 0;
        boolean topologyChanged = false;
        for (SectionKey key : removedSectionKeys) {
            SectionTriangleMesh removed = sections.remove(key);
            if (removed != null) {
                cachedEstimatedBytes -= removed.estimatedBytes();
                if (removed.triangleCount() > 0) {
                    cachedRenderableSectionCount--;
                }
                removedInBatch++;
            }
            topologyChanged |= knownRenderableSections.remove(key);
            topologyChanged |= knownResolvedSections.remove(key);
        }
        if (topologyChanged) {
            knownTopologyRevision++;
        }
        return removedInBatch;
    }

    private void publishRenderableSections() {
        publishedRenderableSections = new RenderableSectionsSnapshot(
                knownTopologyRevision,
                Set.copyOf(knownRenderableSections),
                Set.copyOf(knownResolvedSections)
        );
    }

    private int evictUntilWithinBudget(Set<SectionKey> protectedKeys) {
        int evictedInBatch = 0;
        while (cachedEstimatedBytes > budget.meshBytes()) {
            boolean evicted = false;
            var iterator = sections.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<SectionKey, SectionTriangleMesh> entry = iterator.next();
                if (protectedKeys.contains(entry.getKey())) {
                    continue;
                }
                // Renderable CPU meshes are the only authoritative RT backfill source;
                // evicting them makes coverage look complete while TLAS instances are missing.
                if (entry.getValue().triangleCount() > 0) {
                    continue;
                }
                SectionTriangleMesh removed = entry.getValue();
                iterator.remove();
                cachedEstimatedBytes -= removed.estimatedBytes();
                evictedInBatch++;
                evicted = true;
                break;
            }
            if (!evicted) {
                break;
            }
        }
        evictedSections += evictedInBatch;
        return evictedInBatch;
    }

    private Summary summaryLocked() {
        return new Summary(
                sections.size(),
                cachedRenderableSectionCount,
                knownRenderableSections.size(),
                appliedBatches,
                builtSections,
                removedSections,
                evictedSections,
                cachedEstimatedBytes,
                peakCachedEstimatedBytes,
                budget.meshBytes(),
                cachedEstimatedBytes > budget.meshBytes(),
                totalTrianglesBuilt,
                totalEstimatedBytes,
                fullResyncClears
        );
    }

    public record BackfillBatch(
            Map<SectionKey, SectionTriangleMesh> meshes,
            int trianglesInBatch,
            long estimatedBytesInBatch,
            Summary cacheSummary
    ) {
        public BackfillBatch {
            meshes = Map.copyOf(Objects.requireNonNull(meshes, "meshes"));
            cacheSummary = Objects.requireNonNull(cacheSummary, "cacheSummary");
            if (trianglesInBatch < 0) {
                throw new IllegalArgumentException("trianglesInBatch must not be negative");
            }
            if (estimatedBytesInBatch < 0L) {
                throw new IllegalArgumentException("estimatedBytesInBatch must not be negative");
            }
            for (Map.Entry<SectionKey, SectionTriangleMesh> entry : meshes.entrySet()) {
                if (!entry.getKey().equals(entry.getValue().key())) {
                    throw new IllegalArgumentException("backfill mesh key must match mesh payload key");
                }
            }
        }

        public boolean isEmpty() {
            return meshes.isEmpty();
        }
    }

    /** One immutable topology publication: renderable is always a subset of resolved. */
    public record RenderableSectionsSnapshot(
            long revision,
            Set<SectionKey> sectionKeys,
            Set<SectionKey> resolvedSectionKeys
    ) {
        public RenderableSectionsSnapshot {
            if (revision < 0L) {
                throw new IllegalArgumentException("renderable section revision must not be negative");
            }
            sectionKeys = Set.copyOf(Objects.requireNonNull(sectionKeys, "sectionKeys"));
            resolvedSectionKeys = Set.copyOf(Objects.requireNonNull(resolvedSectionKeys, "resolvedSectionKeys"));
            if (!resolvedSectionKeys.containsAll(sectionKeys)) {
                throw new IllegalArgumentException("renderable sections must be resolved");
            }
        }
    }

    public record ApplyResult(
            long appliedBatches,
            int builtInBatch,
            int removedInBatch,
            int trianglesInBatch,
            long estimatedBytesInBatch,
            int cachedSections,
            int knownRenderableSections,
            long totalRemovedSections,
            int evictedInBatch,
            long totalEvictedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears,
            Map<SectionKey, SectionTriangleMesh> builtMeshes
    ) {
        public ApplyResult {
            builtMeshes = Map.copyOf(Objects.requireNonNull(builtMeshes, "builtMeshes"));
        }
    }

    public record Summary(
            int cachedSections,
            int cachedRenderableSections,
            int knownRenderableSections,
            long appliedBatches,
            long builtSections,
            long totalRemovedSections,
            long totalEvictedSections,
            long cachedEstimatedBytes,
            long peakCachedEstimatedBytes,
            long budgetBytes,
            boolean overBudget,
            long totalTrianglesBuilt,
            long totalEstimatedBytes,
            long fullResyncClears
    ) {
        public Summary {
            if (cachedSections < 0) {
                throw new IllegalArgumentException("cachedSections must not be negative");
            }
            if (cachedRenderableSections < 0 || cachedRenderableSections > cachedSections) {
                throw new IllegalArgumentException("cachedRenderableSections must be in range 0..cachedSections");
            }
            if (knownRenderableSections < 0) {
                throw new IllegalArgumentException("knownRenderableSections must not be negative");
            }
        }

        public String asLogFragment() {
            return "meshCachedSections=" + cachedSections
                    + ", meshCachedRenderableSections=" + cachedRenderableSections
                    + ", meshKnownRenderableSections=" + knownRenderableSections
                    + ", meshAppliedBatches=" + appliedBatches
                    + ", meshBuiltSections=" + builtSections
                    + ", meshRemovedSections=" + totalRemovedSections
                    + ", meshEvictedSections=" + totalEvictedSections
                    + ", meshCachedBytes=" + cachedEstimatedBytes
                    + ", meshPeakBytes=" + peakCachedEstimatedBytes
                    + ", meshBudgetBytes=" + budgetBytes
                    + ", meshOverBudget=" + overBudget
                    + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                    + ", totalEstimatedBytes=" + totalEstimatedBytes
                    + ", meshFullResyncClears=" + fullResyncClears;
        }
    }
}
