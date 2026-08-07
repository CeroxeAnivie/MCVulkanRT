package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;

/** Camera Section authority and overflow-safe squared-distance ordering for residency decisions. */
final class RtSectionResidencyPriority {
    private static final long SWAP_HYSTERESIS_DISTANCE_SQUARED = 64L;

    private int cameraSectionX;
    private int cameraSectionY;
    private int cameraSectionZ;
    private boolean ready;
    private long changes;

    void observe(RtFrameEnvironmentSnapshot environment) {
        if (environment == null || environment.camera() == null) return;
        RtFrameEnvironmentSnapshot.Camera camera = environment.camera();
        if (!camera.initialized() || !Double.isFinite(camera.positionX())
                || !Double.isFinite(camera.positionY()) || !Double.isFinite(camera.positionZ())) {
            return;
        }
        observeSection(
                blockToSection(camera.positionX()),
                blockToSection(camera.positionY()),
                blockToSection(camera.positionZ())
        );
    }

    void observeSection(int x, int y, int z) {
        if (!ready || x != cameraSectionX || y != cameraSectionY || z != cameraSectionZ) {
            cameraSectionX = x;
            cameraSectionY = y;
            cameraSectionZ = z;
            ready = true;
            changes++;
        }
    }

    boolean sufficientlyCloser(long candidateSectionKey, long residentSectionKey) {
        long candidate = distanceSquared(candidateSectionKey);
        long resident = distanceSquared(residentSectionKey);
        return candidate < resident
                && resident - candidate > SWAP_HYSTERESIS_DISTANCE_SQUARED;
    }

    long distanceSquared(long sectionKey) {
        long dx = (long) SectionPos.x(sectionKey) - cameraSectionX;
        long dy = (long) SectionPos.y(sectionKey) - cameraSectionY;
        long dz = (long) SectionPos.z(sectionKey) - cameraSectionZ;
        return saturatedSquare(dx) + saturatedSquare(dy) + saturatedSquare(dz);
    }

    boolean ready() {
        return ready;
    }

    long changes() {
        return changes;
    }

    int cameraSectionX() {
        return cameraSectionX;
    }

    int cameraSectionY() {
        return cameraSectionY;
    }

    int cameraSectionZ() {
        return cameraSectionZ;
    }

    private static long saturatedSquare(long value) {
        long magnitude = Math.abs(value);
        if (magnitude > 1_000_000_000L) return Long.MAX_VALUE / 3L;
        return magnitude * magnitude;
    }

    private static int blockToSection(double blockCoordinate) {
        double section = Math.floor(blockCoordinate / 16.0);
        if (section < Integer.MIN_VALUE || section > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("camera position is outside Section coordinate range");
        }
        return (int) section;
    }
}
