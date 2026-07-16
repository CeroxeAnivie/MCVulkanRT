package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.EnumMap;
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
public final class RtDynamicBlasCache implements AutoCloseable {
    /*
     * Dynamic TLAS instances use a stable local material namespace. Terrain
     * slots grow while a bounded successor streams; baking that moving count
     * into VkAccelerationStructureInstanceKHR made the already-bound dynamic
     * TLAS point at stale section records until a later dynamic rebuild.
     */
    public static final int DYNAMIC_MATERIAL_INDEX_BIT = 1 << 23;
    public static final int DYNAMIC_MATERIAL_LOCAL_INDEX_MASK = DYNAMIC_MATERIAL_INDEX_BIT - 1;
    private static final int MAX_CACHED_ASSET_BLASES = 1024;
    private static final int MAX_PENDING_ASSET_BUILDS = 16;
    private static final int WORLD_VISIBILITY_MASK = 0x7F;
    private static final int OVERLAY_VISIBILITY_MASK = 0x80;

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final long placeholderBlasDeviceAddress;
    private final List<RetiredDynamicBlas> retiredDynamicBlases = new ArrayList<>();
    private final Map<Long, AssetBlasEntry> assetBlases = new HashMap<>();
    private final AssetBuildQueue queuedAssetBuilds = new AssetBuildQueue();
    private RtAccelerationStructure dynamicBlas;
    private RtSceneMaterialTable.SectionMaterial dynamicMaterial;
    private PendingDynamicBlasBuild pendingBuild;
    private final LinkedHashMap<Long, PendingAssetBlasBuild> pendingAssetBuilds = new LinkedHashMap<>();
    /*
     * This is the CPU analogue of UE GPUScene's PersistentPrimitiveIndex table.
     * Minecraft submits fresh value objects every render traversal, but a model
     * cube's encoded id is stable for its owner's lifetime.  Retaining the
     * renderer-owned order means transform-only frames neither sort nor clone
     * the whole dynamic scene before recording the Vulkan TLAS UPDATE input.
     */
    private final PersistentSlots<DynamicRenderScene.DynamicModelInstance> activeMeshInstances =
            new PersistentSlots<>();
    private final Set<Long> observedMeshInstanceIds = new HashSet<>();
    private DynamicRenderScene activeScene = DynamicRenderScene.empty();
    /*
     * UE-style cached RT material bindings. Transforms belong to TLAS instance
     * records; rebuilding face material records for a camera/entity transform
     * update is both semantically wrong and a major GC source.
     */
    private DynamicMaterialSnapshot cachedMaterialSnapshot = DynamicMaterialSnapshot.empty();
    private final ArrayList<RtSceneMaterialTable.SectionMaterial> cachedMeshMaterials = new ArrayList<>();
    private final BitSet dirtyMeshMaterialSlots = new BitSet();
    private boolean legacyMaterialDirty;
    private long cachedMaterialTopologyRevision = -1L;
    private long cachedMaterialGeometryRevision = -1L;
    private long cachedMaterialRevision = -1L;
    /*
     * These revisions intentionally map to distinct GPU resource lifetimes.
     *
     * <p>{@code revision} is the only dynamic revision consumed by the world
     * TLAS. It advances for topology, object-to-world transform, or BLAS-address
     * changes. {@code materialRevision} is consumed exclusively by the material
     * table upload path. Minecraft light, tint, UV animation and face material
     * changes therefore cannot schedule a TLAS refit.</p>
     */
    private long revision;
    private long topologyRevision;
    /** TLAS instance-descriptor revision; advances for transform or visibility-mask changes. */
    private long transformRevision;
    private long geometryRevision;
    private long materialRevision;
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
    /* Smoke-only counters: classifications are recorded before GPU ownership changes. */
    private long smokeWindowStartNanos;
    private long smokeSceneEvents;
    private long smokeUnchangedScenes;
    private long smokeTransformOnlyScenes;
    private long smokeMaterialOnlyScenes;
    private long smokeTransformAndMaterialScenes;
    private long smokeTransformChangedInstances;
    private long smokeTransformTranslationChangedInstances;
    private long smokeTransformLinearChangedInstances;
    private long smokeTransformUniformTranslationScenes;
    private long smokeTransformMixedTranslationScenes;
    private long smokeTopologyChanges;
    private long smokeTopologySameOrder;
    private long smokeTopologyReordered;
    private long smokeTopologySizeChanged;
    private long smokeTopologyIdentityReplaced;
    private long smokeTopologyAdded;
    private long smokeTopologyRemoved;
    private final EnumMap<DynamicRenderScene.PrimitiveKind, Long> smokeTopologyAddedByKind =
            new EnumMap<>(DynamicRenderScene.PrimitiveKind.class);
    private final EnumMap<DynamicRenderScene.PrimitiveKind, Long> smokeTopologyRemovedByKind =
            new EnumMap<>(DynamicRenderScene.PrimitiveKind.class);
    private long smokeAssetBuildRequests;
    private long smokeAssetReplacements;
    private long smokeBuildCompletions;
    private long smokePersistentSlotReuses;
    private long smokePersistentSlotAdds;
    private long smokePersistentSlotRemovals;
    private long smokeTransformDirtySlots;
    private long smokeMaterialDirtySlots;
    private boolean lastAcceptedSceneTopologyChanged;
    private boolean closed;

    public RtDynamicBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            long placeholderBlasDeviceAddress
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0 || placeholderBlasDeviceAddress == 0L) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
        this.placeholderBlasDeviceAddress = placeholderBlasDeviceAddress;
    }

    public synchronized boolean acceptDynamicScene(DynamicRenderScene scene) {
        Objects.requireNonNull(scene, "scene");
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        if (!scene.hasSceneUpdate()) {
            return false;
        }
        latestObservedSceneRevision = Math.max(latestObservedSceneRevision, scene.revision());
        activeScene = scene;

        DynamicInstanceChange change = updateMeshInstances(scene);
        recordSmokeSceneClassification(change);

        RtDynamicTriangleMesh mesh = null;
        latestObservedLegacySceneRevision = Math.max(latestObservedLegacySceneRevision, scene.revision());
        if (mesh == null) {
            boolean legacyGeometryChanged = clearLegacyDynamicGeometry(scene.revision());
            submitNextAssetBuild();
            return change.tlasChanged() || legacyGeometryChanged;
        }
        long pendingLegacyMeshRevision = pendingBuild == null ? -1L : pendingBuild.mesh().revision();
        if (!shouldSubmitLegacyBuild(
                mesh.revision(),
                activeLegacyMeshRevision,
                pendingLegacyMeshRevision
        )) {
            submitNextAssetBuild();
            return change.tlasChanged();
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

    public synchronized void processFrameBudget() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        processLegacyBuild();
        processAssetBuild();
        submitNextAssetBuild();
    }

    private DynamicInstanceChange updateMeshInstances(DynamicRenderScene scene) {
        Map<Long, DynamicMeshAsset> observedAssets = new HashMap<>();
        observedMeshInstanceIds.clear();
        SlotUpdateSummary updates = new SlotUpdateSummary();
        for (DynamicRenderScene.DynamicPrimitive primitive : scene.primitives()) {
            DynamicRenderScene.DynamicPrimitive instancedPrimitive =
                    RtDynamicTriangleMesh.promoteLegacyModelPrimitive(primitive);
            if (instancedPrimitive.meshInstance() == null) {
                continue;
            }
            DynamicMeshInstance meshInstance = instancedPrimitive.meshInstance();
            acceptObservedMeshInstance(new DynamicRenderScene.DynamicModelInstance(
                    instancedPrimitive.id(), instancedPrimitive.kind(), meshInstance.asset(), meshInstance.transform(),
                    meshInstance.faceMaterials(),
                    instancedPrimitive.packedLight(),
                    instancedPrimitive.debugName()
            ), observedAssets, updates, scene.revision());
        }
        for (DynamicRenderScene.DynamicModelInstance instancedPrimitive : scene.modelInstances()) {
            acceptObservedMeshInstance(instancedPrimitive, observedAssets, updates, scene.revision());
        }

        removeUnobservedPersistentMeshInstances(updates);
        boolean topologyChanged = updates.topologyChanged();
        boolean tlasInstanceChanged = updates.tlasInstanceDirtySlots() > 0;
        /*
         * Membership owns the custom-index material namespace. Even when every
         * surviving instance kept identical face data, add/remove/replace
         * changes which records exist and therefore requires a new material
         * generation alongside the TLAS topology generation.
         */
        boolean materialChanged = topologyChanged || updates.materialDirtySlots() > 0;
        queuedAssetBuilds.retainAssetIds(observedAssets.keySet());
        trimInactiveAssetCache(observedAssets.keySet());
        if (advancesTlasRevision(topologyChanged, tlasInstanceChanged)) {
            revision++;
        }
        if (topologyChanged) {
            topologyRevision++;
            smokeTopologyChanges++;
        }
        if (tlasInstanceChanged) {
            transformRevision++;
            if (updates.transformDirtySlots() > 0) {
                recordSmokeTransformDelta(updates.transformDelta());
            }
        }
        if (advancesMaterialRevision(materialChanged)) {
            materialRevision++;
        }
        recordSmokePersistentSlotUpdates(updates);
        lastAcceptedSceneTopologyChanged = topologyChanged;
        if (updates.removedSlots() > 0 && activeMeshInstances.activeCount() == 0) {
            clears++;
        }
        recomputeDynamicCounts();
        return new DynamicInstanceChange(topologyChanged, tlasInstanceChanged, materialChanged);
    }

    /**
     * Both modern model submissions and promoted legacy MODEL primitives own
     * the same persistent asset/instance lifecycle. Keeping BLAS admission in
     * this shared entry prevents one capture representation from publishing a
     * TLAS identity without ever scheduling its geometry.
     */
    private void acceptObservedMeshInstance(
            DynamicRenderScene.DynamicModelInstance instance,
            Map<Long, DynamicMeshAsset> observedAssets,
            SlotUpdateSummary updates,
            long sceneRevision
    ) {
        DynamicMeshAsset asset = instance.asset();
        observeAsset(observedAssets, asset);
        acceptPersistentMeshInstance(instance, updates);
        AssetBlasEntry cached = assetBlases.get(asset.id());
        if (cached == null || !cached.asset().equals(asset)) {
            smokeAssetBuildRequests++;
            queueAssetBuild(asset, cached);
        } else {
            cached.lastSeenSceneRevision = sceneRevision;
        }
    }

    private static void observeAsset(Map<Long, DynamicMeshAsset> observedAssets, DynamicMeshAsset asset) {
        DynamicMeshAsset previous = observedAssets.putIfAbsent(asset.id(), asset);
        if (previous != null && !previous.equals(asset)) {
            throw new IllegalArgumentException("dynamic scene reused asset id with different geometry: " + asset.id());
        }
    }

    /** Updates a persistent slot in place; fresh capture objects never determine TLAS ordering. */
    private void acceptPersistentMeshInstance(
            DynamicRenderScene.DynamicModelInstance instance,
            SlotUpdateSummary updates
    ) {
        if (!observedMeshInstanceIds.add(instance.id())) {
            throw new IllegalArgumentException("dynamic scene submitted duplicate persistent instance id: "
                    + instance.id());
        }
        Integer slot = activeMeshInstances.slotFor(instance.id());
        if (slot == null) {
            int allocatedSlot = activeMeshInstances.allocate(instance.id());
            activeMeshInstances.set(allocatedSlot, instance);
            dirtyMeshMaterialSlots.set(allocatedSlot);
            updates.addedSlot();
            return;
        }
        DynamicRenderScene.DynamicModelInstance previous = activeMeshInstances.get(slot);
        if (previous.asset().id() != instance.asset().id()) {
            activeMeshInstances.set(slot, instance);
            dirtyMeshMaterialSlots.set(slot);
            updates.replacedSlot();
            return;
        }
        if (!previous.asset().equals(instance.asset())) {
            requireNewerAssetVersion(instance.asset(), previous.asset(), "active instance");
            activeMeshInstances.set(slot, instance);
            dirtyMeshMaterialSlots.set(slot);
            updates.replacedSlot();
            return;
        }
        boolean transformChanged = !previous.transform().equals(instance.transform());
        boolean renderLaneChanged = previous.renderLane() != instance.renderLane();
        boolean materialChanged = previous.packedLight() != instance.packedLight()
                || !previous.faceMaterials().equals(instance.faceMaterials());
        if (transformChanged || renderLaneChanged || materialChanged || previous.kind() != instance.kind()
                || !previous.debugName().equals(instance.debugName())) {
            activeMeshInstances.set(slot, instance);
        }
        if (materialChanged) {
            dirtyMeshMaterialSlots.set(slot);
        }
        updates.reusedSlot(
                transformChanged,
                renderLaneChanged,
                materialChanged,
                previous.transform(),
                instance.transform()
        );
    }

    /** Removes absent owners without moving a surviving GPU-visible slot. */
    private void removeUnobservedPersistentMeshInstances(SlotUpdateSummary updates) {
        for (int slot = 0; slot < activeMeshInstances.capacity(); slot++) {
            DynamicRenderScene.DynamicModelInstance instance = activeMeshInstances.get(slot);
            if (instance == null) {
                continue;
            }
            if (observedMeshInstanceIds.contains(instance.id())) {
                continue;
            }
            activeMeshInstances.remove(instance.id());
            dirtyMeshMaterialSlots.set(slot);
            updates.removedSlot();
        }
        activeMeshInstances.trimTrailingVacancies();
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
        legacyMaterialDirty = true;
        activeLegacyMeshRevision = completed.mesh().revision();
        legacyPrimitiveCount = completed.mesh().primitiveCount();
        legacyFaceCount = completed.mesh().faceCount();
        legacyTriangleCount = completed.mesh().triangleCount();
        totalTrianglesBuilt += completed.mesh().triangleCount();
        revision++;
        geometryRevision++;
        materialRevision++;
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
                smokeAssetReplacements++;
                retireDynamicBlas(revision + 1L, previous.blas());
            }
            assetBlases.put(
                    pending.asset().id(),
                    new AssetBlasEntry(pending.asset(), completed.accelerationStructure(), latestObservedSceneRevision)
            );
            totalTrianglesBuilt += completed.mesh().triangleCount();
            revision++;
            geometryRevision++;
            materialRevision++;
            markMaterialSlotsDirtyForAsset(pending.asset().id());
        }
        trimInactiveAssetCache(activeAssetIds());
    }

    private void recordCompletedBuild(RtAccelerationStructure.CompletedDynamicBlasBuild completed) {
        completedBuilds++;
        smokeBuildCompletions++;
        long elapsedMillis = completed.elapsedNanos() / 1_000_000L;
        lastBuildLatencyMillis = elapsedMillis;
        maxBuildLatencyMillis = Math.max(maxBuildLatencyMillis, elapsedMillis);
    }

    private void recomputeDynamicCounts() {
        long nextPrimitiveCount = legacyPrimitiveCount + activeMeshInstances.activeCount();
        long nextFaceCount = legacyFaceCount;
        long nextTriangleCount = legacyTriangleCount;
        for (DynamicRenderScene.DynamicModelInstance primitive : activeMeshInstances) {
            if (primitive == null) {
                continue;
            }
            DynamicMeshAsset asset = primitive.asset();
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
        }
        recomputeDynamicBlasBytes();
    }

    public synchronized TlasBuildInput snapshotTlasBuildInput() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        boolean hasPersistentSlotTable = dynamicBlas != null || activeMeshInstances.capacity() > 0;
        if (!hasPersistentSlotTable) {
            return TlasBuildInput.empty(
                    revision,
                    topologyRevision,
                    transformRevision,
                    geometryRevision,
                    materialRevision,
                    latestObservedSceneRevision,
                    activeScene,
                    hasPendingBuild()
            );
        }
        ArrayList<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(
                Math.addExact(1, activeMeshInstances.capacity())
        );
        DynamicMaterialSnapshot materialSnapshot = materialSnapshotForReadyAssets();
        if (dynamicBlas != null && dynamicMaterial != null) {
            instances.add(new RtAccelerationStructure.TlasInstance(
                    dynamicBlas.deviceAddress(),
                    DynamicMeshInstance.AffineTransform.identity(),
                    dynamicMaterialCustomIndex(0),
                    WORLD_VISIBILITY_MASK
            ));
        } else {
            instances.add(RtAccelerationStructure.TlasInstance.inactive(placeholderBlasDeviceAddress));
        }

        boolean missingActiveAsset = false;
        for (int slot = 0; slot < activeMeshInstances.capacity(); slot++) {
            DynamicRenderScene.DynamicModelInstance primitive = activeMeshInstances.get(slot);
            int instanceCustomIndex = dynamicMaterialCustomIndex(Math.addExact(1, slot));
            if (primitive == null) {
                instances.add(RtAccelerationStructure.TlasInstance.inactive(placeholderBlasDeviceAddress));
                continue;
            }
            DynamicMeshAsset asset = primitive.asset();
            AssetBlasEntry entry = assetBlases.get(asset.id());
            if (entry == null || !residentAssetUsableDuringReplacement(asset, entry.asset())) {
                missingActiveAsset = true;
                RtDynamicInstanceFlightRecorder.record(
                        entry == null ? "missingAsset" : "residentAssetRejected",
                        revision,
                        topologyRevision,
                        transformRevision,
                        geometryRevision,
                        materialRevision,
                        latestObservedSceneRevision,
                        slot,
                        instanceCustomIndex,
                        visibilityMask(primitive),
                        0L,
                        primitive,
                        entry == null ? null : entry.asset(),
                        true
                );
                instances.add(RtAccelerationStructure.TlasInstance.inactive(placeholderBlasDeviceAddress));
                continue;
            }
            boolean assetRevisionMismatch = !entry.asset().equals(asset);
            if (assetRevisionMismatch) {
                missingActiveAsset = true;
            }
            RtDynamicInstanceFlightRecorder.record(
                    assetRevisionMismatch ? "assetRevisionMismatch" : "ready",
                    revision,
                    topologyRevision,
                    transformRevision,
                    geometryRevision,
                    materialRevision,
                    latestObservedSceneRevision,
                    slot,
                    instanceCustomIndex,
                    visibilityMask(primitive),
                    entry.blas().deviceAddress(),
                    primitive,
                    entry.asset(),
                    assetRevisionMismatch
            );
            instances.add(new RtAccelerationStructure.TlasInstance(
                    entry.blas().deviceAddress(),
                    primitive.transform(),
                    instanceCustomIndex,
                    visibilityMask(primitive)
            ));
        }
        List<RtSceneMaterialTable.SectionMaterial> materials = materialSnapshot.materials();
        int[] materialDirtySlots = materialSnapshot.dirtySlots();
        return new TlasBuildInput(
                revision,
                topologyRevision,
                transformRevision,
                geometryRevision,
                materialRevision,
                latestObservedSceneRevision,
                activeScene,
                instances,
                materials,
                materialDirtySlots,
                hasPendingBuild() || missingActiveAsset,
                readyInstanceCount(),
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    public static int dynamicMaterialCustomIndex(int localMaterialSlot) {
        if (localMaterialSlot < 0 || localMaterialSlot > DYNAMIC_MATERIAL_LOCAL_INDEX_MASK) {
            throw new IllegalArgumentException("dynamic local material slot exceeds the stable 23-bit namespace");
        }
        return DYNAMIC_MATERIAL_INDEX_BIT | localMaterialSlot;
    }

    private static int visibilityMask(DynamicRenderScene.DynamicModelInstance primitive) {
        return switch (primitive.renderLane()) {
            case WORLD -> WORLD_VISIBILITY_MASK;
            case ALWAYS_ON_TOP -> OVERLAY_VISIBILITY_MASK;
        };
    }

    private DynamicMaterialSnapshot materialSnapshotForReadyAssets() {
        if (cachedMaterialTopologyRevision == topologyRevision
                && cachedMaterialGeometryRevision == geometryRevision
                && cachedMaterialRevision == materialRevision) {
            return cachedMaterialSnapshot;
        }
        if (dynamicBlas == null && activeMeshInstances.capacity() == 0) {
            cachedMeshMaterials.clear();
            dirtyMeshMaterialSlots.clear();
            legacyMaterialDirty = false;
            cachedMaterialSnapshot = DynamicMaterialSnapshot.empty();
            cachedMaterialTopologyRevision = topologyRevision;
            cachedMaterialGeometryRevision = geometryRevision;
            cachedMaterialRevision = materialRevision;
            return cachedMaterialSnapshot;
        }
        synchronizeCachedMaterialCapacity();
        for (int slot = dirtyMeshMaterialSlots.nextSetBit(0);
             slot >= 0 && slot < activeMeshInstances.capacity();
             slot = dirtyMeshMaterialSlots.nextSetBit(slot + 1)) {
            DynamicRenderScene.DynamicModelInstance primitive = activeMeshInstances.get(slot);
            RtSceneMaterialTable.SectionMaterial previousMaterial = cachedMeshMaterials.get(slot);
            RtSceneMaterialTable.SectionMaterial material =
                    RtSceneMaterialTable.tombstoneSectionMaterial(previousMaterial.faceCount());
            if (primitive != null) {
                DynamicMeshAsset asset = primitive.asset();
                AssetBlasEntry entry = assetBlases.get(asset.id());
                if (entry != null && residentAssetUsableDuringReplacement(asset, entry.asset())) {
                    material = entry.asset().equals(asset)
                            ? RtDynamicTriangleMesh.materialFor(primitive)
                            : previousMaterial;
                }
            }
            cachedMeshMaterials.set(slot, material);
        }
        int[] dirtyMaterialSlots = materialDirtySlotsForSnapshot();
        dirtyMeshMaterialSlots.clear();
        legacyMaterialDirty = false;
        ArrayList<RtSceneMaterialTable.SectionMaterial> materials = new ArrayList<>(
                Math.addExact(1, activeMeshInstances.capacity())
        );
        materials.add(dynamicBlas != null && dynamicMaterial != null
                ? dynamicMaterial
                : RtSceneMaterialTable.tombstoneSectionMaterial());
        materials.addAll(cachedMeshMaterials);
        cachedMaterialSnapshot = new DynamicMaterialSnapshot(List.copyOf(materials), dirtyMaterialSlots);
        cachedMaterialTopologyRevision = topologyRevision;
        cachedMaterialGeometryRevision = geometryRevision;
        cachedMaterialRevision = materialRevision;
        return cachedMaterialSnapshot;
    }

    private void synchronizeCachedMaterialCapacity() {
        int capacity = activeMeshInstances.capacity();
        while (cachedMeshMaterials.size() < capacity) {
            cachedMeshMaterials.add(RtSceneMaterialTable.tombstoneSectionMaterial());
            dirtyMeshMaterialSlots.set(cachedMeshMaterials.size() - 1);
        }
        while (cachedMeshMaterials.size() > capacity) {
            cachedMeshMaterials.remove(cachedMeshMaterials.size() - 1);
        }
        int dirtyLength = dirtyMeshMaterialSlots.length();
        if (dirtyLength > capacity) {
            dirtyMeshMaterialSlots.clear(capacity, dirtyLength);
        }
    }

    private void markMaterialSlotsDirtyForAsset(long assetId) {
        for (int slot = 0; slot < activeMeshInstances.capacity(); slot++) {
            DynamicRenderScene.DynamicModelInstance instance = activeMeshInstances.get(slot);
            if (instance != null && instance.asset().id() == assetId) {
                dirtyMeshMaterialSlots.set(slot);
            }
        }
    }

    private int[] materialDirtySlotsForSnapshot() {
        int[] dirtySlots = new int[dirtyMeshMaterialSlots.cardinality() + (legacyMaterialDirty ? 1 : 0)];
        int cursor = 0;
        if (legacyMaterialDirty) {
            dirtySlots[cursor++] = 0;
        }
        for (int slot = dirtyMeshMaterialSlots.nextSetBit(0);
             slot >= 0;
             slot = dirtyMeshMaterialSlots.nextSetBit(slot + 1)) {
            dirtySlots[cursor++] = Math.addExact(slot, 1);
        }
        return dirtySlots;
    }

    public synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        return new TlasBuildStats(
                revision,
                topologyRevision,
                transformRevision,
                geometryRevision,
                materialRevision,
                latestObservedSceneRevision,
                readyInstanceCount(),
                hasPendingBuild() || readyInstanceCount() < activeMeshInstances.activeCount()
                        + (dynamicBlas == null ? 0 : 1),
                primitiveCount,
                faceCount,
                triangleCount
        );
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized long geometryRevision() {
        return geometryRevision;
    }

    public synchronized long transformRevision() {
        return transformRevision;
    }

    public synchronized long materialRevision() {
        return materialRevision;
    }

    public synchronized long topologyRevision() {
        return topologyRevision;
    }

    public synchronized boolean hasPendingBuild() {
        return pendingBuild != null || !pendingAssetBuilds.isEmpty() || !queuedAssetBuilds.isEmpty();
    }

    public synchronized boolean activeSceneHasTlasGeometryContent() {
        return activeScene.hasTlasGeometryContent();
    }

    public synchronized long latestObservedSceneRevision() {
        return latestObservedSceneRevision;
    }

    public synchronized void releaseRetiredBlasesThrough(long protectedRevision) {
        if (closed) {
            throw new IllegalStateException("RT dynamic BLAS cache is already closed");
        }
        closeRetiredBlasesThrough(protectedRevision);
    }

    public synchronized String summary(String name) {
        return name
                + "{hasDynamicBlas=" + (dynamicBlas != null)
                + ", revision=" + revision
                + ", topologyRevision=" + topologyRevision
                + ", transformRevision=" + transformRevision
                + ", geometryRevision=" + geometryRevision
                + ", materialRevision=" + materialRevision
                + ", latestSceneRevision=" + latestObservedSceneRevision
                + ", latestLegacySceneRevision=" + latestObservedLegacySceneRevision
                + ", activeLegacyMeshRevision=" + activeLegacyMeshRevision
                + ", pendingBuild=" + (pendingBuild != null)
                + ", pendingAssetBuild=" + !pendingAssetBuilds.isEmpty()
                + ", pendingAssetBuilds=" + pendingAssetBuilds.size()
                + ", queuedAssetBuilds=" + queuedAssetBuilds.size()
                + ", cachedAssetBlases=" + assetBlases.size()
                + ", activeMeshInstances=" + activeMeshInstances.activeCount()
                + ", physicalMeshSlots=" + activeMeshInstances.capacity()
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

    private void recordSmokeSceneClassification(DynamicInstanceChange change) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokeSceneEvents++;
        if (!change.anyChanged()) {
            smokeUnchangedScenes++;
        } else if (!change.topologyChanged() && change.tlasInstanceChanged() && !change.materialChanged()) {
            smokeTransformOnlyScenes++;
        } else if (!change.topologyChanged() && !change.tlasInstanceChanged() && change.materialChanged()) {
            smokeMaterialOnlyScenes++;
        } else if (!change.topologyChanged() && change.tlasInstanceChanged()) {
            smokeTransformAndMaterialScenes++;
        }
        emitSmokeAggregateIfDue();
    }

    private void emitSmokeAggregateIfDue() {
        long now = System.nanoTime();
        if (smokeWindowStartNanos == 0L) {
            smokeWindowStartNanos = now;
            return;
        }
        if (now - smokeWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "dynamicBlas",
                "windowMs=" + (now - smokeWindowStartNanos) / 1_000_000L
                        + ", sceneEvents=" + smokeSceneEvents
                        + ", unchanged=" + smokeUnchangedScenes
                        + ", transformOnly=" + smokeTransformOnlyScenes
                        + ", materialOnly=" + smokeMaterialOnlyScenes
                        + ", transformAndMaterial=" + smokeTransformAndMaterialScenes
                        + ", transformDelta={instances=" + smokeTransformChangedInstances
                        + ", translation=" + smokeTransformTranslationChangedInstances
                        + ", linear=" + smokeTransformLinearChangedInstances
                        + ", uniformTranslationScenes=" + smokeTransformUniformTranslationScenes
                        + ", mixedTranslationScenes=" + smokeTransformMixedTranslationScenes + "}"
                        + ", topologyChanges=" + smokeTopologyChanges
                        + ", topologyDelta={sameOrder=" + smokeTopologySameOrder
                        + ", reordered=" + smokeTopologyReordered
                        + ", sizeChanged=" + smokeTopologySizeChanged
                        + ", identityReplaced=" + smokeTopologyIdentityReplaced
                        + ", added=" + smokeTopologyAdded
                        + ", removed=" + smokeTopologyRemoved + "}"
                        + ", assetBuildRequests=" + smokeAssetBuildRequests
                        + ", assetReplacements=" + smokeAssetReplacements
                        + ", buildCompletions=" + smokeBuildCompletions
                        + ", persistentSlots={reuse=" + smokePersistentSlotReuses
                        + ", add=" + smokePersistentSlotAdds
                        + ", remove=" + smokePersistentSlotRemovals
                        + ", transformDirty=" + smokeTransformDirtySlots
                        + ", materialDirty=" + smokeMaterialDirtySlots + "}"
                        + ", activeInstances=" + activeMeshInstances.activeCount()
                        + ", physicalSlots=" + activeMeshInstances.capacity()
                        + ", activeKinds=" + describeKinds(activeMeshInstances)
                        + ", topologyAddedKinds=" + describeKindCounts(smokeTopologyAddedByKind)
                        + ", topologyRemovedKinds=" + describeKindCounts(smokeTopologyRemovedByKind)
                        + ", cachedAssets=" + assetBlases.size()
                        + ", pendingAssets=" + pendingAssetBuilds.size()
                        + ", revision=" + revision
                        + ", topologyRevision=" + topologyRevision
                        + ", transformRevision=" + transformRevision
                        + ", geometryRevision=" + geometryRevision
                        + ", materialRevision=" + materialRevision
        );
        smokeWindowStartNanos = now;
        smokeSceneEvents = 0L;
        smokeUnchangedScenes = 0L;
        smokeTransformOnlyScenes = 0L;
        smokeMaterialOnlyScenes = 0L;
        smokeTransformAndMaterialScenes = 0L;
        smokeTransformChangedInstances = 0L;
        smokeTransformTranslationChangedInstances = 0L;
        smokeTransformLinearChangedInstances = 0L;
        smokeTransformUniformTranslationScenes = 0L;
        smokeTransformMixedTranslationScenes = 0L;
        smokeTopologyChanges = 0L;
        smokeTopologySameOrder = 0L;
        smokeTopologyReordered = 0L;
        smokeTopologySizeChanged = 0L;
        smokeTopologyIdentityReplaced = 0L;
        smokeTopologyAdded = 0L;
        smokeTopologyRemoved = 0L;
        smokeTopologyAddedByKind.clear();
        smokeTopologyRemovedByKind.clear();
        smokeAssetBuildRequests = 0L;
        smokeAssetReplacements = 0L;
        smokeBuildCompletions = 0L;
        smokePersistentSlotReuses = 0L;
        smokePersistentSlotAdds = 0L;
        smokePersistentSlotRemovals = 0L;
        smokeTransformDirtySlots = 0L;
        smokeMaterialDirtySlots = 0L;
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
        activeMeshInstances.clear();
        cachedMeshMaterials.clear();
        dirtyMeshMaterialSlots.clear();
        observedMeshInstanceIds.clear();
        activeScene = DynamicRenderScene.empty();
        failure = closeAllRetiredBlasesCollecting(failure);
        if (failure != null) {
            throw failure;
        }
    }

    private int readyInstanceCount() {
        int count = dynamicBlas == null ? 0 : 1;
        for (DynamicRenderScene.DynamicModelInstance primitive : activeMeshInstances) {
            if (primitive == null) {
                continue;
            }
            AssetBlasEntry entry = assetBlases.get(primitive.asset().id());
            if (entry != null && entry.asset().equals(primitive.asset())) {
                count++;
            }
        }
        return count;
    }

    private static boolean sameInstanceTopology(
            List<DynamicRenderScene.DynamicModelInstance> previous,
            List<DynamicRenderScene.DynamicModelInstance> current
    ) {
        if (previous.size() != current.size()) {
            return false;
        }
        for (int index = 0; index < previous.size(); index++) {
            DynamicRenderScene.DynamicModelInstance previousPrimitive = previous.get(index);
            DynamicRenderScene.DynamicModelInstance currentPrimitive = current.get(index);
            if (previousPrimitive.id() != currentPrimitive.id()
                    || previousPrimitive.asset().id() != currentPrimitive.asset().id()) {
                return false;
            }
        }
        return true;
    }

    /**
     * The transform is the only mutable per-instance payload consumed by
     * VkAccelerationStructureInstanceKHR. Material fields deliberately do not
     * participate here: they are addressed by the material-table upload lane.
     */
    private static boolean sameInstanceTransforms(
            List<DynamicRenderScene.DynamicModelInstance> previous,
            List<DynamicRenderScene.DynamicModelInstance> current
    ) {
        if (!sameInstanceTopology(previous, current)) {
            return false;
        }
        for (int index = 0; index < previous.size(); index++) {
            if (!previous.get(index).transform().equals(current.get(index).transform())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Separates a shared camera-space delta from genuine model animation. The
     * result is only accumulated while smoke causality logging is enabled.
     */
    private static TransformDelta classifyTransformDelta(
            List<DynamicRenderScene.DynamicModelInstance> previous,
            List<DynamicRenderScene.DynamicModelInstance> current,
            boolean topologyChanged
    ) {
        if (topologyChanged) {
            return TransformDelta.EMPTY;
        }
        int changed = 0;
        int translationChanged = 0;
        int linearChanged = 0;
        boolean haveReferenceTranslation = false;
        boolean uniformTranslation = true;
        float referenceX = 0.0F;
        float referenceY = 0.0F;
        float referenceZ = 0.0F;
        for (int index = 0; index < previous.size(); index++) {
            DynamicMeshInstance.AffineTransform before = previous.get(index).transform();
            DynamicMeshInstance.AffineTransform after = current.get(index).transform();
            if (before.equals(after)) {
                continue;
            }
            changed++;
            float deltaX = after.translateX() - before.translateX();
            float deltaY = after.translateY() - before.translateY();
            float deltaZ = after.translateZ() - before.translateZ();
            boolean translated = deltaX != 0.0F || deltaY != 0.0F || deltaZ != 0.0F;
            if (translated) {
                translationChanged++;
                if (!haveReferenceTranslation) {
                    referenceX = deltaX;
                    referenceY = deltaY;
                    referenceZ = deltaZ;
                    haveReferenceTranslation = true;
                } else if (Float.compare(referenceX, deltaX) != 0
                        || Float.compare(referenceY, deltaY) != 0
                        || Float.compare(referenceZ, deltaZ) != 0) {
                    uniformTranslation = false;
                }
            }
            if (before.m00() != after.m00() || before.m01() != after.m01() || before.m02() != after.m02()
                    || before.m10() != after.m10() || before.m11() != after.m11() || before.m12() != after.m12()
                    || before.m20() != after.m20() || before.m21() != after.m21() || before.m22() != after.m22()) {
                linearChanged++;
            }
        }
        return new TransformDelta(changed, translationChanged, linearChanged,
                translationChanged > 0 && uniformTranslation);
    }

    private void recordSmokeTransformDelta(TransformDelta delta) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokeTransformChangedInstances += delta.changedInstances();
        smokeTransformTranslationChangedInstances += delta.translationChangedInstances();
        smokeTransformLinearChangedInstances += delta.linearChangedInstances();
        if (delta.uniformTranslation()) {
            smokeTransformUniformTranslationScenes++;
        } else if (delta.translationChangedInstances() > 0) {
            smokeTransformMixedTranslationScenes++;
        }
    }

    private void recordSmokePersistentSlotUpdates(SlotUpdateSummary updates) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokePersistentSlotReuses += updates.reusedSlots();
        smokePersistentSlotAdds += updates.addedSlots();
        smokePersistentSlotRemovals += updates.removedSlots();
        smokeTransformDirtySlots += updates.transformDirtySlots();
        smokeMaterialDirtySlots += updates.materialDirtySlots();
    }

    /**
     * This matches the material-table source exactly: complete face state plus
     * Minecraft packed light. Primitive metadata that is not read by
     * {@link RtDynamicTriangleMesh#materialFor(DynamicRenderScene.DynamicPrimitive)}
     * cannot create a GPU material upload.
     */
    private static boolean sameInstanceMaterials(
            List<DynamicRenderScene.DynamicModelInstance> previous,
            List<DynamicRenderScene.DynamicModelInstance> current
    ) {
        if (!sameInstanceTopology(previous, current)) {
            return false;
        }
        for (int index = 0; index < previous.size(); index++) {
            DynamicRenderScene.DynamicModelInstance left = previous.get(index);
            DynamicRenderScene.DynamicModelInstance right = current.get(index);
            if (left.packedLight() != right.packedLight()
                    || !left.faceMaterials().equals(right.faceMaterials())) {
                return false;
            }
        }
        return true;
    }

    private void recordSmokeTopologyDelta(
            List<DynamicRenderScene.DynamicModelInstance> previous,
            List<DynamicRenderScene.DynamicModelInstance> current
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if (sameInstanceTopology(previous, current)) {
            smokeTopologySameOrder++;
            return;
        }
        Set<InstanceIdentity> previousIdentities = instanceIdentities(previous);
        Set<InstanceIdentity> currentIdentities = instanceIdentities(current);
        if (previousIdentities.equals(currentIdentities)) {
            smokeTopologyReordered++;
            return;
        }
        if (previous.size() != current.size()) {
            smokeTopologySizeChanged++;
        } else {
            smokeTopologyIdentityReplaced++;
        }
        Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> previousKinds = instanceKinds(previous);
        Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> currentKinds = instanceKinds(current);
        smokeTopologyAdded += recordKindDifference(currentKinds, previousKinds, smokeTopologyAddedByKind);
        smokeTopologyRemoved += recordKindDifference(previousKinds, currentKinds, smokeTopologyRemovedByKind);
    }

    private static Set<InstanceIdentity> instanceIdentities(
            List<DynamicRenderScene.DynamicModelInstance> primitives
    ) {
        Set<InstanceIdentity> identities = new HashSet<>(primitives.size());
        for (DynamicRenderScene.DynamicModelInstance primitive : primitives) {
            identities.add(new InstanceIdentity(primitive.id(), primitive.asset().id()));
        }
        return identities;
    }

    private static Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> instanceKinds(
            List<DynamicRenderScene.DynamicModelInstance> primitives
    ) {
        Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> result = new HashMap<>(primitives.size());
        for (DynamicRenderScene.DynamicModelInstance primitive : primitives) {
            result.put(new InstanceIdentity(primitive.id(), primitive.asset().id()), primitive.kind());
        }
        return result;
    }

    private static int recordKindDifference(
            Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> left,
            Map<InstanceIdentity, DynamicRenderScene.PrimitiveKind> right,
            EnumMap<DynamicRenderScene.PrimitiveKind, Long> counts
    ) {
        int total = 0;
        for (Map.Entry<InstanceIdentity, DynamicRenderScene.PrimitiveKind> entry : left.entrySet()) {
            if (!right.containsKey(entry.getKey())) {
                counts.merge(entry.getValue(), 1L, Long::sum);
                total++;
            }
        }
        return total;
    }

    private static String describeKinds(Iterable<DynamicRenderScene.DynamicModelInstance> primitives) {
        EnumMap<DynamicRenderScene.PrimitiveKind, Long> counts =
                new EnumMap<>(DynamicRenderScene.PrimitiveKind.class);
        for (DynamicRenderScene.DynamicModelInstance primitive : primitives) {
            if (primitive == null) {
                continue;
            }
            counts.merge(primitive.kind(), 1L, Long::sum);
        }
        return describeKindCounts(counts);
    }

    private static String describeKindCounts(EnumMap<DynamicRenderScene.PrimitiveKind, Long> counts) {
        StringBuilder result = new StringBuilder("{");
        for (DynamicRenderScene.PrimitiveKind kind : DynamicRenderScene.PrimitiveKind.values()) {
            if (result.length() > 1) {
                result.append(',');
            }
            result.append(kind.name()).append('=').append(counts.getOrDefault(kind, 0L));
        }
        return result.append('}').toString();
    }

    private static int differenceCount(Set<?> left, Set<?> right) {
        int count = 0;
        for (Object value : left) {
            if (!right.contains(value)) {
                count++;
            }
        }
        return count;
    }

    private record InstanceIdentity(long primitiveId, long assetId) {
    }

    private record DynamicInstanceChange(
            boolean topologyChanged,
            boolean tlasInstanceChanged,
            boolean materialChanged
    ) {
        boolean tlasChanged() {
            return topologyChanged || tlasInstanceChanged;
        }

        boolean anyChanged() {
            return tlasChanged() || materialChanged;
        }
    }

    private record TransformDelta(
            int changedInstances,
            int translationChangedInstances,
            int linearChangedInstances,
            boolean uniformTranslation
    ) {
        private static final TransformDelta EMPTY = new TransformDelta(0, 0, 0, false);
    }

    /**
     * Per-accept transient bookkeeping only.  It carries counts and a compact
     * transform classification; it never owns an instance list or ordering.
     */
    private static final class SlotUpdateSummary {
        private int reusedSlots;
        private int addedSlots;
        private int removedSlots;
        private int replacedSlots;
        private int transformDirtySlots;
        private int tlasInstanceDirtySlots;
        private int materialDirtySlots;
        private int translationDirtySlots;
        private int linearDirtySlots;
        private boolean haveReferenceTranslation;
        private boolean uniformTranslation = true;
        private float referenceTranslationX;
        private float referenceTranslationY;
        private float referenceTranslationZ;

        private void addedSlot() {
            addedSlots++;
        }

        private void removedSlot() {
            removedSlots++;
        }

        private void replacedSlot() {
            replacedSlots++;
        }

        private void reusedSlot(
                boolean transformChanged,
                boolean renderLaneChanged,
                boolean materialChanged,
                DynamicMeshInstance.AffineTransform before,
                DynamicMeshInstance.AffineTransform after
        ) {
            reusedSlots++;
            if (materialChanged) {
                materialDirtySlots++;
            }
            if (transformChanged || renderLaneChanged) {
                tlasInstanceDirtySlots++;
            }
            if (!transformChanged) {
                return;
            }
            transformDirtySlots++;
            float deltaX = after.translateX() - before.translateX();
            float deltaY = after.translateY() - before.translateY();
            float deltaZ = after.translateZ() - before.translateZ();
            if (deltaX != 0.0F || deltaY != 0.0F || deltaZ != 0.0F) {
                translationDirtySlots++;
                if (!haveReferenceTranslation) {
                    haveReferenceTranslation = true;
                    referenceTranslationX = deltaX;
                    referenceTranslationY = deltaY;
                    referenceTranslationZ = deltaZ;
                } else if (Float.compare(referenceTranslationX, deltaX) != 0
                        || Float.compare(referenceTranslationY, deltaY) != 0
                        || Float.compare(referenceTranslationZ, deltaZ) != 0) {
                    uniformTranslation = false;
                }
            }
            if (before.m00() != after.m00() || before.m01() != after.m01() || before.m02() != after.m02()
                    || before.m10() != after.m10() || before.m11() != after.m11() || before.m12() != after.m12()
                    || before.m20() != after.m20() || before.m21() != after.m21() || before.m22() != after.m22()) {
                linearDirtySlots++;
            }
        }

        private boolean topologyChanged() {
            return addedSlots > 0 || removedSlots > 0 || replacedSlots > 0;
        }

        private int reusedSlots() {
            return reusedSlots;
        }

        private int addedSlots() {
            return addedSlots;
        }

        private int removedSlots() {
            return removedSlots;
        }

        private int transformDirtySlots() {
            return transformDirtySlots;
        }

        private int tlasInstanceDirtySlots() {
            return tlasInstanceDirtySlots;
        }

        private int materialDirtySlots() {
            return materialDirtySlots;
        }

        private TransformDelta transformDelta() {
            return new TransformDelta(
                    transformDirtySlots,
                    translationDirtySlots,
                    linearDirtySlots,
                    translationDirtySlots > 0 && uniformTranslation
            );
        }
    }

    private boolean clearLegacyDynamicGeometry(long sceneRevision) {
        boolean hadPendingBuild = pendingBuild != null;
        replacePendingBuild(null);
        if (dynamicBlas != null) {
            retireDynamicBlas(revision + 1L, dynamicBlas);
            dynamicBlas = null;
            dynamicMaterial = null;
            legacyMaterialDirty = true;
            legacyPrimitiveCount = 0L;
            legacyFaceCount = 0L;
            legacyTriangleCount = 0L;
            activeLegacyMeshRevision = sceneRevision;
            revision++;
            geometryRevision++;
            materialRevision++;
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
        for (DynamicRenderScene.DynamicModelInstance primitive : activeMeshInstances) {
            if (primitive == null) {
                continue;
            }
            activeAssetIds.add(primitive.asset().id());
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

    /** Package-visible contract used by CPU-only tests to lock the ownership split. */
    static boolean advancesTlasRevision(boolean topologyChanged, boolean instanceDescriptorChanged) {
        return topologyChanged || instanceDescriptorChanged;
    }

    /** Material payload is tracked independently and must never imply a TLAS update. */
    static boolean advancesMaterialRevision(boolean materialChanged) {
        return materialChanged;
    }

    /**
     * Keeps the last completed BLAS resident while a newer revision of the
     * same logical asset is building. A different asset ID is a topology
     * replacement and must never borrow unrelated geometry.
     */
    static boolean residentAssetUsableDuringReplacement(
            DynamicMeshAsset desiredAsset,
            DynamicMeshAsset residentAsset
    ) {
        Objects.requireNonNull(desiredAsset, "desiredAsset");
        Objects.requireNonNull(residentAsset, "residentAsset");
        if (desiredAsset.id() != residentAsset.id()) {
            return false;
        }
        if (!desiredAsset.equals(residentAsset)) {
            requireNewerAssetVersion(desiredAsset, residentAsset, "resident BLAS");
        }
        return true;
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

    public record TlasBuildInput(
            long revision,
            long topologyRevision,
            long transformRevision,
            long geometryRevision,
            long materialRevision,
            long latestSceneRevision,
            DynamicRenderScene dynamicScene,
            List<RtAccelerationStructure.TlasInstance> instances,
            List<RtSceneMaterialTable.SectionMaterial> materials,
            int[] materialDirtySlots,
            boolean pendingBuild,
            int activeInstanceCount,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        public TlasBuildInput {
            instances = List.copyOf(instances);
            materials = List.copyOf(materials);
            materialDirtySlots = java.util.Arrays.copyOf(materialDirtySlots, materialDirtySlots.length);
            dynamicScene = Objects.requireNonNull(dynamicScene, "dynamicScene");
            if (revision < 0L || topologyRevision < 0L || transformRevision < 0L
                    || geometryRevision < 0L || materialRevision < 0L) {
                throw new IllegalArgumentException("dynamic TLAS revisions must not be negative");
            }
            if (latestSceneRevision < 0L) {
                throw new IllegalArgumentException("dynamic scene revision must not be negative");
            }
            if (instances.size() != materials.size()) {
                throw new IllegalArgumentException("dynamic TLAS instances and materials must match");
            }
            int previousDirtySlot = -1;
            for (int dirtySlot : materialDirtySlots) {
                if (dirtySlot <= previousDirtySlot || dirtySlot >= materials.size()) {
                    throw new IllegalArgumentException("dynamic material dirty slots must be sorted and in range");
                }
                previousDirtySlot = dirtySlot;
            }
            if (activeInstanceCount < 0 || activeInstanceCount > instances.size()) {
                throw new IllegalArgumentException("dynamic TLAS active instances must fit physical slots");
            }
            if (primitiveCount < 0L || faceCount < 0L || triangleCount < 0L) {
                throw new IllegalArgumentException("dynamic TLAS counts must not be negative");
            }
        }

        @Override
        public int[] materialDirtySlots() {
            return java.util.Arrays.copyOf(materialDirtySlots, materialDirtySlots.length);
        }

        static TlasBuildInput empty(
                long revision,
                long topologyRevision,
                long transformRevision,
                long geometryRevision,
                long materialRevision,
                long latestSceneRevision,
                DynamicRenderScene dynamicScene,
                boolean pendingBuild
        ) {
            return new TlasBuildInput(
                    revision,
                    topologyRevision,
                    transformRevision,
                    geometryRevision,
                    materialRevision,
                    latestSceneRevision,
                    dynamicScene,
                    List.of(),
                    List.of(),
                    new int[0],
                    pendingBuild,
                    0,
                    0L,
                    0L,
                    0L
            );
        }
    }

    /** Immutable material lane paired with the ordered ready-asset instance lane. */
    private record DynamicMaterialSnapshot(
            List<RtSceneMaterialTable.SectionMaterial> materials,
            int[] dirtySlots
    ) {
        private static final DynamicMaterialSnapshot EMPTY = new DynamicMaterialSnapshot(List.of(), new int[0]);

        private DynamicMaterialSnapshot {
            materials = List.copyOf(materials);
            dirtySlots = java.util.Arrays.copyOf(dirtySlots, dirtySlots.length);
        }

        @Override
        public int[] dirtySlots() {
            return java.util.Arrays.copyOf(dirtySlots, dirtySlots.length);
        }

        private static DynamicMaterialSnapshot empty() {
            return EMPTY;
        }
    }

    public record TlasBuildStats(
            long revision,
            long topologyRevision,
            long transformRevision,
            long geometryRevision,
            long materialRevision,
            long latestSceneRevision,
            int instances,
            boolean pendingBuild,
            long primitiveCount,
            long faceCount,
            long triangleCount
    ) {
        public TlasBuildStats {
            if (revision < 0L || topologyRevision < 0L || transformRevision < 0L
                    || geometryRevision < 0L || materialRevision < 0L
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

    /**
     * CPU-side ownership table for dynamic TLAS custom-index slots.
     *
     * <p>Slots are physical GPUScene-style addresses, not frame traversal
     * order. Removal creates an inactive hole; a later owner may reuse that
     * hole, but no live owner is moved. Only trailing vacancies are trimmed,
     * which preserves every surviving custom index and bounds long-lived
     * empty-table growth.</p>
     */
    static final class PersistentSlots<T> implements Iterable<T> {
        private final ArrayList<T> slots = new ArrayList<>();
        private final ArrayList<Long> ownerIds = new ArrayList<>();
        private final Map<Long, Integer> slotsById = new HashMap<>();
        private final ArrayDeque<Integer> reusableSlots = new ArrayDeque<>();

        Integer slotFor(long id) {
            return slotsById.get(id);
        }

        int allocate(long id) {
            if (slotsById.containsKey(id)) {
                throw new IllegalStateException("persistent dynamic slot already exists for id: " + id);
            }
            Integer reused = reusableSlots.pollLast();
            int slot;
            if (reused != null) {
                if (reused < 0 || reused >= slots.size() || slots.get(reused) != null) {
                    throw new IllegalStateException("persistent dynamic free-slot table is corrupt: " + reused);
                }
                slot = reused;
            } else {
                slot = slots.size();
                slots.add(null);
                ownerIds.add(null);
            }
            slotsById.put(id, slot);
            ownerIds.set(slot, id);
            return slot;
        }

        void set(int slot, T value) {
            Objects.requireNonNull(value, "value");
            if (slot < 0 || slot >= slots.size() || ownerIds.get(slot) == null) {
                throw new IllegalArgumentException("persistent dynamic slot is not allocated: " + slot);
            }
            slots.set(slot, value);
        }

        T get(int slot) {
            if (slot < 0 || slot >= slots.size()) {
                throw new IndexOutOfBoundsException("persistent dynamic slot outside capacity: " + slot);
            }
            return slots.get(slot);
        }

        void remove(long id) {
            Integer slot = slotsById.remove(id);
            if (slot == null) {
                throw new IllegalStateException("persistent dynamic slot does not exist for id: " + id);
            }
            if (slots.get(slot) == null) {
                throw new IllegalStateException("persistent dynamic slot is already vacant: " + slot);
            }
            slots.set(slot, null);
            ownerIds.set(slot, null);
            reusableSlots.addLast(slot);
        }

        void trimTrailingVacancies() {
            while (!slots.isEmpty() && slots.get(slots.size() - 1) == null) {
                int slot = slots.size() - 1;
                slots.remove(slot);
                ownerIds.remove(slot);
                if (!reusableSlots.remove(Integer.valueOf(slot))) {
                    throw new IllegalStateException("persistent dynamic free-slot table missed trailing vacancy: " + slot);
                }
            }
        }

        int activeCount() {
            return slotsById.size();
        }

        int capacity() {
            return slots.size();
        }

        void clear() {
            slots.clear();
            ownerIds.clear();
            slotsById.clear();
            reusableSlots.clear();
        }

        @Override
        public Iterator<T> iterator() {
            return slots.iterator();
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
