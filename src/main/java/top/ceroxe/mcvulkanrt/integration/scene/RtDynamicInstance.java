package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Objects;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;

/** One dynamic instance submission; mesh bytes remain owned by the persistent G2 compiler. */
public record RtDynamicInstance(
        long instanceId,
        long instanceRevision,
        long meshIdentity,
        long meshRevision,
        long materialId,
        long materialRevision,
        int layerId,
        RtRasterSemantic rasterSemantic,
        RtRenderIrTransform transform,
        boolean visible
) {
    public RtDynamicInstance {
        if (instanceId == 0L || meshIdentity == 0L || materialId == 0L) {
            throw new IllegalArgumentException("dynamic identities must be non-zero");
        }
        if (instanceRevision < 0L || meshRevision <= 0L || materialRevision < 0L || layerId < 0) {
            throw new IllegalArgumentException("dynamic revisions or layer are outside bounds");
        }
        rasterSemantic = Objects.requireNonNull(rasterSemantic, "rasterSemantic");
        transform = Objects.requireNonNull(transform, "transform");
    }

    static RtDynamicInstance fromSection(RtRenderIrSection section, long instanceRevision) {
        return new RtDynamicInstance(
                section.sectionKey(), instanceRevision, section.sectionKey(), section.geometryRevision(),
                section.material().materialId(), section.materialRevision(), section.layerId(),
                section.rasterSemantic(), section.transform(), true
        );
    }
}
