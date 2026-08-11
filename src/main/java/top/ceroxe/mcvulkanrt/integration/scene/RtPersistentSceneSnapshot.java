package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Map;
import java.util.Set;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;

/** Immutable publication of persistent meshes plus the current frame's instance stream. */
public final class RtPersistentSceneSnapshot {
    private final long frameSequence;
    private final long sourceSceneRevision;
    private final long sceneRevision;
    private final RtRenderIrCamera camera;
    private final Map<Long, RtPersistentMesh> meshes;
    private final Map<Long, RtSceneInstance> instances;
    private final Map<Long, RtMaterialBinding> materials;
    private final Set<Long> textures;
    private final long residentBytes;
    private final long fingerprint;

    private RtPersistentSceneSnapshot(
            long frameSequence,
            long sourceSceneRevision,
            long sceneRevision,
            RtRenderIrCamera camera,
            Map<Long, RtPersistentMesh> meshes,
            Map<Long, RtSceneInstance> instances,
            Map<Long, RtMaterialBinding> materials,
            Set<Long> textures,
            long residentBytes,
            long fingerprint
    ) {
        this.frameSequence = frameSequence;
        if (sourceSceneRevision < 0L) {
            throw new IllegalArgumentException("source scene revision must not be negative");
        }
        this.sourceSceneRevision = sourceSceneRevision;
        this.sceneRevision = sceneRevision;
        this.camera = java.util.Objects.requireNonNull(camera, "camera");
        // The compiler passes maps that it has already copied and wrapped. Keeping those
        // persistent views shared is what makes an unchanged 16k-mesh scene cheap per frame.
        this.meshes = java.util.Objects.requireNonNull(meshes, "meshes");
        this.instances = java.util.Objects.requireNonNull(instances, "instances");
        this.materials = java.util.Objects.requireNonNull(materials, "materials");
        this.textures = java.util.Objects.requireNonNull(textures, "textures");
        this.residentBytes = residentBytes;
        this.fingerprint = fingerprint;
    }

    static RtPersistentSceneSnapshot trusted(
            long frameSequence,
            long sourceSceneRevision,
            long sceneRevision,
            RtRenderIrCamera camera,
            Map<Long, RtPersistentMesh> meshes,
            Map<Long, RtSceneInstance> instances,
            Map<Long, RtMaterialBinding> materials,
            Set<Long> textures,
            long residentBytes,
            long fingerprint
    ) {
        return new RtPersistentSceneSnapshot(
                frameSequence, sourceSceneRevision, sceneRevision, camera, meshes, instances, materials, textures,
                residentBytes, fingerprint
        );
    }

    public long frameSequence() {
        return frameSequence;
    }

    /** Revision of the source Render IR scene, distinct from the API publication revision. */
    public long sourceSceneRevision() {
        return sourceSceneRevision;
    }

    public long sceneRevision() {
        return sceneRevision;
    }

    public RtRenderIrCamera camera() {
        return camera;
    }

    public Map<Long, RtPersistentMesh> meshes() {
        return meshes;
    }

    public Map<Long, RtSceneInstance> instances() {
        return instances;
    }

    public Map<Long, RtMaterialBinding> materials() {
        return materials;
    }

    public Set<Long> textures() {
        return textures;
    }

    public long residentBytes() {
        return residentBytes;
    }

    public long fingerprint() {
        return fingerprint;
    }
}
