package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import net.minecraft.core.SectionPos;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Byte- and section-bounded admission queue for section BLAS builds.
 *
 * <p>Insertion order defines the background policy while an explicit preferred-key
 * set provides the foreground lane. The queue owns accounting and eviction only;
 * worker execution and Vulkan resource lifetime remain outside this class.</p>
 */
class RtPendingBlasBuildQueue {
    private final LinkedHashMap<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
    private final int sectionCapacity;
    private final long maxBytes;
    private long pendingTriangles;
    private long pendingBytes;
    private long enqueuedSections;
    private long replacedSections;
    private long cancelledSections;
    private long evictedSections;
    private long membershipRevision;
    private final PackedSectionMembership.Builder membershipBuilder = PackedSectionMembership.builder(0);
    private PackedSectionMembership publishedMembership = PackedSectionMembership.empty();
    private long publishedMembershipRevision = -1L;

    RtPendingBlasBuildQueue() {
        this(Integer.MAX_VALUE, Long.MAX_VALUE);
    }

    RtPendingBlasBuildQueue(int maxSections, long maxBytes) {
        if (maxSections <= 0) {
            throw new IllegalArgumentException("maxSections must be positive");
        }
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        sectionCapacity = maxSections;
        this.maxBytes = maxBytes;
    }

    public int sectionCapacity() {
        return sectionCapacity;
    }

    public int initialSectionCapacity() {
        return sectionCapacity;
    }

    int availableSectionCapacity() {
        return Math.max(0, sectionCapacity - meshes.size());
    }

    public void enqueue(SectionTriangleMesh mesh) {
        enqueue(mesh, Set.of(), Set.of());
    }

    public void enqueue(
            SectionTriangleMesh mesh,
            Set<SectionKey> urgentSectionKeys,
            Set<SectionKey> preferredSectionKeys
    ) {
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(urgentSectionKeys, "urgentSectionKeys");
        Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
        if (mesh.triangleCount() <= 0) {
            throw new IllegalArgumentException("pending BLAS build mesh must contain triangles");
        }
        SectionTriangleMesh previous = meshes.put(mesh.key(), mesh);
        if (previous == null) {
            membershipRevision = Math.incrementExact(membershipRevision);
        }
        enqueuedSections++;
        pendingTriangles += mesh.triangleCount();
        pendingBytes += mesh.estimatedBytes();
        if (previous != null) {
            replacedSections++;
            pendingTriangles -= previous.triangleCount();
            pendingBytes -= previous.estimatedBytes();
        }
        evictOldestUntilWithinBudget(mesh.key(), urgentSectionKeys, preferredSectionKeys);
    }

    public boolean owns(SectionTriangleMesh mesh) {
        Objects.requireNonNull(mesh, "mesh");
        return meshes.get(mesh.key()) == mesh;
    }

    public boolean contains(SectionKey key) {
        return meshes.containsKey(Objects.requireNonNull(key, "key"));
    }

    public SectionTriangleMesh pollNext(
            int builtInPass,
            long trianglesInPass,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame
    ) {
        return pollNext(
                builtInPass, trianglesInPass, maxBuildsPerFrame, maxTrianglesPerFrame,
                0L, Long.MAX_VALUE, Set.of()
        );
    }

    public SectionTriangleMesh pollNext(
            int builtInPass,
            long trianglesInPass,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame,
            long bytesInPass,
            long maxBytesPerBatch
    ) {
        return pollNext(
                builtInPass, trianglesInPass, maxBuildsPerFrame, maxTrianglesPerFrame,
                bytesInPass, maxBytesPerBatch, Set.of()
        );
    }

    public SectionTriangleMesh pollNext(
            int builtInPass,
            long trianglesInPass,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame,
            long bytesInPass,
            long maxBytesPerBatch,
            Set<SectionKey> preferredSectionKeys
    ) {
        return pollNext(
                builtInPass,
                trianglesInPass,
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                bytesInPass,
                maxBytesPerBatch,
                Set.of(),
                preferredSectionKeys
        );
    }

    public SectionTriangleMesh pollNext(
            int builtInPass,
            long trianglesInPass,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame,
            long bytesInPass,
            long maxBytesPerBatch,
            Set<SectionKey> urgentSectionKeys,
            Set<SectionKey> preferredSectionKeys
    ) {
        if (builtInPass >= maxBuildsPerFrame || meshes.isEmpty()) {
            return null;
        }
        if (bytesInPass < 0L || maxBytesPerBatch <= 0L) {
            throw new IllegalArgumentException("pending BLAS byte budget must be positive");
        }
        Objects.requireNonNull(urgentSectionKeys, "urgentSectionKeys");
        Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
        SectionTriangleMesh mesh = preferredMesh(urgentSectionKeys);
        if (mesh == null) {
            mesh = preferredMesh(preferredSectionKeys);
        }
        if (mesh == null) {
            mesh = meshes.entrySet().iterator().next().getValue();
        }
        if (builtInPass > 0 && trianglesInPass + mesh.triangleCount() > maxTrianglesPerFrame) {
            return null;
        }
        if (builtInPass > 0 && bytesInPass + mesh.estimatedBytes() > maxBytesPerBatch) {
            return null;
        }
        meshes.remove(mesh.key());
        membershipRevision = Math.incrementExact(membershipRevision);
        pendingTriangles -= mesh.triangleCount();
        pendingBytes -= mesh.estimatedBytes();
        return mesh;
    }

    boolean hasPreferred(Set<SectionKey> preferredSectionKeys) {
        return preferredCount(preferredSectionKeys) > 0;
    }

    int preferredCount(Set<SectionKey> preferredSectionKeys) {
        Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
        int preferred = 0;
        for (SectionKey key : preferredSectionKeys) {
            if (meshes.containsKey(key)) {
                preferred++;
            }
        }
        return preferred;
    }

    int preferredCount(PackedSectionMembership preferredSectionKeys) {
        Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
        int preferred = 0;
        for (SectionKey key : meshes.keySet()) {
            if (preferredSectionKeys.containsPacked(SectionPos.asLong(key.x(), key.y(), key.z()))) {
                preferred++;
            }
        }
        return preferred;
    }

    private SectionTriangleMesh preferredMesh(Set<SectionKey> preferredSectionKeys) {
        for (SectionKey key : preferredSectionKeys) {
            SectionTriangleMesh mesh = meshes.get(key);
            if (mesh != null) {
                return mesh;
            }
        }
        return null;
    }

    public boolean cancel(SectionKey key) {
        Objects.requireNonNull(key, "key");
        SectionTriangleMesh removed = meshes.remove(key);
        if (removed == null) {
            return false;
        }
        cancelledSections++;
        membershipRevision = Math.incrementExact(membershipRevision);
        pendingTriangles -= removed.triangleCount();
        pendingBytes -= removed.estimatedBytes();
        return true;
    }

    void clear() {
        cancelledSections += meshes.size();
        if (!meshes.isEmpty()) {
            membershipRevision = Math.incrementExact(membershipRevision);
        }
        meshes.clear();
        pendingTriangles = 0L;
        pendingBytes = 0L;
    }

    public boolean isEmpty() {
        return meshes.isEmpty();
    }

    public int size() {
        return meshes.size();
    }

    Set<SectionKey> snapshotKeys() {
        return Set.copyOf(meshes.keySet());
    }

    PackedSectionMembership snapshotMembership() {
        if (publishedMembershipRevision != membershipRevision) {
            membershipBuilder.reset(meshes.size());
            for (SectionKey key : meshes.keySet()) {
                membershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            publishedMembership = membershipBuilder.buildCanonical(publishedMembership);
            publishedMembershipRevision = membershipRevision;
        }
        return publishedMembership;
    }

    long membershipRevision() {
        return membershipRevision;
    }

    public long pendingTriangles() {
        return pendingTriangles;
    }

    public long pendingBytes() {
        return pendingBytes;
    }

    public long enqueuedSections() {
        return enqueuedSections;
    }

    public long replacedSections() {
        return replacedSections;
    }

    public long cancelledSections() {
        return cancelledSections;
    }

    public long evictedSections() {
        return evictedSections;
    }

    private void evictOldestUntilWithinBudget(
            SectionKey newestKey,
            Set<SectionKey> urgentSectionKeys,
            Set<SectionKey> preferredSectionKeys
    ) {
        while ((meshes.size() > sectionCapacity || pendingBytes > maxBytes) && meshes.size() > 1) {
            Map.Entry<SectionKey, SectionTriangleMesh> eldest = oldestEvictableEntry(
                    newestKey,
                    urgentSectionKeys,
                    preferredSectionKeys,
                    true
            );
            if (eldest == null) {
                /* A large bootstrap can exceed the queue even when every entry is foreground. */
                eldest = oldestEvictableEntry(newestKey, urgentSectionKeys, preferredSectionKeys, false);
            }
            if (eldest == null) {
                return;
            }
            SectionTriangleMesh evicted = eldest.getValue();
            meshes.remove(eldest.getKey());
            membershipRevision = Math.incrementExact(membershipRevision);
            pendingTriangles -= evicted.triangleCount();
            pendingBytes -= evicted.estimatedBytes();
            evictedSections++;
        }
    }

    private Map.Entry<SectionKey, SectionTriangleMesh> oldestEvictableEntry(
            SectionKey newestKey,
            Set<SectionKey> urgentSectionKeys,
            Set<SectionKey> preferredSectionKeys,
            boolean backgroundOnly
    ) {
        for (Map.Entry<SectionKey, SectionTriangleMesh> entry : meshes.entrySet()) {
            SectionKey key = entry.getKey();
            if (key.equals(newestKey)) {
                continue;
            }
            boolean foreground = urgentSectionKeys.contains(key) || preferredSectionKeys.contains(key);
            if (!backgroundOnly || !foreground) {
                return entry;
            }
        }
        return null;
    }

}
