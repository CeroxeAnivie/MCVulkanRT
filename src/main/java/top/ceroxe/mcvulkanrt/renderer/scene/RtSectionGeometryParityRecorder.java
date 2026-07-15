package top.ceroxe.mcvulkanrt.renderer.scene;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded smoke-only evidence recorder for locating terrain-shape divergence.
 *
 * <p>A visual mismatch cannot be assigned to the bridge, mesher, or RT
 * transform from a screenshot. This recorder compares equivalent immutable
 * section payloads by key before any GPU work and records the local mesh
 * extent generated from that payload. It is intentionally disabled unless the
 * takeover flight recorder is enabled.</p>
 */
public final class RtSectionGeometryParityRecorder {
    private static final int MAX_TRACKED_SECTIONS = 128;
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final Map<SectionKey, Evidence> EVIDENCE = ENABLED ? new ConcurrentHashMap<>() : Map.of();
    private static final AtomicLong workerSnapshots = new AtomicLong();
    private static final AtomicLong fallbackSnapshots = new AtomicLong();
    private static final AtomicLong matchingPairs = new AtomicLong();
    private static final AtomicLong mismatchingPairs = new AtomicLong();
    private static final AtomicLong meshes = new AtomicLong();
    private static final AtomicLong invalidMeshExtents = new AtomicLong();

    private RtSectionGeometryParityRecorder() {
    }

    public static void reset() {
        if (!ENABLED) {
            return;
        }
        EVIDENCE.clear();
        workerSnapshots.set(0L);
        fallbackSnapshots.set(0L);
        matchingPairs.set(0L);
        mismatchingPairs.set(0L);
        meshes.set(0L);
        invalidMeshExtents.set(0L);
    }

    public static void recordWorkerSnapshot(SectionVoxelSnapshot snapshot) {
        recordSnapshot("workerRegion", snapshot, true);
    }

    public static void recordFallbackSnapshot(SectionVoxelSnapshot snapshot) {
        recordSnapshot("renderThreadLevelChunk", snapshot, false);
    }

    public static void recordMesh(SectionVoxelSnapshot snapshot, SectionTriangleMesh mesh) {
        if (!ENABLED || snapshot == null || mesh == null) {
            return;
        }
        Evidence evidence = evidenceFor(snapshot.key());
        if (evidence == null) {
            return;
        }
        MeshSignature signature = MeshSignature.from(mesh);
        meshes.incrementAndGet();
        if (!signature.localBoundsWithinSection()) {
            invalidMeshExtents.incrementAndGet();
            MCVulkanRT.LOGGER.warn(
                    "rt geometry parity: edge=meshOutsideSection, key={}, mesh={}, expectedWorldOrigin=({}, {}, {})",
                    snapshot.key(), signature,
                    snapshot.key().x() * SectionVoxelSnapshot.SECTION_SIZE,
                    snapshot.key().y() * SectionVoxelSnapshot.SECTION_SIZE,
                    snapshot.key().z() * SectionVoxelSnapshot.SECTION_SIZE
            );
        }
        synchronized (evidence) {
            evidence.mesh = signature;
            emitIfReady(snapshot.key(), evidence);
        }
    }

    private static void recordSnapshot(String source, SectionVoxelSnapshot snapshot, boolean worker) {
        if (!ENABLED || snapshot == null) {
            return;
        }
        Evidence evidence = evidenceFor(snapshot.key());
        if (evidence == null) {
            return;
        }
        VoxelSignature signature = VoxelSignature.from(snapshot);
        if (worker) {
            workerSnapshots.incrementAndGet();
        } else {
            fallbackSnapshots.incrementAndGet();
        }
        synchronized (evidence) {
            if (worker) {
                evidence.worker = signature;
            } else {
                evidence.fallback = signature;
            }
            emitIfReady(snapshot.key(), evidence);
        }
    }

    private static Evidence evidenceFor(SectionKey key) {
        Evidence existing = EVIDENCE.get(key);
        if (existing != null) {
            return existing;
        }
        if (EVIDENCE.size() >= MAX_TRACKED_SECTIONS) {
            return null;
        }
        Evidence created = new Evidence();
        Evidence raced = EVIDENCE.putIfAbsent(key, created);
        return raced == null ? created : raced;
    }

    private static void emitIfReady(SectionKey key, Evidence evidence) {
        if (evidence.emitted || evidence.worker == null || evidence.fallback == null || evidence.mesh == null) {
            return;
        }
        evidence.emitted = true;
        boolean match = evidence.worker.equals(evidence.fallback);
        if (match) {
            matchingPairs.incrementAndGet();
        } else {
            mismatchingPairs.incrementAndGet();
        }
        MCVulkanRT.LOGGER.info(
                "rt geometry parity: T={}ms, key={}, worker={}, fallback={}, voxelMatch={}, mesh={}, expectedWorldOrigin=({}, {}, {})",
                RtTakeoverTimeline.elapsedMillis(),
                key,
                evidence.worker,
                evidence.fallback,
                match,
                evidence.mesh,
                key.x() * SectionVoxelSnapshot.SECTION_SIZE,
                key.y() * SectionVoxelSnapshot.SECTION_SIZE,
                key.z() * SectionVoxelSnapshot.SECTION_SIZE
        );
    }

    public static String summary() {
        return "workerSnapshots=" + workerSnapshots.get()
                + ",fallbackSnapshots=" + fallbackSnapshots.get()
                + ",matchingPairs=" + matchingPairs.get()
                + ",mismatchingPairs=" + mismatchingPairs.get()
                + ",meshes=" + meshes.get()
                + ",invalidMeshExtents=" + invalidMeshExtents.get()
                + ",tracked=" + EVIDENCE.size();
    }

    private static final class Evidence {
        private VoxelSignature worker;
        private VoxelSignature fallback;
        private MeshSignature mesh;
        private boolean emitted;
    }

    private record VoxelSignature(long fingerprint, int solidCount, int fluidCount, Bounds occupiedBounds) {
        private static VoxelSignature from(SectionVoxelSnapshot snapshot) {
            int[] states = snapshot.blockStateIds();
            byte[] fluids = snapshot.fluidAmounts();
            byte[] flags = snapshot.materialFlags();
            long fingerprint = 0xcbf29ce484222325L;
            int solid = 0;
            int fluid = 0;
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (int index = 0; index < SectionVoxelSnapshot.BLOCKS_PER_SECTION; index++) {
                int state = states[index];
                int amount = Byte.toUnsignedInt(fluids[index]);
                int materialFlags = Byte.toUnsignedInt(flags[index]);
                fingerprint = mix(fingerprint, state);
                fingerprint = mix(fingerprint, amount);
                fingerprint = mix(fingerprint, materialFlags);
                boolean occupied = (materialFlags & SectionVoxelSnapshot.FLAG_AIR) == 0 || amount > 0;
                if (occupied) {
                    solid++;
                    int x = index & 15;
                    int z = (index >>> 4) & 15;
                    int y = index >>> 8;
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    minZ = Math.min(minZ, z);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                    maxZ = Math.max(maxZ, z);
                }
                if (amount > 0) {
                    fluid++;
                }
            }
            Bounds bounds = solid == 0
                    ? Bounds.emptyBounds()
                    : new Bounds(minX, minY, minZ, maxX, maxY, maxZ, false);
            return new VoxelSignature(fingerprint, solid, fluid, bounds);
        }

        private static long mix(long hash, int value) {
            return (hash ^ Integer.toUnsignedLong(value)) * 0x100000001b3L;
        }
    }

    private record MeshSignature(int faces, int triangles, Bounds fixedPointBounds) {
        private static MeshSignature from(SectionTriangleMesh mesh) {
            short[] positions = mesh.vertexPositions();
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (int index = 0; index < positions.length; index += 3) {
                int x = positions[index];
                int y = positions[index + 1];
                int z = positions[index + 2];
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
            }
            Bounds bounds = positions.length == 0
                    ? Bounds.emptyBounds()
                    : new Bounds(minX, minY, minZ, maxX, maxY, maxZ, false);
            return new MeshSignature(mesh.faceCount(), mesh.triangleCount(), bounds);
        }

        private boolean localBoundsWithinSection() {
            return fixedPointBounds.empty
                    || (fixedPointBounds.minX >= 0 && fixedPointBounds.minY >= 0 && fixedPointBounds.minZ >= 0
                    && fixedPointBounds.maxX <= SectionVoxelSnapshot.SECTION_SIZE * SectionTriangleMesh.POSITION_SCALE
                    && fixedPointBounds.maxY <= SectionVoxelSnapshot.SECTION_SIZE * SectionTriangleMesh.POSITION_SCALE
                    && fixedPointBounds.maxZ <= SectionVoxelSnapshot.SECTION_SIZE * SectionTriangleMesh.POSITION_SCALE);
        }
    }

    private record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean empty) {
        private static Bounds emptyBounds() {
            return new Bounds(0, 0, 0, 0, 0, 0, true);
        }

        private Bounds include(int x, int y, int z) {
            if (empty) {
                return new Bounds(x, y, z, x, y, z, false);
            }
            return new Bounds(
                    Math.min(minX, x), Math.min(minY, y), Math.min(minZ, z),
                    Math.max(maxX, x), Math.max(maxY, y), Math.max(maxZ, z), false
            );
        }
    }
}
