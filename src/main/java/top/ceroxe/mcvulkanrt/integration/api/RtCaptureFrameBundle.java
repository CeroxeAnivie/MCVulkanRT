package top.ceroxe.mcvulkanrt.integration.api;

import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasPayloadCapture;

/**
 * The only scene publication admitted to the API worker.
 *
 * <p>Capture-first already owns a complete immutable closure of the final Minecraft draw list.
 * Keeping that closure intact here is deliberate: no persistent/dynamic snapshots, semantic
 * owners, or revision-coupled middle queues can reintroduce stale joins or artificial latency.</p>
 */
public record RtCaptureFrameBundle(
        RtRenderIr terrain,
        RtResolvedTexture terrainTexture,
        RtPreparedSceneSnapshot prepared
) {
    public static RtCaptureFrameBundle capture() {
        return capture(false);
    }

    /**
     * Captures the closure used by the active runtime topology.  World composition is a visual
     * replacement, so it must consume the stationary image-gated terrain publication; the live
     * runtime publication is intentionally retained for the provider-only topology.
     */
    public static RtCaptureFrameBundle capture(boolean imageGatedTerrain) {
        return new RtCaptureFrameBundle(
                imageGatedTerrain
                        ? RtTerrainCaptureRuntime.latestImageRenderIr()
                        : RtTerrainCaptureRuntime.latestRuntimeRenderIr(),
                RtVanillaBlockAtlasPayloadCapture.latest(),
                RtPreparedGeometryRuntime.latest());
    }

    public boolean complete() {
        return terrainComplete() && prepared != null
                && prepared.meshCount() == prepared.instanceCount()
                // Prepared features are finalized after terrain extraction. A prepared frame
                // from the past can never authorize a newer terrain image.
                && frameAligned(terrain.frameSequence(), prepared.frameSequence());
    }

    /** Persistent terrain/image closure, independent from per-frame prepared geometry. */
    public boolean terrainComplete() {
        return terrain != null && terrainTexture != null
                && terrain.camera() != null
                && !terrain.sections().isEmpty();
    }

    static boolean frameAligned(long terrainFrame, long preparedFrame) {
        if (terrainFrame <= 0L || preparedFrame <= 0L) return false;
        // Prepared features are finalized after terrain extraction. A prepared frame from the
        // past can therefore never authorize a newer terrain image: that is the exact stale-world
        // pairing that presents broken chunks during camera motion.
        return preparedFrame >= terrainFrame;
    }

    public long sourceFrameSequence() {
        return terrain == null ? -1L : terrain.frameSequence();
    }

    public long sceneRevision() {
        return terrain == null ? -1L : terrain.sceneRevision();
    }

    public boolean sameTranslatableContent(RtCaptureFrameBundle other) {
        return other != null && complete() && other.complete()
                && sameTerrainContent(other)
                && prepared.sceneRevision() == other.prepared.sceneRevision()
                && prepared.resourceGeneration() == other.prepared.resourceGeneration()
                && prepared.frameSequence() == other.prepared.frameSequence();
    }

    /**
     * Persistent world identity used by the G6 presentation gate.
     *
     * <p>Prepared geometry is intentionally excluded. Entities, particles and other final
     * draws may change every frame without invalidating an already complete terrain image. A
     * terrain scene or texture generation change, however, must force a new Provider completion
     * before the RT image can replace vanilla again.</p>
     */
    public boolean sameTerrainContent(RtCaptureFrameBundle other) {
        return other != null && terrainComplete() && other.terrainComplete()
                && terrain.sceneRevision() == other.terrain.sceneRevision()
                && terrainTexture.revision() == other.terrainTexture.revision()
                && terrainTexture.contentFingerprint() == other.terrainTexture.contentFingerprint();
    }
}
