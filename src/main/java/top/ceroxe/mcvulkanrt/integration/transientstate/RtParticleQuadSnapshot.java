package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-boundary copy of one particle payload; the hot capture path creates no record objects. */
public record RtParticleQuadSnapshot(
        double cameraX,
        double cameraY,
        double cameraZ,
        boolean translucent,
        int atlasLocationHash,
        float relativeX,
        float relativeY,
        float relativeZ,
        float rotationX,
        float rotationY,
        float rotationZ,
        float rotationW,
        float scale,
        float u0,
        float u1,
        float v0,
        float v1,
        int argb,
        int packedLight
) {
}
