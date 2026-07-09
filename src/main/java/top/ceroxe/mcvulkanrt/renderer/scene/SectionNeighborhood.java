package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable section-local neighborhood used while building renderer-owned RT
 * geometry.
 *
 * <p>Vanilla block and fluid renderers sample world neighbors, not only the
 * six face-adjacent sections. Fluid corner heights and AO/light repair can ask
 * for positions such as {@code x + 1, z + 1} while the source voxel is on a
 * section edge. Keeping the neighborhood keyed by {@link SectionKey} lets the
 * mesher resolve those diagonal samples without holding Minecraft world
 * objects on worker threads.</p>
 */
public final class SectionNeighborhood {
    private static final int SECTION_SIZE = SectionVoxelSnapshot.SECTION_SIZE;

    private final SectionKey centerKey;
    private final Map<SectionKey, SectionVoxelSnapshot> snapshots;

    private SectionNeighborhood(SectionKey centerKey, Map<SectionKey, SectionVoxelSnapshot> snapshots) {
        this.centerKey = Objects.requireNonNull(centerKey, "centerKey");
        this.snapshots = Map.copyOf(Objects.requireNonNull(snapshots, "snapshots"));
    }

    public static SectionNeighborhood empty(SectionKey centerKey) {
        return new SectionNeighborhood(centerKey, Map.of());
    }

    public static SectionNeighborhood fromFaceNeighbors(
            SectionKey centerKey,
            Map<FaceDirection, SectionVoxelSnapshot> faceNeighbors
    ) {
        Objects.requireNonNull(centerKey, "centerKey");
        Objects.requireNonNull(faceNeighbors, "faceNeighbors");
        if (faceNeighbors.isEmpty()) {
            return empty(centerKey);
        }

        Map<SectionKey, SectionVoxelSnapshot> snapshots = new LinkedHashMap<>();
        for (Map.Entry<FaceDirection, SectionVoxelSnapshot> entry : faceNeighbors.entrySet()) {
            FaceDirection direction = Objects.requireNonNull(entry.getKey(), "neighbor direction");
            SectionVoxelSnapshot snapshot = Objects.requireNonNull(entry.getValue(), "neighbor snapshot");
            SectionKey expectedKey = new SectionKey(
                    centerKey.x() + direction.stepX(),
                    centerKey.y() + direction.stepY(),
                    centerKey.z() + direction.stepZ()
            );
            if (!snapshot.key().equals(expectedKey)) {
                throw new IllegalArgumentException(
                        "neighbor snapshot key mismatch for "
                                + direction
                                + ": expected "
                                + expectedKey
                                + ", got "
                                + snapshot.key()
                );
            }
            snapshots.put(expectedKey, snapshot);
        }
        return new SectionNeighborhood(centerKey, snapshots);
    }

    public static SectionNeighborhood fromSnapshots(
            SectionKey centerKey,
            Map<SectionKey, SectionVoxelSnapshot> neighborSnapshots
    ) {
        Objects.requireNonNull(centerKey, "centerKey");
        Objects.requireNonNull(neighborSnapshots, "neighborSnapshots");
        if (neighborSnapshots.isEmpty()) {
            return empty(centerKey);
        }

        Map<SectionKey, SectionVoxelSnapshot> snapshots = new LinkedHashMap<>();
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : neighborSnapshots.entrySet()) {
            SectionKey key = Objects.requireNonNull(entry.getKey(), "neighbor key");
            SectionVoxelSnapshot snapshot = Objects.requireNonNull(entry.getValue(), "neighbor snapshot");
            if (!key.equals(snapshot.key())) {
                throw new IllegalArgumentException("neighbor map key must match snapshot key");
            }
            if (key.equals(centerKey)) {
                continue;
            }
            snapshots.put(key, snapshot);
        }
        return new SectionNeighborhood(centerKey, snapshots);
    }

    public SectionKey centerKey() {
        return centerKey;
    }

    public SectionVoxelSnapshot snapshotAtLocalCoordinate(int x, int y, int z) {
        int sectionOffsetX = Math.floorDiv(x, SECTION_SIZE);
        int sectionOffsetY = Math.floorDiv(y, SECTION_SIZE);
        int sectionOffsetZ = Math.floorDiv(z, SECTION_SIZE);
        if (sectionOffsetX == 0 && sectionOffsetY == 0 && sectionOffsetZ == 0) {
            return null;
        }
        return snapshots.get(new SectionKey(
                centerKey.x() + sectionOffsetX,
                centerKey.y() + sectionOffsetY,
                centerKey.z() + sectionOffsetZ
        ));
    }

    public int wrapLocalX(int x) {
        return Math.floorMod(x, SECTION_SIZE);
    }

    public int wrapLocalY(int y) {
        return Math.floorMod(y, SECTION_SIZE);
    }

    public int wrapLocalZ(int z) {
        return Math.floorMod(z, SECTION_SIZE);
    }

    public Map<SectionKey, SectionVoxelSnapshot> snapshots() {
        return snapshots;
    }
}
