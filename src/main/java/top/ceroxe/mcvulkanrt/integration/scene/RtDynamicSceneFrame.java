package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.List;
import java.util.Objects;

/** Complete, immutable dynamic lane input for one extracted frame. */
public record RtDynamicSceneFrame(
        long frameSequence,
        long dynamicSceneRevision,
        long topologyRevision,
        long materialRevision,
        List<RtDynamicInstance> instances,
        List<RtDynamicMaterial> materials,
        List<RtDynamicTexture> textures
) {
    public RtDynamicSceneFrame {
        if (frameSequence < 0L || dynamicSceneRevision < 0L
                || topologyRevision < 0L || materialRevision < 0L) {
            throw new IllegalArgumentException("dynamic frame revisions must be non-negative");
        }
        instances = List.copyOf(Objects.requireNonNull(instances, "instances"));
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        textures = List.copyOf(Objects.requireNonNull(textures, "textures"));
    }
}
