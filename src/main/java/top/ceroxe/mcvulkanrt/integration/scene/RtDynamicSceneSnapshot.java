package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Collections;
import java.util.Map;

/** Immutable active dynamic scene publication. */
public final class RtDynamicSceneSnapshot {
    private final long frameSequence;
    private final long dynamicSceneRevision;
    private final long topologyRevision;
    private final long materialRevision;
    private final long sourceFrameSequence;
    private final Map<Long, RtDynamicInstance> instances;
    private final Map<Long, RtDynamicMaterial> materials;
    private final Map<Long, RtDynamicTexture> textures;
    private final long fingerprint;

    RtDynamicSceneSnapshot(
            long frameSequence,
            long dynamicSceneRevision,
            long topologyRevision,
            long materialRevision,
            long sourceFrameSequence,
            Map<Long, RtDynamicInstance> instances,
            Map<Long, RtDynamicMaterial> materials,
            Map<Long, RtDynamicTexture> textures,
            long fingerprint
    ) {
        this.frameSequence = frameSequence;
        this.dynamicSceneRevision = dynamicSceneRevision;
        this.topologyRevision = topologyRevision;
        this.materialRevision = materialRevision;
        if (sourceFrameSequence < 0L) {
            throw new IllegalArgumentException("source frame sequence must be non-negative");
        }
        this.sourceFrameSequence = sourceFrameSequence;
        this.instances = Collections.unmodifiableMap(instances);
        this.materials = Collections.unmodifiableMap(materials);
        this.textures = Collections.unmodifiableMap(textures);
        this.fingerprint = fingerprint;
    }

    RtDynamicSceneSnapshot(
            long frameSequence,
            long dynamicSceneRevision,
            long topologyRevision,
            long materialRevision,
            Map<Long, RtDynamicInstance> instances,
            Map<Long, RtDynamicMaterial> materials,
            Map<Long, RtDynamicTexture> textures,
            long fingerprint
    ) {
        this(frameSequence, dynamicSceneRevision, topologyRevision, materialRevision,
                frameSequence, instances, materials, textures, fingerprint);
    }

    public long frameSequence() { return frameSequence; }
    public long dynamicSceneRevision() { return dynamicSceneRevision; }
    public long topologyRevision() { return topologyRevision; }
    public long materialRevision() { return materialRevision; }
    public long sourceFrameSequence() { return sourceFrameSequence; }
    public Map<Long, RtDynamicInstance> instances() { return instances; }
    public Map<Long, RtDynamicMaterial> materials() { return materials; }
    public Map<Long, RtDynamicTexture> textures() { return textures; }
    public long fingerprint() { return fingerprint; }
}
