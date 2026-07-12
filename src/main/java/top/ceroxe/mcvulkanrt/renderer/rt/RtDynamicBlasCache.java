package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * BLAS cache for renderer-owned dynamic geometry.
 *
 * <p>The UE-style rule mirrored here is that dynamic scene facts are gathered
 * for a frame, converted into renderer-owned geometry, and then added to the RT
 * scene as real instances. This cache deliberately tracks revision lifetimes so
 * a completed TLAS or pending frame can keep referencing the old dynamic BLAS
 * until the world TLAS cache says it is no longer protected.</p>
 */
final class RtDynamicBlasCache implements AutoCloseable {
    private static final int MAX_CACHED_ASSET_BLASES = 1024;
    private static final int MAX_PENDING_ASSET_BUILDS = 16;

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final List<RetiredDynamicBlas> retiredDynamicBlases = new ArrayList<>();
    private final Map<Long, AssetBlasEntry> assetBlases = new HashMap<>();
    private final AssetBuildQueue queuedAssetBuilds = new AssetBuildQueue();
    private RtAccelerationStructure dynamicBlas;
    private RtSceneMaterialTable.SectionMaterial dynamicMaterial;
    private PendingDynamicBlasBuild pendingBuild;
    private final LinkedHashMap<Long, PendingAssetBlasBuild> pendingAssetBuilds = new LinkedHashMap<>();
    private List<DynamicRenderScene.DynamicPrimitive> activeMeshInstances = List.of();
    private DynamicRenderScene activeScene = DynamicRenderScene.empty();
    /*
     * Instance revision advances for transform/material/layout changes and drives
     * TLAS refreshes. Geometry revision advances only when a BLAS address can
     * change. Keeping these lanes separate is the GPUScene ownership boundary:
     * an animated ModelPart must never invalidate an otherwise usable BLAS.
     */
    private long revision;
    private long topologyRevision;
    private long geometryRevision;
    private long latestObservedSceneRevision;
    private long latestObservedLegacySceneRevision;
    private long activeLegacyMeshRevision;
    private long submittedBuilds;
    private long completedBuilds;
    private long buildPollsNotReady;
    private long closeWaits;
    private long discardedCompletedBuilds;
    private long clears;
    private long primitiveCount;
    private long faceCount;
    private long triangleCount;
    private long legacyPrimitiveCount;
    private long legacyFaceCount;
    private long legacyTriangleCount;
    private long totalTrianglesBuilt;
    private long dynamicBlasBytes;
    private long retiredDynamicBlasBytes;
    private long peakRetiredDynamicBlasBytes;
    private long lastBuildLatencyMillis;
    private long maxBuildLatencyMillis;
    private boolean closed;

    RtDynamicBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
    }

    synchronized boolean acceptDynamicScene(DynamicRenderScene scene) {
        Objects.requireNonNull(scene, "scene");
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        if (!scene.hasSceneUpdate()) {
            return false;
        }
        latestObservedSceneRevision = Math.max(latestObservedSceneRevision, scene.revision());
        activeScene = scene;

        boolean changed = updateMeshInstances(scene);

        RtDynamicTriangleMesh mesh = null;
        latestObservedLegacySceneRevision = Math.max(latestObservedLegacySceneRevision, scene.revision());
        if (mesh == null) {
            changed |= clearLegacyDynamicGeometry(scene.revision());
            submitNextAssetBuild();
            return changed;
        }
        long pendingLegacyMeshRevision = pendingBuild == null ? -1L : pendingBuild.mesh().revision();
        if (!shouldSubmitLegacyBuild(
                mesh.revision(),
                activeLegacyMeshRevision,
                pendingLegacyMeshRevision
        )) {
            submitNextAssetBuild();
            return changed;
        }
        replacePendingBuild(null);
        RtAccelerationStructure.DynamicBlasBuildSubmission submission =
                RtAccelerationStructure.submitDynamicBlasAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        mesh
                );
        pendingBuild = new PendingDynamicBlasBuild(submission, mesh);
        submittedBuilds++;
        submitNextAssetBuild();
        return true;
    }

    synchronized void processFrameBudget() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        processLegacyBuild();
        processAssetBuild();
        submitNextAssetBuild();
    }

    private boolean updateMeshInstances(DynamicRenderScene scene) {
        ArrayList<DynamicRenderScene.DynamicPrimitive> instances = new ArrayList<>();
        Map<Long, DynamicMeshAsset> observedAssets = new HashMap<>();
        for (DynamicRenderScene.DynamicPrimitive primitive : scene.primitives()) {
            DynamicRenderScene.DynamicPrimitive instancedPrimitive =
                    RtDynamicTriangleMesh.promoteLegacyModelPrimitive(primitive);
            if (instancedPrimitive.meshInstance() == null) {
                continue;
            }
            DynamicMeshAsset asset = instancedPrimitive.meshInstance().asset();
            DynamicMeshAsset previous = observedAssets.putIfAbsent(asset.id(), asset);
            if (previous != null && !previous.equals(asset)) {
                throw new IllegalArgumentException("dynamic scene reused asset id with different geometry: "
                        + asset.id());
            }
            instances.add(instancedPrimitive);
            AssetBlasEntry cached = assetBlases.get(asset.id());
            if (cached == null || !cached.asset().equals(asset)) {
                queueAssetBuild(asset, cached);
            } else {
                cached.lastSeenSceneRevision = scene.revision();
            }
        }

        List<DynamicRenderScene.DynamicPrimitive> nextInstances = List.copyOf(instances);
        boolean clearedInstances = !activeMeshInstances.isEmpty() && nextInstances.isEmpty();
        boolean topologyChanged = !sameInstanceTopology(activeMeshInstances, nextInstances);
        boolean changed = !nextInstances.equals(activeMeshInstances);
        activeMeshInstances = nextInstances;
        queuedAssetBuilds.retainAssetIds(observedAssets.keySet());
        trimInactiveAssetCache(observedAssets.keySet());
        if (changed) {
            revision++;
        }
        if (topologyChanged) {
            topologyRevision++;
        }
        if (clearedInstances) {
            clears++;
        }
        recomputeDynamicCounts();
        return changed;
    }

    private void queueAssetBuild(DynamicMeshAsset asset, AssetBlasEntry cached) {
        PendingAssetBlasBuild pending = pendingAssetBuilds.get(asset.id());
        DynamicMeshAsset pendingAsset = pending == null ? null : pending.asset();
        DynamicMeshAsset cachedAsset = cached == null ? null : cached.asset();
        queuedAssetBuilds.offer(asset, pendingAsset, cachedAsset);
    }

    private void submitNextAssetBuild() {
        while (pendingAssetBuilds.size() < MAX_PENDING_ASSET_BUILDS && !queuedAssetBuilds.isEmpty()) {
            DynamicMeshAsset asset = queuedAssetBuilds.poll();
            AssetBlasEntry cached = assetBlases.get(asset.id());
            if (cached != null && cached.asset().equals(asset)) {
                continue;
            }
            if (pendingAssetBuilds.containsKey(asset.id())) {
                queuedAssetBuilds.offer(asset, pendingAssetBuilds.get(asset.id()).asset(),
                        cached == null ? null : cached.asset());
                continue;
            }
            if (cached != null) {
                requireNewerAssetVersion(asset, cached.asset(), "cached BLAS");
            }
            RtDynamicTriangleMesh mesh = RtDynamicTriangleMesh.fromAsset(asset);
            RtAccelerationStructure.DynamicBlasBuildSubmission submission =
                    RtAccelerationStructure.submitDynamicBlasAsync(
                            device,
                            allocator,
                            commandContext,
                            scratchAlignmentBytes,
                            mesh
                    );
            pendingAssetBuilds.put(asset.id(), new PendingAssetBlasBuild(asset, submission));
            submittedBuilds++;
        }
    }

    private void processLegacyBuild() {
        PendingDynamicBlasBuild pending = pendingBuild;
        if (pending == null) {
            return;
        }
        RtAccelerationStructure.CompletedDynamicBlasBuild completed = pending.submission().completeIfReady();
        if (completed == null) {
            buildPollsNotReady++;
            return;
        }
        pendingBuild = null;
        recordCompletedBuild(completed);
        if (completed.mesh().revision() < latestObservedLegacySceneRevision) {
            discardedCompletedBuilds++;
            completed.accelerationStructure().close();
            return;
        }

        RtAccelerationStructure previous = dynamicBlas;
        if (previous != null) {
            retireDynamicBlas(revision + 1L, previous);
        }
        dynamicBlas = completed.accelerationStructure();
        dynamicMaterial = completed.mesh().material();
        activeLegacyMeshRevision = completed.mesh().revision();
        legacyPrimitiveCount = completed.mesh().primitiveCount();
        legacyFaceCount = completed.mesh().faceCount();
        legacyTriangleCount = completed.mesh().triangleCount();
        totalTrianglesBuilt += completed.mesh().triangleCount();
        revision++;
        geometryRevision++;
        recomputeDynamicCounts();
        recomputeDynamicBlasBytes();
    }

    private void processAssetBuild() {
        Iterator<Map.Entry<Long, PendingAssetBlasBuild>> iterator = pendingAssetBuilds.entrySet().iterator();
        while (iterator.hasNext()) {
            PendingAssetBlasBuild pending = iterator.next().getValue();
            RtAccelerationStructure.CompletedDynamicBlasBuild completed = pending.submission().completeIfReady();
            if (completed == null) {
                buildPollsNotReady++;
                continue;
            }
            iterator.remove();
            recordCompletedBuild(completed);
            AssetBlasEntry previous = assetBlases.get(pending.asset().id());
            DynamicMeshAsset queuedReplacement = queuedAssetBuilds.asset(pending.asset().id());
            boolean superseded;
            try {
                superseded = assetBuildWasSuperseded(pending.asset(), previous, queuedReplacement);
            } catch (RuntimeException ex) {
                try {
                    completed.accelerationStructure().close();
                } catch (RuntimeException closeFailure) {
                    ex.addSuppressed(closeFailure);
                }
                throw ex;
            }
            if (superseded) {
                discardedCompletedBuilds++;
                completed.accelerationStructure().close();
                continue;
            }
            if (previous != null) {
                retireDynamicBlas(revision + 1L, previous.blas());
            }
            assetBlases.put(
                    pending.asset().id(),
                    new AssetBlasEntry(pending.asset(), completed.accelerationStructure(), latestObservedSceneRevision)
            );
            totalTrianglesBuilt += completed.mesh().triangleCount();
            revision++;
            geometryRevision++;
        }
        trimInactiveAssetCache(activeAssetIds());
    }

    private void recordCompletedBuild(RtAccelerationStructure.CompletedDynamicBlasBuild completed) {
        completedBuilds++;
        long elapsedMillis = completed.elapsedNanos() / 1_000_000L;
        lastBuildLatencyMillis = elapsedMillis;
        maxBuildLatencyMillis = Math.max(maxBuildLatencyMillis, elapsedMillis);
    }

    private void recomputeDynamicCounts() {
        long nextPrimitiveCount = legacyPrimitiveCount + activeMeshInstances.size();
        long nextFaceCount = legacyFaceCount;
        long nextTriangleCount = legacyTriangleCount;
        for (DynamicRenderScene.DynamicPrimitive primitive : activeMeshInstances) {
            DynamicMeshAsset asset = primitive.meshInstance().asset();
            nextFaceCount += asset.faceCount();
            nextTriangleCount += asset.triangleCount();
        }
        primitiveCount = nextPrimitiveCount;
        faceCount = nextFaceCount;
        triangleCount = nextTriangleCount;
    }

    private void recomputeDynamicBlasBytes() {
        long total = dynamicBlas == null ? 0L : dynamicBlas.storageBytes();
        for (AssetBlasEntry entry : assetBlases.values()) {
            total += entry.blas().storageBytes();
        }
        dynamicBlasBytes = total;
    }

    private void trimInactiveAssetCache(Set<Long> activeAssetIds) {
        while (assetBlases.size() > MAX_CACHED_ASSET_BLASES) {
            AssetBlasEntry oldest = null;
            for (AssetBlasEntry candidate : assetBlases.values()) {
                if (activeAssetIds.contains(candidate.asset().id())) {
                    continue;
                }
                if (oldest == null
                        || candidate.lastSeenSceneRevision < oldest.lastSeenSceneRevision
                        || (candidate.lastSeenSceneRevision == oldest.lastSeenSceneRevision
                        && candidate.asset().id() < oldest.asset().id())) {
                    oldest = candidate;
                }
            }
            if (oldest == null) {
                break;
            }
            assetBlases.remove(oldest.asset().id());
            retireDynamicBlas(revision + 1L, oldest.blas());
            revision++;
        }
        recomputeDynamicBlasBytes();
    }

    synchronized TlasBuildInput snapshotTlasBuildInput(int customIndex) {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        if (customIndex < 0) {
            throw new IllegalArgumentException("customIndex must not be negative");
        }
        ArrayList<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>();
        ArrayList<RtSceneMaterialTable.SectionMaterial> materials = new ArrayList<>();
        if (dynamicBlas != null && dynamicMaterial != null) {
            instances.add(new RtAccelerationStructure.TlasInstance(
                    dynamicBlas.deviceAddress(),
                    0.0F,
                    0.0F,
                    0.0F,
                    customIndex
            ));
            materials.add(dynamicMaterial);
        }

        boolean missingActiveAsset = false;
        for (DynamicRenderScene.DynamicPrimitive primitive : activeMeshInstances) {
            DynamicMeshAsset asset = primitive.meshInstance().asset();
            AssetBlasEntry entry = assetBlases.get(asset.id());
            if (entry == null || !entry.asset().equals(asset)) {
                missingActiveAsset = true;
                continue;
            }
            int instanceCustomIndex = Math.addExact(customIndex, instances.size());
            instances.add(new RtAccelerationStructure.TlasInstance(
                    entry.blas().deviceAddress(),
                    primitive.meshInstance().transform(),
                    instanceCustomIndex
            ));
            materials.add(RtDynamicTriangleMesh.materialFor(primitive));
        }
        if (instances.isEmpty()) {
            return TlasBuildInput.empty(
                    revision,
                    topologyRevision,
                    geometryRevision,
                    latestObservedSceneRevision,
                    activeScene,
                    hasPendingBuild() || missingActiveAsset
            );
        }
        return new TlasBuildInput(
                revision,
                topologyRevision,
                geometryRevision,
                latestObservedSceneRevision,
                activeScene,
                instances,
                materials,
                hasPendingBuild() || missingActiveAsset,
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        return new TlasBuildStats(
                revision,
                topologyRevision,
                geometryRevision,
                latestObservedSceneRevision,
                readyInstanceCount(),
                hasPendingBuild() || readyInstanceCount() < activeMeshInstances.size()
                        + (dynamicBlas == null ? 0 : 1),
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    synchronized long revision() {
        return revision;
    }

    synchronized long geometryRevision() {
        return geometryRevision;
    }

    synchronized long topologyRevision() {
        return topologyRevision;
    }

    synchronized boolean hasPendingBuild() {
        return pendingBuild != null || !pendingAssetBuilds.isEmpty() || !queuedAssetBuilds.isEmpty();
    }

    synchronized boolean activeSceneHasTlasGeometryContent() {
        return activeScene.hasTlasGeometryContent();
    }

    synchronized long latestObservedSceneRevision() {
        return latestObservedSceneRevision;
    }

    synchronized void releaseRetiredBlasesThrough(long protectedRevision) {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        closeRetiredBlasesThrough(protectedRevision);
    }

    synchronized String summary(String name) {
        return name
                + "{hasDynamicBlas=" + (dynamicBlas != null)
                + ", revision=" + revision
                + ", topologyRevision=" + topologyRevision
                + ", geometryRevision=" + geometryRevision
                + ", latestSceneRevision=" + latestObservedSceneRevision
                + ", latestLegacySceneRevision=" + latestObservedLegacySceneRevision
                + ", activeLegacyMeshRevision=" + activeLegacyMeshRevision
                + ", pendingBuild=" + (pendingBuild != null)
                + ", pendingAssetBuild=" + !pendingAssetBuilds.isEmpty()
                + ", pendingAssetBuilds=" + pendingAssetBuilds.size()
                + ", queuedAssetBuilds=" + queuedAssetBuilds.size()
                + ", cachedAssetBlases=" + assetBlases.size()
                + ", activeMeshInstances=" + activeMeshInstances.size()
                + ", submittedBuilds=" + submittedBuilds
                + ", completedBuilds=" + completedBuilds
                + ", buildPollsNotReady=" + buildPollsNotReady
                + ", closeWaits=" + closeWaits
                + ", discardedCompletedBuilds=" + discardedCompletedBuilds
                + ", clears=" + clears
                + ", primitiveCount=" + primitiveCount
                + ", faceCount=" + faceCount
                + ", triangleCount=" + triangleCount
                + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                + ", dynamicBlasBytes=" + dynamicBlasBytes
                + ", retiredDynamicBlases=" + retiredDynamicBlases.size()
                + ", retiredDynamicBlasBytes=" + retiredDynamicBlasBytes
                + ", peakRetiredDynamicBlasBytes=" + peakRetiredDynamicBlasBytes
                + ", lastBuildLatencyMillis=" + lastBuildLatencyMillis
                + ", maxBuildLatencyMillis=" + maxBuildLatencyMillis
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = null;
        failure = closePendingBuildCollecting(failure);
        failure = closePendingAssetBuildCollecting(failure);
        failure = closeCollecting(failure, dynamicBlas);
        dynamicBlas = null;
        dynamicMaterial = null;
        for (AssetBlasEntry entry : assetBlases.values()) {
            failure = closeCollecting(failure, entry.blas());
        }
        assetBlases.clear();
        queuedAssetBuilds.clear();
        activeMeshInstances = List.of();
        activeScene = DynamicRenderScene.empty();
        failure = closeAllRetiredBlasesCollecting(failure);
        if (failure != null) {
            throw failure;
        }
    }

    private int readyInstanceCount() {
        int count = dynamicBlas == null ? 0 : 1;
        for (DynamicRenderScene.DynamicPrimitive primitive : activeMeshInstances) {
            AssetBlasEntry entry = assetBlases.get(primitive.meshInstance().asset().id());
            if (entry != null && entry.asset().equals(primitive.meshInstance().asset())) {
                count++;
            }
        }
        return count;
    }

    private static boolean sameInstanceTopology(
            List<DynamicRenderScene.DynamicPrimitive> previous,
            List<DynamicRenderScene.DynamicPrimitive> current
    ) {
        if (previous.size() != current.size()) {
            return false;
        }
        for (int index = 0; index < previous.size(); index++) {
            DynamicRenderScene.DynamicPrimitive previousPrimitive = previous.get(index);
            DynamicRenderScene.DynamicPrimitive currentPrimitive = current.get(index);
            if (previousPrimitive.id() != currentPrimitive.id()
                    || previousPrimitive.meshInstance().asset().id()
                    != currentPrimitive.meshInstance().asset().id()) {
                return false;
            }
        }
        return true;
    }

    private boolean clearLegacyDynamicGeometry(long sceneRevision) {
        boolean hadPendingBuild = pendingBuild != null;
        replacePendingBuild(null);
        if (dynamicBlas != null) {
            retireDynamicBlas(revision + 1L, dynamicBlas);
            dynamicBlas = null;
            dynamicMaterial = null;
            legacyPrimitiveCount = 0L;
            legacyFaceCount = 0L;
            legacyTriangleCount = 0L;
            activeLegacyMeshRevision = sceneRevision;
            revision++;
            geometryRevision++;
            clears++;
            recomputeDynamicCounts();
            recomputeDynamicBlasBytes();
            return true;
        } else {
            activeLegacyMeshRevision = Math.max(activeLegacyMeshRevision, sceneRevision);
            return hadPendingBuild;
        }
    }

    private Set<Long> activeAssetIds() {
        HashSet<Long> activeAssetIds = new HashSet<>();
        for (DynamicRenderScene.DynamicPrimitive primitive : activeMeshInstances) {
            activeAssetIds.add(primitive.meshInstance().asset().id());
        }
        return activeAssetIds;
    }

    static boolean shouldSubmitLegacyBuild(
            long candidateRevision,
            long activeRevision,
            long pendingRevision
    ) {
        if (candidateRevision <= 0L) {
            throw new IllegalArgumentException("candidate legacy mesh revision must be positive");
        }
        if (activeRevision < 0L || pendingRevision < -1L) {
            throw new IllegalArgumentException("legacy mesh revisions are outside their valid range");
        }
        return candidateRevision > Math.max(activeRevision, pendingRevision);
    }

    private static boolean assetBuildWasSuperseded(
            DynamicMeshAsset completedAsset,
            AssetBlasEntry cached,
            DynamicMeshAsset queuedReplacement
    ) {
        if (cached != null && isSameOrNewerAssetVersion(cached.asset(), completedAsset)) {
            return true;
        }
        return queuedReplacement != null && isNewerAssetVersion(queuedReplacement, completedAsset);
    }

    private static boolean isSameOrNewerAssetVersion(
            DynamicMeshAsset candidate,
            DynamicMeshAsset reference
    ) {
        requireSameAssetId(candidate, reference);
        if (candidate.revision() == reference.revision() && !candidate.equals(reference)) {
            throw new IllegalStateException("dynamic mesh asset id " + candidate.id()
                    + " has divergent geometry at revision " + candidate.revision());
        }
        return candidate.revision() >= reference.revision();
    }

    private static boolean isNewerAssetVersion(
            DynamicMeshAsset candidate,
            DynamicMeshAsset reference
    ) {
        requireSameAssetId(candidate, reference);
        if (candidate.revision() == reference.revision() && !candidate.equals(reference)) {
            throw new IllegalStateException("dynamic mesh asset id " + candidate.id()
                    + " has divergent geometry at revision " + candidate.revision());
        }
        return candidate.revision() > reference.revision();
    }

    private static void requireNewerAssetVersion(
            DynamicMeshAsset candidate,
            DynamicMeshAsset known,
            String knownOwner
    ) {
        requireSameAssetId(candidate, known);
        if (candidate.equals(known)) {
            return;
        }
        if (candidate.revision() <= known.revision()) {
            throw new IllegalArgumentException("dynamic mesh asset id " + candidate.id()
                    + " must advance beyond " + knownOwner + " revision " + known.revision()
                    + ", candidate=" + candidate.revision());
        }
    }

    private static void requireSameAssetId(DynamicMeshAsset left, DynamicMeshAsset right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        if (left.id() != right.id()) {
            throw new IllegalArgumentException("dynamic mesh asset version comparison requires matching ids");
        }
    }

    private void replacePendingBuild(PendingDynamicBlasBuild replacement) {
        PendingDynamicBlasBuild previous = pendingBuild;
        pendingBuild = replacement;
        if (previous == null) {
            return;
        }
        closeWaits++;
        previous.close();
    }

    private void retireDynamicBlas(long safeAfterRevision, RtAccelerationStructure blas) {
        retiredDynamicBlases.add(new RetiredDynamicBlas(safeAfterRevision, blas));
        retiredDynamicBlasBytes += blas.storageBytes();
        peakRetiredDynamicBlasBytes = Math.max(peakRetiredDynamicBlasBytes, retiredDynamicBlasBytes);
    }

    private void closeRetiredBlasesThrough(long protectedRevision) {
        RuntimeException failure = null;
        Iterator<RetiredDynamicBlas> iterator = retiredDynamicBlases.iterator();
        while (iterator.hasNext()) {
            RetiredDynamicBlas retired = iterator.next();
            if (retired.safeAfterRevision() > protectedRevision) {
                continue;
            }
            failure = closeRetiredBlasCollecting(failure, retired);
            iterator.remove();
        }
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException closePendingBuildCollecting(RuntimeException failure) {
        PendingDynamicBlasBuild pending = pendingBuild;
        pendingBuild = null;
        if (pending == null) {
            return failure;
        }
        closeWaits++;
        try {
            pending.close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        }
    }

    private RuntimeException closePendingAssetBuildCollecting(RuntimeException failure) {
        for (PendingAssetBlasBuild pending : pendingAssetBuilds.values()) {
            closeWaits++;
            try {
                pending.close();
            } catch (RuntimeException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        pendingAssetBuilds.clear();
        return failure;
    }

    private RuntimeException closeAllRetiredBlasesCollecting(RuntimeException failure) {
        for (RetiredDynamicBlas retired : retiredDynamicBlases) {
            failure = closeRetiredBlasCollecting(failure, retired);
        }
        retiredDynamicBlases.clear();
        return failure;
    }

    private RuntimeException closeRetiredBlasCollecting(RuntimeException failure, RetiredDynamicBlas retired) {
        long storageBytes = retired.accelerationStructure().storageBytes();
        try {
            retired.accelerationStructure().close();
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        } finally {
            retiredDynamicBlasBytes = Math.max(0L, retiredDynamicBlasBytes - storageBytes);
        }
    }

    private static RuntimeException closeCollecting(RuntimeException failure, AutoCloseable closeable) {
        if (closeable == null) {
            return failure;
        }
        try {
            closeable.close();
            return failure;
        } catch (Exception ex) {
            RuntimeException wrapped = ex instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("failed to close dynamic BLAS resource", ex);
            if (failure == null) {
                return wrapped;
            }
            failure.addSuppressed(wrapped);
            return failure;
        }
    }

    record TlasBuildInput(
            long revision,
            long topologyRevision,
            long geometryRevision,
            long latestSceneRevision,
            DynamicRenderScene dynamicScene,
            List<RtAccelerationStructure.TlasInstance> instances,
            List<RtSceneMaterialTable.SectionMaterial> materials,
            boolean pendingBuild,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        TlasBuildInput {
            instances = List.copyOf(instances);
            materials = List.copyOf(materials);
            dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
            if (revision < 0L || topologyRevision < 0L || geometryRevision < 0L) {
                throw new IllegalArgumentException("dynamic TLAS revisions must not be negative");
            }
            if (latestSceneRevision < 0L) {
                throw new IllegalArgumentException("dynamic scene revision must not be negative");
            }
            if (instances.size() != materials.size()) {
                throw new IllegalArgumentException("dynamic TLAS instances and materials must match");
            }
            if (primitiveCount < 0L || faceCount < 0L || triangleCount < 0L) {
                throw new IllegalArgumentException("dynamic TLAS counts must not be negative");
            }
        }

        static TlasBuildInput empty(
                long revision,
                long topologyRevision,
                long geometryRevision,
                long latestSceneRevision,
                DynamicRenderScene dynamicScene,
                boolean pendingBuild
        ) {
            return new TlasBuildInput(
                    revision,
                    topologyRevision,
                    geometryRevision,
                    latestSceneRevision,
                    dynamicScene,
                    List.of(),
                    List.of(),
                    pendingBuild,
                    0L,
                    0L,
                    0L
            );
        }
    }

    record TlasBuildStats(
            long revision,
            long topologyRevision,
            long geometryRevision,
            long latestSceneRevision,
            int instances,
            boolean pendingBuild,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        TlasBuildStats {
            if (revision < 0L || topologyRevision < 0L || geometryRevision < 0L
                    || latestSceneRevision < 0L) {
                throw new IllegalArgumentException("dynamic stats revisions must not be negative");
            }
            if (instances < 0) {
                throw new IllegalArgumentException("dynamic stats instances must not be negative");
            }
            if (primitiveCount < 0L || faceCount < 0L || triangleCount < 0L) {
                throw new IllegalArgumentException("dynamic stats counts must not be negative");
            }
        }
    }

    private record PendingDynamicBlasBuild(
            RtAccelerationStructure.DynamicBlasBuildSubmission submission,
            RtDynamicTriangleMesh mesh
    ) implements AutoCloseable {
        private PendingDynamicBlasBuild {
            submission = Objects.requireNonNull(submission, "submission");
            mesh = Objects.requireNonNull(mesh, "mesh");
        }

        @Override
        public void close() {
            submission.close();
        }
    }

    private record PendingAssetBlasBuild(
            DynamicMeshAsset asset,
            RtAccelerationStructure.DynamicBlasBuildSubmission submission
    ) implements AutoCloseable {
        private PendingAssetBlasBuild {
            asset = Objects.requireNonNull(asset, "asset");
            submission = Objects.requireNonNull(submission, "submission");
        }

        @Override
        public void close() {
            submission.close();
        }
    }

    static final class AssetBuildQueue {
        private final LinkedHashMap<Long, DynamicMeshAsset> assets = new LinkedHashMap<>();

        void offer(
                DynamicMeshAsset candidate,
                DynamicMeshAsset pending,
                DynamicMeshAsset cached
        ) {
            Objects.requireNonNull(candidate, "candidate");
            DynamicMeshAsset queued = assets.get(candidate.id());
            DynamicMeshAsset newestKnown = newestVersionForId(candidate.id(), queued, pending, cached);
            if (newestKnown != null) {
                if (candidate.equals(newestKnown)) {
                    return;
                }
                requireNewerAssetVersion(candidate, newestKnown, "known asset");
            }
            assets.put(candidate.id(), candidate);
        }

        DynamicMeshAsset poll() {
            Iterator<DynamicMeshAsset> iterator = assets.values().iterator();
            if (!iterator.hasNext()) {
                throw new IllegalStateException("dynamic mesh asset build queue is empty");
            }
            DynamicMeshAsset asset = iterator.next();
            iterator.remove();
            return asset;
        }

        DynamicMeshAsset asset(long id) {
            return assets.get(id);
        }

        void retainAssetIds(Set<Long> activeAssetIds) {
            assets.keySet().retainAll(Objects.requireNonNull(activeAssetIds, "activeAssetIds"));
        }

        boolean isEmpty() {
            return assets.isEmpty();
        }

        int size() {
            return assets.size();
        }

        void clear() {
            assets.clear();
        }

        private static DynamicMeshAsset newestVersionForId(
                long id,
                DynamicMeshAsset first,
                DynamicMeshAsset second,
                DynamicMeshAsset third
        ) {
            DynamicMeshAsset newest = null;
            newest = newerVersionForId(id, newest, first);
            newest = newerVersionForId(id, newest, second);
            return newerVersionForId(id, newest, third);
        }

        private static DynamicMeshAsset newerVersionForId(
                long id,
                DynamicMeshAsset current,
                DynamicMeshAsset candidate
        ) {
            if (candidate == null || candidate.id() != id) {
                return current;
            }
            if (current == null) {
                return candidate;
            }
            if (candidate.revision() == current.revision()) {
                if (!candidate.equals(current)) {
                    throw new IllegalStateException("dynamic mesh asset id " + id
                            + " has divergent geometry at revision " + candidate.revision());
                }
                return current;
            }
            return candidate.revision() > current.revision() ? candidate : current;
        }
    }

    private static final class AssetBlasEntry {
        private final DynamicMeshAsset asset;
        private final RtAccelerationStructure blas;
        private long lastSeenSceneRevision;

        private AssetBlasEntry(
                DynamicMeshAsset asset,
                RtAccelerationStructure blas,
                long lastSeenSceneRevision
        ) {
            this.asset = Objects.requireNonNull(asset, "asset");
            this.blas = Objects.requireNonNull(blas, "blas");
            if (lastSeenSceneRevision < 0L) {
                throw new IllegalArgumentException("asset last-seen revision must not be negative");
            }
            this.lastSeenSceneRevision = lastSeenSceneRevision;
        }

        private DynamicMeshAsset asset() {
            return asset;
        }

        private RtAccelerationStructure blas() {
            return blas;
        }
    }

    private record RetiredDynamicBlas(long safeAfterRevision, RtAccelerationStructure accelerationStructure) {
        private RetiredDynamicBlas {
            if (safeAfterRevision < 0L) {
                throw new IllegalArgumentException("safeAfterRevision must not be negative");
            }
            accelerationStructure = Objects.requireNonNull(accelerationStructure, "accelerationStructure");
        }
    }
}
