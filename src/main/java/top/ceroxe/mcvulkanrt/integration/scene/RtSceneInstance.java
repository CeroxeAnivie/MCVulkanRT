package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;

/** One frame's instance submission; it never owns mesh bytes or Minecraft objects. */
public record RtSceneInstance(
        long instanceId,
        long meshIdentity,
        long meshRevision,
        int layerId,
        RtRasterSemantic rasterSemantic,
        RtRenderIrTransform transform,
        boolean visible
) {
    public RtSceneInstance {
        if (instanceId == 0L || meshIdentity == 0L) {
            throw new IllegalArgumentException("instance and mesh identities must be non-zero");
        }
        if (meshRevision <= 0L || layerId < 0) {
            throw new IllegalArgumentException("instance metadata is outside its bounded range");
        }
        rasterSemantic = Objects.requireNonNull(rasterSemantic, "rasterSemantic");
        transform = Objects.requireNonNull(transform, "transform");
    }

    static RtSceneInstance fromSection(RtRenderIrSection section) {
        return new RtSceneInstance(
                section.sectionKey(), section.sectionKey(), section.geometryRevision(),
                section.layerId(), section.rasterSemantic(), section.transform(), true
        );
    }
}
