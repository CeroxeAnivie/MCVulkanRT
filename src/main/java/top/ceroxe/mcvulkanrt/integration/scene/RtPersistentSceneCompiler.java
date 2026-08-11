package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;

/**
 * Backend-neutral persistent scene compiler for the second cumulative gate.
 *
 * <p>Geometry changes are lifecycle events, not per-frame uploads. A frame only replaces the
 * instance stream and camera while unchanged mesh revisions reuse their immutable resources. The
 * compile method validates the complete candidate first and publishes exactly one new snapshot,
 * so a malformed frame cannot partially mutate the previously accepted scene.</p>
 */
public final class RtPersistentSceneCompiler {
    public static final int MAX_MESHES = 16_384;
    public static final int MAX_INSTANCES = 16_384;
    public static final int MAX_MATERIALS = 4_096;
    public static final int MAX_TEXTURES = 4_096;
    public static final long MAX_RESIDENT_BYTES = 512L * 1024L * 1024L;

    private final Map<Long, RtPersistentMesh> meshes = new LinkedHashMap<>();
    private final Map<Long, RtSceneInstance> instances = new LinkedHashMap<>();
    private final Map<Long, RtMaterialBinding> materials = new LinkedHashMap<>();
    private final Set<Long> textures = new LinkedHashSet<>();
    private Map<Long, RtPersistentMesh> publishedMeshes = Collections.emptyMap();
    private Map<Long, RtSceneInstance> publishedInstances = Collections.emptyMap();
    private Map<Long, RtMaterialBinding> publishedMaterials = Collections.emptyMap();
    private Set<Long> publishedTextures = Collections.emptySet();
    private RtPersistentSceneSnapshot publishedSnapshot;
    private long residentBytes;
    private long sceneRevision;
    private long lastInputSceneRevision = -1L;
    private long lastFrameSequence = -1L;
    private long lastFrameFingerprint;
    private long lastGeometryFingerprint;
    private java.util.List<RtRenderIrSection> lastInputSections = java.util.List.of();
    private long createdMeshes;
    private long reusedMeshes;
    private long replacedMeshes;
    private long destroyedMeshes;
    private long rejectedFrames;
    private long trustedSectionReuses;
    private long exactContentComparisons;
    private long exactContentComparisonBytes;
    private RtSceneFailureCode lastFailure = RtSceneFailureCode.NONE;

    public synchronized RtSceneCompileResult compile(RtRenderIr frame) {
        if (frame == null) return reject(RtSceneFailureCode.MISSING_FRAME, "frame is null");
        if (lastFrameSequence >= 0L) {
            if (lastInputSceneRevision >= 0L
                    && frame.sceneRevision() < lastInputSceneRevision) {
                return reject(RtSceneFailureCode.STALE_SCENE_REVISION,
                        "scene revision regressed: " + frame.sceneRevision()
                                + " < " + lastInputSceneRevision);
            }
            if (frame.frameSequence() < lastFrameSequence) {
                return reject(RtSceneFailureCode.STALE_FRAME,
                        "frame sequence regressed: " + frame.frameSequence()
                                + " < " + lastFrameSequence);
            }
            if (frame.frameSequence() == lastFrameSequence) {
                if (frame.sections() == lastInputSections
                        && sameCamera(publishedSnapshot == null ? null : publishedSnapshot.camera(),
                        frame.camera())) {
                    lastFailure = RtSceneFailureCode.NONE;
                    return RtSceneCompileResult.pass(publishedSnapshot, "idempotent frame reuse");
                }
                if (!samePublishedFrame(frame)) {
                    return reject(RtSceneFailureCode.FRAME_SEQUENCE_CONFLICT,
                            "same frame sequence carries different Render IR content");
                }
                lastFailure = RtSceneFailureCode.NONE;
                return RtSceneCompileResult.pass(publishedSnapshot, "idempotent frame reuse");
            }
        }

        // Capture-first publishes one immutable section list for every geometry revision. A
        // camera-only frame must not rebuild 1,500+ instance records or re-check mesh bytes.
        // Reference identity is deliberate: a newly supplied list still takes the full path,
        // preserving detection of same-revision content and transform changes from other hosts.
        if (publishedSnapshot != null
                && frame.sceneRevision() == lastInputSceneRevision
                && frame.sections() == lastInputSections) {
            boolean cameraChanged = !sameCamera(publishedSnapshot.camera(), frame.camera());
            if (cameraChanged) sceneRevision = increment(sceneRevision);
            lastFrameSequence = frame.frameSequence();
            lastInputSceneRevision = frame.sceneRevision();
            lastInputSections = frame.sections();
            lastFrameFingerprint = frameFingerprint(frame, lastGeometryFingerprint);
            lastFailure = RtSceneFailureCode.NONE;
            publishedSnapshot = RtPersistentSceneSnapshot.trusted(
                    frame.frameSequence(), frame.sceneRevision(), sceneRevision, frame.camera(), publishedMeshes,
                    publishedInstances, publishedMaterials, publishedTextures, residentBytes,
                    lastFrameFingerprint);
            return RtSceneCompileResult.pass(publishedSnapshot,
                    cameraChanged ? "camera-only scene update" : "unchanged scene reuse");
        }

        Map<Long, RtPersistentMesh> stagedMeshes = new LinkedHashMap<>();
        Map<Long, RtMaterialBinding> stagedMaterials = new LinkedHashMap<>();
        Set<Long> stagedTextures = new LinkedHashSet<>();
        Map<Long, RtSceneInstance> stagedInstances = new LinkedHashMap<>();
        Set<Long> frameInstanceIds = new LinkedHashSet<>();
        long projectedBytes = residentBytes;
        long frameReuses = 0L;
        long geometryFingerprint = geometryFingerprintSeed(frame.sections().size());

        try {
            if (frame.sections().size() > MAX_INSTANCES) {
                return reject(RtSceneFailureCode.INSTANCE_LIMIT,
                        "instance count exceeds bound: " + frame.sections().size());
            }
            for (RtRenderIrSection section : frame.sections()) {
                if (section.sectionKey() == 0L) {
                    return reject(RtSceneFailureCode.EMPTY_GEOMETRY_IDENTITY,
                            "section identity is zero");
                }
                if (section.geometryRevision() <= 0L) {
                    return reject(RtSceneFailureCode.INVALID_GEOMETRY_REVISION,
                            "geometry revision must be positive for identity=" + section.sectionKey());
                }
                if (!frameInstanceIds.add(section.sectionKey())) {
                    return reject(RtSceneFailureCode.DUPLICATE_INSTANCE_ID,
                            "Render IR cannot represent duplicate instance identity="
                                    + section.sectionKey());
                }

                RtPersistentMesh current = meshes.get(section.sectionKey());
                long incomingFingerprint = section.contentFingerprint();
                if (current == null) {
                    RtPersistentMesh mesh = RtPersistentMesh.fromSection(section, incomingFingerprint);
                    stagedMeshes.put(section.sectionKey(), mesh);
                    projectedBytes = Math.addExact(projectedBytes, mesh.totalBytes());
                } else if (section.geometryRevision() < current.revision()) {
                    return reject(RtSceneFailureCode.STALE_GEOMETRY_REVISION,
                            "geometry revision regressed for identity=" + section.sectionKey());
                } else if (section.geometryRevision() == current.revision()) {
                    if (current.retainsSource(section)) {
                        trustedSectionReuses = increment(trustedSectionReuses);
                    } else {
                        exactContentComparisons = increment(exactContentComparisons);
                        exactContentComparisonBytes = saturatingAdd(
                                exactContentComparisonBytes, section.totalBytes());
                    }
                    if (incomingFingerprint != current.fingerprint()
                            || (!current.retainsSource(section) && !current.sameContent(section))) {
                        return reject(RtSceneFailureCode.GEOMETRY_REVISION_CONFLICT,
                                "same geometry revision carries different bytes for identity="
                                        + section.sectionKey());
                    }
                    frameReuses = increment(frameReuses);
                } else {
                    RtPersistentMesh mesh = RtPersistentMesh.fromSection(section, incomingFingerprint);
                    stagedMeshes.put(section.sectionKey(), mesh);
                    projectedBytes = Math.addExact(
                            Math.subtractExact(projectedBytes, current.totalBytes()), mesh.totalBytes());
                }

                RtMaterialBinding material = section.material();
                RtMaterialBinding knownMaterial = materials.get(material.materialId());
                RtMaterialBinding stagedMaterial = stagedMaterials.get(material.materialId());
                if ((knownMaterial != null && !knownMaterial.equals(material))
                        || (stagedMaterial != null && !stagedMaterial.equals(material))) {
                    return reject(RtSceneFailureCode.MATERIAL_ID_CONFLICT,
                            "material identity carries different binding: " + material.materialId());
                }
                if (knownMaterial == null && stagedMaterial == null) {
                    stagedMaterials.put(material.materialId(), material);
                }
                if (!textures.contains(material.textureId())) stagedTextures.add(material.textureId());
                stagedInstances.put(section.sectionKey(), RtSceneInstance.fromSection(section));
                geometryFingerprint = appendGeometryFingerprint(
                        geometryFingerprint, section.sectionKey(), section.geometryRevision(),
                        incomingFingerprint, section.transform().fingerprint());
            }
        } catch (ArithmeticException | IllegalArgumentException invalid) {
            return reject(RtSceneFailureCode.INVALID_MESH, detail(invalid));
        }

        if (meshes.size() + stagedMeshes.size() > MAX_MESHES) {
            return reject(RtSceneFailureCode.MESH_LIMIT, "mesh count exceeds bound");
        }
        if (instances.size() > MAX_INSTANCES) {
            return reject(RtSceneFailureCode.INSTANCE_LIMIT, "instance count exceeds bound");
        }
        if (materials.size() + stagedMaterials.size() > MAX_MATERIALS) {
            return reject(RtSceneFailureCode.MATERIAL_LIMIT, "material count exceeds bound");
        }
        if (textures.size() + stagedTextures.size() > MAX_TEXTURES) {
            return reject(RtSceneFailureCode.TEXTURE_LIMIT, "texture count exceeds bound");
        }
        if (projectedBytes > MAX_RESIDENT_BYTES) {
            return reject(RtSceneFailureCode.RESIDENT_BYTE_LIMIT,
                    "resident mesh bytes exceed bound: " + projectedBytes);
        }
        long frameFingerprint = frameFingerprint(frame, geometryFingerprint);

        boolean meshChanged = !stagedMeshes.isEmpty();
        boolean instancesChanged = !sameInstances(instances, stagedInstances);
        boolean cameraChanged = publishedSnapshot == null
                || !sameCamera(publishedSnapshot.camera(), frame.camera());
        boolean sceneChanged = meshChanged || instancesChanged || cameraChanged;
        if (meshChanged) {
            for (Map.Entry<Long, RtPersistentMesh> entry : stagedMeshes.entrySet()) {
                RtPersistentMesh previous = meshes.put(entry.getKey(), entry.getValue());
                if (previous == null) createdMeshes = increment(createdMeshes);
                else replacedMeshes = increment(replacedMeshes);
            }
            residentBytes = projectedBytes;
            publishedMeshes = immutableMap(meshes);
        }
        if (!stagedMaterials.isEmpty()) {
            materials.putAll(stagedMaterials);
            publishedMaterials = immutableMap(materials);
        }
        if (!stagedTextures.isEmpty()) {
            textures.addAll(stagedTextures);
            publishedTextures = immutableSet(textures);
        }
        if (instancesChanged) {
            instances.clear();
            instances.putAll(stagedInstances);
            publishedInstances = immutableMap(instances);
        }
        if (sceneChanged) sceneRevision = increment(sceneRevision);
        lastFrameSequence = frame.frameSequence();
        lastInputSceneRevision = frame.sceneRevision();
        lastInputSections = frame.sections();
        lastFrameFingerprint = frameFingerprint;
        lastGeometryFingerprint = geometryFingerprint;
        reusedMeshes = saturatingAdd(reusedMeshes, frameReuses);
        lastFailure = RtSceneFailureCode.NONE;
        publishedSnapshot = RtPersistentSceneSnapshot.trusted(
                frame.frameSequence(), frame.sceneRevision(), sceneRevision, frame.camera(), publishedMeshes,
                publishedInstances, publishedMaterials, publishedTextures, residentBytes,
                frameFingerprint);
        String detail = "compiled meshes=" + meshes.size() + ", instances=" + instances.size()
                + ", created=" + stagedMeshes.size() + ", reused=" + frameReuses
                + ", replaced=" + countReplacements(stagedMeshes);
        return RtSceneCompileResult.pass(publishedSnapshot, detail);
    }

    /**
     * Applies an explicit geometry-lifecycle destruction. Absence from a frame is never treated
     * as destruction because off-screen resources remain valid for future rays.
     */
    public synchronized RtSceneCompileResult destroyGeometry(long identity, long revision) {
        return destroyGeometries(Map.of(identity, revision));
    }

    /**
     * Applies one atomic lifecycle retirement. Every identity/revision pair is validated before
     * any mutable state changes, so a stale layer cannot cause its valid sibling to be removed.
     */
    public synchronized RtSceneCompileResult destroyGeometries(Map<Long, Long> retirements) {
        if (retirements == null) {
            return reject(RtSceneFailureCode.INVALID_MESH, "destroy batch is null");
        }
        if (retirements.isEmpty()) {
            lastFailure = RtSceneFailureCode.NONE;
            return RtSceneCompileResult.pass(publishedSnapshot, "destroy batch is empty");
        }
        long projectedBytes = residentBytes;
        for (Map.Entry<Long, Long> retirement : retirements.entrySet()) {
            Long identityValue = retirement.getKey();
            Long revisionValue = retirement.getValue();
            long identity = identityValue == null ? 0L : identityValue;
            long revision = revisionValue == null ? 0L : revisionValue;
            RtSceneCompileResult invalid = validateDestroy(identity, revision);
            if (invalid != null) return invalid;
            projectedBytes = Math.subtractExact(projectedBytes, meshes.get(identity).totalBytes());
        }
        if (projectedBytes < 0L) {
            return reject(RtSceneFailureCode.INVALID_MESH,
                    "destroy batch would make resident bytes negative");
        }

        for (Long identity : retirements.keySet()) {
            meshes.remove(identity);
            instances.remove(identity);
        }
        residentBytes = projectedBytes;
        publishedMeshes = immutableMap(meshes);
        publishedInstances = immutableMap(instances);
        rebuildReferencedMaterials();
        sceneRevision = increment(sceneRevision);
        destroyedMeshes = saturatingAdd(destroyedMeshes, retirements.size());
        // Force the next frame through admission again instead of resurrecting an equal-sequence
        // resource from an old frame fingerprint after an asynchronous lifecycle event.
        lastFrameFingerprint = 0L;
        lastGeometryFingerprint = 0L;
        lastInputSections = java.util.List.of();
        lastFailure = RtSceneFailureCode.NONE;
        publishedSnapshot = RtPersistentSceneSnapshot.trusted(
                lastFrameSequence, publishedSnapshot.sourceSceneRevision(), sceneRevision,
                publishedSnapshot.camera(), publishedMeshes,
                publishedInstances, publishedMaterials, publishedTextures, residentBytes, 0L);
        return RtSceneCompileResult.pass(publishedSnapshot,
                "destroyed geometry count=" + retirements.size());
    }

    private RtSceneCompileResult validateDestroy(long identity, long revision) {
        if (identity == 0L) {
            return reject(RtSceneFailureCode.EMPTY_GEOMETRY_IDENTITY,
                    "destroy identity must be non-zero");
        }
        if (revision <= 0L) {
            return reject(RtSceneFailureCode.INVALID_GEOMETRY_REVISION,
                    "destroy revision must be positive");
        }
        RtPersistentMesh current = meshes.get(identity);
        if (current == null) {
            return reject(RtSceneFailureCode.UNKNOWN_GEOMETRY_IDENTITY,
                    "cannot destroy unknown geometry identity=" + identity);
        }
        if (current.revision() != revision) {
            return reject(RtSceneFailureCode.DESTROY_REVISION_CONFLICT,
                    "destroy revision does not own geometry identity=" + identity);
        }
        return null;
    }

    /** Retire material/texture metadata only after the last persistent mesh releases it. */
    private void rebuildReferencedMaterials() {
        materials.clear();
        textures.clear();
        for (RtPersistentMesh mesh : meshes.values()) {
            RtMaterialBinding material = mesh.material();
            RtMaterialBinding previous = materials.putIfAbsent(material.materialId(), material);
            if (previous != null && !previous.equals(material)) {
                throw new IllegalStateException(
                        "accepted meshes contain conflicting material identity=" + material.materialId());
            }
            textures.add(material.textureId());
        }
        publishedMaterials = immutableMap(materials);
        publishedTextures = immutableSet(textures);
    }

    public synchronized RtSceneCompilerDiagnostics diagnostics() {
        return new RtSceneCompilerDiagnostics(
                sceneRevision, lastFrameSequence, meshes.size(), instances.size(), materials.size(),
                textures.size(), residentBytes, createdMeshes, reusedMeshes, replacedMeshes,
                destroyedMeshes, rejectedFrames, trustedSectionReuses, exactContentComparisons,
                exactContentComparisonBytes, lastFailure
        );
    }

    public synchronized RtPersistentSceneSnapshot snapshot() {
        return publishedSnapshot;
    }

    public synchronized void reset() {
        meshes.clear();
        instances.clear();
        materials.clear();
        textures.clear();
        publishedMeshes = Collections.emptyMap();
        publishedInstances = Collections.emptyMap();
        publishedMaterials = Collections.emptyMap();
        publishedTextures = Collections.emptySet();
        publishedSnapshot = null;
        residentBytes = 0L;
        sceneRevision = 0L;
        lastFrameSequence = -1L;
        lastInputSceneRevision = -1L;
        lastFrameFingerprint = 0L;
        lastGeometryFingerprint = 0L;
        lastInputSections = java.util.List.of();
        createdMeshes = 0L;
        reusedMeshes = 0L;
        replacedMeshes = 0L;
        destroyedMeshes = 0L;
        rejectedFrames = 0L;
        trustedSectionReuses = 0L;
        exactContentComparisons = 0L;
        exactContentComparisonBytes = 0L;
        lastFailure = RtSceneFailureCode.NONE;
    }

    private RtSceneCompileResult reject(RtSceneFailureCode code, String detail) {
        rejectedFrames = increment(rejectedFrames);
        lastFailure = code;
        return RtSceneCompileResult.blocked(code, detail, publishedSnapshot);
    }

    private static boolean sameInstances(
            Map<Long, RtSceneInstance> left,
            Map<Long, RtSceneInstance> right
    ) {
        if (left.size() != right.size()) return false;
        for (Map.Entry<Long, RtSceneInstance> entry : left.entrySet()) {
            RtSceneInstance other = right.get(entry.getKey());
            if (other == null || !sameInstance(entry.getValue(), other)) return false;
        }
        return true;
    }

    private static boolean sameInstance(RtSceneInstance left, RtSceneInstance right) {
        return left.instanceId() == right.instanceId()
                && left.meshIdentity() == right.meshIdentity()
                && left.meshRevision() == right.meshRevision()
                && left.layerId() == right.layerId()
                && left.rasterSemantic() == right.rasterSemantic()
                && left.visible() == right.visible()
                && left.transform().sameBits(right.transform());
    }

    private static boolean sameCamera(RtRenderIrCamera left, RtRenderIrCamera right) {
        return left != null && left.sameBits(right);
    }

    private boolean samePublishedFrame(RtRenderIr frame) {
        if (publishedSnapshot == null
                || frame.sceneRevision() != lastInputSceneRevision
                || !sameCamera(publishedSnapshot.camera(), frame.camera())
                || frame.sections().size() != publishedInstances.size()) {
            return false;
        }
        Set<Long> identities = new LinkedHashSet<>();
        for (RtRenderIrSection section : frame.sections()) {
            if (!identities.add(section.sectionKey())) return false;
            RtPersistentMesh mesh = meshes.get(section.sectionKey());
            RtSceneInstance instance = instances.get(section.sectionKey());
            if (mesh == null || instance == null
                    || mesh.revision() != section.geometryRevision()
                    || mesh.fingerprint() != section.contentFingerprint()
                    || (!mesh.retainsSource(section) && !mesh.sameContent(section))
                    || !sameInstance(instance, RtSceneInstance.fromSection(section))) {
                return false;
            }
        }
        return true;
    }

    private static int countReplacements(Map<Long, RtPersistentMesh> staged) {
        int replacements = 0;
        for (Long identity : staged.keySet()) if (identity != null) replacements++;
        return replacements;
    }

    private static long geometryFingerprintSeed(int sectionCount) {
        return mix(0xCBF2_9CE4_8422_2325L, sectionCount);
    }

    private static long appendGeometryFingerprint(
            long hash,
            long sectionKey,
            long geometryRevision,
            long contentFingerprint,
            long transformFingerprint
    ) {
        hash = mix(hash, sectionKey);
        hash = mix(hash, geometryRevision);
        hash = mix(hash, contentFingerprint);
        return mix(hash, transformFingerprint);
    }

    private static long frameFingerprint(RtRenderIr frame, long geometryFingerprint) {
        long hash = 0xCBF2_9CE4_8422_2325L;
        hash = mix(hash, frame.sceneRevision());
        hash = mix(hash, frame.camera().fingerprint());
        return mix(hash, geometryFingerprint);
    }

    private static long mix(long hash, long value) {
        hash ^= value;
        return hash * 0x1000_0000_01B3L;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0L) return left;
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static <K, V> Map<K, V> immutableMap(Map<K, V> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static <T> Set<T> immutableSet(Set<T> source) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(source));
    }

    private static String detail(Exception failure) {
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }
}
