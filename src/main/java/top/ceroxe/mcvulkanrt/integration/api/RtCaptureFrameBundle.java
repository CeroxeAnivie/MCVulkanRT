package top.ceroxe.mcvulkanrt.integration.api;

import top.ceroxe.mcvulkanrt.RtClientRuntimeProfile;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedGeometryRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.capture.RtResolvedTexture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasPayloadCapture;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneSnapshot;

/**
 * One render-thread capture boundary for the API lane.
 *
 * <p>The individual publications are immutable, but reading them at different points in the
 * frame used to let the asynchronous worker combine a new persistent snapshot with an older
 * dynamic source frame. This bundle is the only object admitted to the worker and therefore makes
 * that pairing explicit and auditable.</p>
 */
public record RtCaptureFrameBundle(
        RtPersistentSceneSnapshot persistent,
        RtDynamicSceneSnapshot dynamic,
        RtResolvedTexture texture,
        RtPreparedSceneSnapshot preparedGeometry
) {
    /** Captures all current immutable publications on the render thread. */
    public static RtCaptureFrameBundle capture() {
        return new RtCaptureFrameBundle(
                RtPersistentSceneRuntime.snapshot(),
                RtDynamicSceneRuntime.snapshot(),
                RtVanillaBlockAtlasPayloadCapture.latest(),
                RtPreparedGeometryRuntime.latest()
        );
    }

    public boolean complete() {
        return persistent != null && dynamic != null && texture != null
                && (RtClientRuntimeProfile.current() != RtClientRuntimeProfile.G6_WORLD_COMPOSITION
                || preparedGeometry != null);
    }

    public long sourceFrameSequence() {
        return persistent == null ? -1L : persistent.frameSequence();
    }

    public long persistentSceneRevision() {
        return persistent == null ? -1L : persistent.sourceSceneRevision();
    }

    /**
     * Compares only API-owned resource identity. Camera/frame-only changes deliberately do not
     * create a scene transaction; actor/transient deltas are compared by immutable identity.
     */
    public boolean sameTranslatableContent(RtCaptureFrameBundle other) {
        if (other == null || !complete() || !other.complete()) return false;
        return texture == other.texture
                && persistent.meshes() == other.persistent.meshes()
                && persistent.instances() == other.persistent.instances()
                && persistent.materials() == other.persistent.materials()
                && persistent.textures() == other.persistent.textures()
                && dynamic.instances() == other.dynamic.instances()
                && dynamic.materials() == other.dynamic.materials()
                && dynamic.textures() == other.dynamic.textures()
                && preparedGeometry == other.preparedGeometry;
    }
}
