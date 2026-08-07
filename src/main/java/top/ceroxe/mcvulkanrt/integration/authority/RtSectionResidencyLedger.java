package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneResidencyLimits;

/**
 * Exact post-Provider Section-mesh ownership, isolated from camera admission decisions.
 *
 * <p>This ledger changes only after an exact Provider acceptance callback. Keeping it separate
 * makes the policy unable to accidentally treat a requested or in-flight removal as released
 * direct memory. Section counts are retained independently from the current-generation shortcut
 * because an old accepted generation can coexist briefly with its replacement retirement.</p>
 */
final class RtSectionResidencyLedger {
    private final Long2ObjectOpenHashMap<Entry> entriesByMesh =
            new Long2ObjectOpenHashMap<>(RtSceneResidencyLimits.HARD_RESIDENT_MESHES * 2);
    private final Long2ObjectOpenHashMap<Entry> currentBySection =
            new Long2ObjectOpenHashMap<>(RtSceneResidencyLimits.HARD_RESIDENT_MESHES * 2);
    private final Long2IntOpenHashMap residentCountsBySection =
            new Long2IntOpenHashMap(RtSceneResidencyLimits.HARD_RESIDENT_MESHES * 2);

    private long retainedMeshBytes;
    private long maximumRetainedMeshBytes;
    private int maximumResidentMeshes;
    private long acceptedResults;
    private long acceptedReplacements;
    private long acceptedEmptyRemovals;
    private long retirementAcceptances;
    private boolean gateFailed;

    RtSectionResidencyLedger() {
        residentCountsBySection.defaultReturnValue(0);
    }

    Entry current(long sectionKey) {
        return currentBySection.get(sectionKey);
    }

    boolean containsSection(long sectionKey) {
        return residentCountsBySection.get(sectionKey) != 0;
    }

    Iterable<Entry> entries() {
        return entriesByMesh.values();
    }

    int size() {
        return entriesByMesh.size();
    }

    long retainedMeshBytes() {
        return retainedMeshBytes;
    }

    int maximumResidentMeshes() {
        return maximumResidentMeshes;
    }

    long maximumRetainedMeshBytes() {
        return maximumRetainedMeshBytes;
    }

    long acceptedResults() {
        return acceptedResults;
    }

    long acceptedReplacements() {
        return acceptedReplacements;
    }

    long acceptedEmptyRemovals() {
        return acceptedEmptyRemovals;
    }

    long retirementAcceptances() {
        return retirementAcceptances;
    }

    boolean gateFailed() {
        return gateFailed;
    }

    void acceptedResult(RtAssetBuildResult result) {
        acceptedResults++;
        if (result.empty()) {
            if (result.hasAssetIdentity() && remove(result.ids().meshId()) != null) {
                acceptedEmptyRemovals++;
            }
            return;
        }

        var stamp = result.stamp();
        RtSectionAssetIds ids = result.ids();
        long bytes = result.retainedMeshBytes();
        Entry existing = entriesByMesh.get(ids.meshId());
        if (existing == null) {
            Entry entry = new Entry(
                    stamp.key(), stamp.levelEpoch(), stamp.recordGeneration(), ids, bytes,
                    stamp.ownerGeneration(), stamp.dependencyStamp()
            );
            entriesByMesh.put(ids.meshId(), entry);
            currentBySection.put(stamp.key(), entry);
            residentCountsBySection.addTo(stamp.key(), 1);
            retainedMeshBytes = safeAdd(retainedMeshBytes, bytes);
        } else {
            if (existing.sectionKey != stamp.key()) {
                detachSection(existing);
                residentCountsBySection.addTo(stamp.key(), 1);
            }
            retainedMeshBytes = safeAdd(retainedMeshBytes - existing.bytes, bytes);
            existing.sectionKey = stamp.key();
            existing.levelEpoch = stamp.levelEpoch();
            existing.recordGeneration = stamp.recordGeneration();
            existing.chunkGeneration = stamp.ownerGeneration();
            existing.geometryInputRevision = stamp.dependencyStamp().centerGeometryRevision();
            existing.shadingInputRevision = stamp.dependencyStamp().centerShadingRevision();
            existing.lightRevision = stamp.dependencyStamp().centerLightRevision();
            existing.biomeTintRevision = stamp.dependencyStamp().centerBiomeRevision();
            existing.ids = ids;
            existing.bytes = bytes;
            existing.evicting = false;
            currentBySection.put(stamp.key(), existing);
            acceptedReplacements++;
        }

        maximumResidentMeshes = Math.max(maximumResidentMeshes, entriesByMesh.size());
        maximumRetainedMeshBytes = Math.max(maximumRetainedMeshBytes, retainedMeshBytes);
        if (entriesByMesh.size() > RtSceneResidencyLimits.HARD_RESIDENT_MESHES
                || retainedMeshBytes > RtSceneResidencyLimits.HARD_RETAINED_MESH_BYTES) {
            gateFailed = true;
        }
    }

    Entry acceptedRetirement(long meshId) {
        Entry removed = remove(meshId);
        if (removed != null) retirementAcceptances++;
        return removed;
    }

    void recordExternallyCompletedRetirement() {
        retirementAcceptances++;
    }

    Entry remove(long meshId) {
        Entry removed = entriesByMesh.remove(meshId);
        if (removed == null) return null;
        retainedMeshBytes -= removed.bytes;
        if (retainedMeshBytes < 0L) {
            retainedMeshBytes = 0L;
            gateFailed = true;
        }
        detachSection(removed);
        return removed;
    }

    void clear() {
        entriesByMesh.clear();
        currentBySection.clear();
        residentCountsBySection.clear();
        retainedMeshBytes = 0L;
    }

    private void detachSection(Entry entry) {
        if (currentBySection.get(entry.sectionKey) == entry) {
            currentBySection.remove(entry.sectionKey);
        }
        int count = residentCountsBySection.addTo(entry.sectionKey, -1) - 1;
        if (count <= 0) residentCountsBySection.remove(entry.sectionKey);
    }

    private long safeAdd(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            gateFailed = true;
            return Long.MAX_VALUE;
        }
    }

    static final class Entry {
        long sectionKey;
        long levelEpoch;
        long recordGeneration;
        long chunkGeneration;
        long geometryInputRevision;
        long shadingInputRevision;
        long lightRevision;
        long biomeTintRevision;
        RtSectionAssetIds ids;
        long bytes;
        boolean evicting;

        private Entry(
                long sectionKey,
                long levelEpoch,
                long recordGeneration,
                RtSectionAssetIds ids,
                long bytes,
                long ownerGeneration,
                RtDependencyStamp dependency
        ) {
            this.sectionKey = sectionKey;
            this.levelEpoch = levelEpoch;
            this.recordGeneration = recordGeneration;
            this.ids = ids;
            this.bytes = bytes;
            this.chunkGeneration = ownerGeneration;
            this.geometryInputRevision = dependency.centerGeometryRevision();
            this.shadingInputRevision = dependency.centerShadingRevision();
            this.lightRevision = dependency.centerLightRevision();
            this.biomeTintRevision = dependency.centerBiomeRevision();
        }

        boolean matches(RtSectionRegionState state) {
            return levelEpoch == state.levelEpoch && recordGeneration == state.recordGeneration
                    && chunkGeneration == state.chunkGeneration
                    && geometryInputRevision == state.geometryInputRevision
                    && shadingInputRevision == state.shadingInputRevision
                    && lightRevision == state.lightRevision
                    && biomeTintRevision == state.biomeTintRevision;
        }

        boolean matches(RtSectionContentView view) {
            return levelEpoch == view.levelEpoch() && recordGeneration == view.recordGeneration()
                    && chunkGeneration == view.chunkGeneration()
                    && geometryInputRevision == view.geometryInputRevision()
                    && shadingInputRevision == view.shadingInputRevision()
                    && lightRevision == view.lightRevision()
                    && biomeTintRevision == view.biomeTintRevision();
        }
    }
}
