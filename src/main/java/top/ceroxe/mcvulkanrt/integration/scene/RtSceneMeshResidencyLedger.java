package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;

/** Accepted G8 Section-mesh direct bytes, keyed by stable renderer mesh identity. */
final class RtSceneMeshResidencyLedger {
    static final int DEFAULT_CAPACITY = RtSceneResidencyLimits.HARD_RESIDENT_MESHES;
    private static final long MISSING = Long.MIN_VALUE;

    private final Long2LongOpenHashMap bytesByMesh = new Long2LongOpenHashMap(1 << 17);
    private final int capacity;
    private long retainedBytes;
    private long maximumRetainedBytes;
    private int maximumEntries;
    private long upserts;
    private long replacements;
    private long removals;
    private long removalMisses;
    private long resets;

    RtSceneMeshResidencyLedger() {
        this(DEFAULT_CAPACITY);
    }

    RtSceneMeshResidencyLedger(int capacity) {
        if (capacity <= 0 || capacity > DEFAULT_CAPACITY) {
            throw new IllegalArgumentException("mesh residency capacity is outside fixed bounds");
        }
        this.capacity = capacity;
        bytesByMesh.defaultReturnValue(MISSING);
    }

    boolean canAccept(
            RtSceneTransactionBatch batch,
            RtSceneRetirementLedger retirements
    ) {
        int preparedResidentRemovals = retirements.preparedResidentMeshRemovals(
                batch.transaction.revision(), this
        );
        long preparedResidentRemovalBytes = retirements.preparedResidentMeshRemovalBytes(
                batch.transaction.revision(), this
        );
        if (preparedResidentRemovals < 0 || preparedResidentRemovals > bytesByMesh.size()) {
            throw new IllegalArgumentException("prepared resident removal count is invalid");
        }
        if (preparedResidentRemovalBytes < 0L || preparedResidentRemovalBytes > retainedBytes) {
            throw new IllegalArgumentException("prepared resident removal bytes are invalid");
        }
        int prospective = batch.reset ? 0 : bytesByMesh.size() - preparedResidentRemovals;
        long prospectiveBytes = batch.reset ? 0L
                : Math.subtractExact(retainedBytes, preparedResidentRemovalBytes);
        for (RtAssetBuildResult result : batch.results) {
            long meshId = result.ids().meshId();
            boolean resident = !batch.reset && bytesByMesh.containsKey(meshId)
                    && !retirements.preparedRemovesMesh(
                    batch.transaction.revision(), meshId);
            if (result.empty()) {
                if (resident) {
                    prospective--;
                    prospectiveBytes = Math.subtractExact(
                            prospectiveBytes, bytesByMesh.get(meshId)
                    );
                }
            } else if (!resident) {
                prospective++;
                prospectiveBytes = Math.addExact(prospectiveBytes, result.retainedMeshBytes());
            } else {
                prospectiveBytes = Math.addExact(
                        Math.subtractExact(prospectiveBytes, bytesByMesh.get(meshId)),
                        result.retainedMeshBytes()
                );
            }
        }
        return prospective <= capacity
                && prospectiveBytes <= RtSceneResidencyLimits.HARD_RETAINED_MESH_BYTES;
    }

    void reset() {
        bytesByMesh.clear();
        retainedBytes = 0L;
        resets++;
    }

    void acceptResults(RtSceneTransactionBatch batch) {
        for (RtAssetBuildResult result : batch.results) {
            long meshId = result.ids().meshId();
            if (result.empty()) {
                remove(meshId);
                continue;
            }
            long bytes = result.retainedMeshBytes();
            if (bytes <= 0L) {
                throw new IllegalStateException("accepted non-empty Section has no retained mesh bytes");
            }
            long previous = bytesByMesh.put(meshId, bytes);
            if (previous == MISSING) {
                retainedBytes = Math.addExact(retainedBytes, bytes);
                upserts++;
            } else {
                retainedBytes = Math.addExact(Math.subtractExact(retainedBytes, previous), bytes);
                replacements++;
            }
        }
        maximumEntries = Math.max(maximumEntries, bytesByMesh.size());
        maximumRetainedBytes = Math.max(maximumRetainedBytes, retainedBytes);
    }

    void remove(long meshId) {
        long previous = bytesByMesh.remove(meshId);
        if (previous == MISSING) {
            removalMisses++;
            return;
        }
        retainedBytes = Math.subtractExact(retainedBytes, previous);
        removals++;
    }

    boolean contains(long meshId) {
        return bytesByMesh.containsKey(meshId);
    }

    long bytes(long meshId) {
        long bytes = bytesByMesh.get(meshId);
        return bytes == MISSING ? 0L : bytes;
    }

    int entries() {
        return bytesByMesh.size();
    }

    int maximumEntries() {
        return maximumEntries;
    }

    long retainedBytes() {
        return retainedBytes;
    }

    long maximumRetainedBytes() {
        return maximumRetainedBytes;
    }

    long upserts() {
        return upserts;
    }

    long replacements() {
        return replacements;
    }

    long removals() {
        return removals;
    }

    long removalMisses() {
        return removalMisses;
    }

    long resets() {
        return resets;
    }
}
