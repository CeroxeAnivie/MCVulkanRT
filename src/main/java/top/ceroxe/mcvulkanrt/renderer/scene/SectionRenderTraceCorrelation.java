package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded snapshot-identity correlation for asynchronous vanilla/RT traces.
 *
 * <p>Section keys are deliberately insufficient here: a dirty block, neighbor
 * lighting change, or fluid tick can replace a section while an earlier worker
 * build is still running. The complete render-relevant snapshot fingerprint is
 * therefore the correlation identity.</p>
 */
final class SectionRenderTraceCorrelation {
    private final int capacity;
    private final Map<Key, SectionRenderTrace> pending = new LinkedHashMap<>();

    SectionRenderTraceCorrelation(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
    }

    synchronized AttachResult attach(SectionVoxelSnapshot snapshot, SectionRenderTrace trace) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(trace, "trace");
        if (!snapshot.key().equals(trace.key())) {
            throw new IllegalArgumentException("trace key must match snapshot key");
        }
        Key key = keyOf(snapshot);
        boolean replacing = pending.containsKey(key);
        if (!replacing && pending.size() >= capacity) {
            return new AttachResult(key, false, false);
        }
        pending.put(key, trace);
        return new AttachResult(key, true, replacing);
    }

    synchronized Match take(SectionVoxelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Key key = keyOf(snapshot);
        return new Match(key, pending.remove(key));
    }

    synchronized int pendingCount() {
        return pending.size();
    }

    static Key keyOf(SectionVoxelSnapshot snapshot) {
        return new Key(snapshot.key(), fingerprint(snapshot));
    }

    static long fingerprint(SectionVoxelSnapshot snapshot) {
        long hash = 0xcbf29ce484222325L;
        hash = mix(hash, snapshot.key().x());
        hash = mix(hash, snapshot.key().y());
        hash = mix(hash, snapshot.key().z());
        for (int value : snapshot.blockStateIds()) hash = mix(hash, value);
        for (int value : snapshot.fluidBlockStateIds()) hash = mix(hash, value);
        for (int value : snapshot.fluidTypeIds()) hash = mix(hash, value);
        for (byte value : snapshot.fluidAmounts()) hash = mix(hash, Byte.toUnsignedInt(value));
        for (byte value : snapshot.fluidFlowX()) hash = mix(hash, Byte.toUnsignedInt(value));
        for (byte value : snapshot.fluidFlowZ()) hash = mix(hash, Byte.toUnsignedInt(value));
        for (int value : snapshot.mapColors()) hash = mix(hash, value);
        for (int value : snapshot.blockTintLayer0Colors()) hash = mix(hash, value);
        for (int value : snapshot.blockTintLayer1Colors()) hash = mix(hash, value);
        for (int value : snapshot.blockTintLayer2Colors()) hash = mix(hash, value);
        for (int value : snapshot.blockTintLayer3Colors()) hash = mix(hash, value);
        for (int value : snapshot.fluidMapColors()) hash = mix(hash, value);
        for (byte value : snapshot.lightEmissions()) hash = mix(hash, Byte.toUnsignedInt(value));
        for (byte value : snapshot.materialFlags()) hash = mix(hash, Byte.toUnsignedInt(value));
        for (byte value : snapshot.shadeBrightnesses()) hash = mix(hash, Byte.toUnsignedInt(value));
        SectionBoundarySnapshot boundary = snapshot.capturedBoundary();
        if (boundary != null) {
            hash = mixBoundary(hash, boundary);
        }
        return hash;
    }

    private static long mixBoundary(long hash, SectionBoundarySnapshot boundary) {
        for (int y = -1; y <= SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = -1; z <= SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = -1; x <= SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    if (!SectionBoundarySnapshot.containsGeometryCoordinate(x, y, z)) {
                        continue;
                    }
                    hash = mix(hash, boundary.blockStateIdAt(x, y, z));
                    hash = mix(hash, boundary.fluidBlockStateIdAt(x, y, z));
                    hash = mix(hash, boundary.fluidTypeIdAt(x, y, z));
                    hash = mix(hash, boundary.fluidAmountAt(x, y, z));
                    hash = mix(hash, boundary.geometryMaterialFlagsAt(x, y, z));
                }
            }
        }
        for (int y = -2; y <= SectionVoxelSnapshot.SECTION_SIZE + 1; y++) {
            for (int z = -2; z <= SectionVoxelSnapshot.SECTION_SIZE + 1; z++) {
                for (int x = -2; x <= SectionVoxelSnapshot.SECTION_SIZE + 1; x++) {
                    if (!SectionBoundarySnapshot.containsLightCoordinate(x, y, z)) {
                        continue;
                    }
                    hash = mix(hash, boundary.packedMapColorAt(x, y, z));
                    hash = mix(hash, boundary.lightEmissionAt(x, y, z));
                    hash = mix(hash, boundary.lightMaterialFlagsAt(x, y, z));
                    hash = mix(hash, boundary.shadeBrightnessAt(x, y, z));
                }
            }
        }
        return hash;
    }

    private static long mix(long hash, int value) {
        return (hash ^ Integer.toUnsignedLong(value)) * 0x100000001b3L;
    }

    record Key(SectionKey key, long snapshotFingerprint) {
    }

    record AttachResult(Key key, boolean accepted, boolean replaced) {
    }

    record Match(Key key, SectionRenderTrace vanillaTrace) {
        boolean matched() {
            return vanillaTrace != null;
        }
    }
}
