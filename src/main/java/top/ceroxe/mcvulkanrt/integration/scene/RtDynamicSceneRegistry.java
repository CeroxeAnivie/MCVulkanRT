package top.ceroxe.mcvulkanrt.integration.scene;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Backend-neutral single-writer registry for the G3 dynamic lane.
 *
 * <p>The registry accepts a complete current instance stream and a bounded set of material and
 * texture revisions. Validation happens against staged maps before the active maps change. This
 * makes removal, replacement, and a late stale update one atomic contract instead of three
 * independent mutable tables.</p>
 */
public final class RtDynamicSceneRegistry {
    public static final int MAX_INSTANCES = 16_384;
    public static final int MAX_MATERIALS = 4_096;
    public static final int MAX_TEXTURES = 4_096;
    public static final int MAX_TOMBSTONES = 16_384;

    private final Map<Long, RtDynamicInstance> instances = new LinkedHashMap<>();
    private final Map<Long, RtDynamicMaterial> materials = new LinkedHashMap<>();
    private final Map<Long, RtDynamicTexture> textures = new LinkedHashMap<>();
    private final Map<Long, RtDynamicInstance> retiredInstances = new LinkedHashMap<>();
    private final Map<Long, RtDynamicMaterial> retiredMaterials = new LinkedHashMap<>();
    private final Map<Long, RtDynamicTexture> retiredTextures = new LinkedHashMap<>();

    private Map<Long, RtDynamicInstance> publishedInstances = Collections.emptyMap();
    private Map<Long, RtDynamicMaterial> publishedMaterials = Collections.emptyMap();
    private Map<Long, RtDynamicTexture> publishedTextures = Collections.emptyMap();
    private RtDynamicSceneSnapshot snapshot;
    private long lastFrameSequence = -1L;
    private long lastDynamicSceneRevision = -1L;
    private long lastTopologyRevision = -1L;
    private long lastMaterialRevision = -1L;
    private long lastFrameFingerprint;
    private long acceptedFrames;
    private long rejectedFrames;
    private long instanceUpdates;
    private long materialUpdates;
    private long textureUpdates;
    private long retiredInstanceCount;
    private long retiredMaterialCount;
    private long retiredTextureCount;
    private long idempotentFrames;
    private RtDynamicSceneFailureCode lastFailure = RtDynamicSceneFailureCode.NONE;

    public synchronized RtDynamicSceneCompileResult apply(RtDynamicSceneFrame frame) {
        if (frame == null) return reject(RtDynamicSceneFailureCode.MISSING_FRAME, "frame is null");
        long fingerprint = fingerprint(frame);
        if (lastFrameSequence >= 0L && frame.frameSequence() <= lastFrameSequence) {
            if (frame.frameSequence() == lastFrameSequence && fingerprint == lastFrameFingerprint) {
                idempotentFrames = increment(idempotentFrames);
                lastFailure = RtDynamicSceneFailureCode.NONE;
                return RtDynamicSceneCompileResult.pass(snapshot, "idempotent dynamic frame reuse");
            }
            return reject(
                    frame.frameSequence() == lastFrameSequence
                            ? RtDynamicSceneFailureCode.FRAME_SEQUENCE_CONFLICT
                            : RtDynamicSceneFailureCode.STALE_FRAME_SEQUENCE,
                    "dynamic frame sequence is not strictly newer"
            );
        }
        if (lastDynamicSceneRevision >= 0L
                && frame.dynamicSceneRevision() < lastDynamicSceneRevision) {
            return reject(RtDynamicSceneFailureCode.STALE_SCENE_REVISION,
                    "dynamic scene revision regressed");
        }
        if (lastTopologyRevision >= 0L && frame.topologyRevision() < lastTopologyRevision) {
            return reject(RtDynamicSceneFailureCode.STALE_TOPOLOGY_REVISION,
                    "dynamic topology revision regressed");
        }
        if (lastMaterialRevision >= 0L && frame.materialRevision() < lastMaterialRevision) {
            return reject(RtDynamicSceneFailureCode.STALE_MATERIAL_REVISION,
                    "dynamic material revision regressed");
        }

        Map<Long, RtDynamicMaterial> stagedMaterials = new LinkedHashMap<>(materials);
        Map<Long, RtDynamicTexture> stagedTextures = new LinkedHashMap<>(textures);
        Map<Long, RtDynamicInstance> stagedInstances = new LinkedHashMap<>();
        int textureUpdateCount;
        int materialUpdateCount;
        int instanceUpdateCount;
        try {
            textureUpdateCount = stageTextures(frame.textures(), stagedTextures);
            materialUpdateCount = stageMaterials(frame.materials(), stagedMaterials);
            instanceUpdateCount = stageInstances(frame.instances(), stagedInstances);
            validateReferences(stagedInstances, stagedMaterials, stagedTextures);
        } catch (DynamicFailure failure) {
            return reject(failure.code, failure.getMessage());
        }

        // The instance stream is complete for this frame. Resources with no active reference are
        // retired here, but their bounded tombstones prevent an older ABA revision returning.
        Map<Long, RtDynamicMaterial> activeMaterials = referencedMaterials(stagedInstances, stagedMaterials);
        Map<Long, RtDynamicTexture> activeTextures = referencedTextures(activeMaterials, stagedTextures);
        if (stagedInstances.size() > MAX_INSTANCES) {
            return reject(RtDynamicSceneFailureCode.INSTANCE_LIMIT, "instance count exceeds bound");
        }
        if (activeMaterials.size() > MAX_MATERIALS) {
            return reject(RtDynamicSceneFailureCode.MATERIAL_LIMIT, "material count exceeds bound");
        }
        if (activeTextures.size() > MAX_TEXTURES) {
            return reject(RtDynamicSceneFailureCode.TEXTURE_LIMIT, "texture count exceeds bound");
        }
        if (!canRetire(materials, activeMaterials, retiredMaterials)
                || !canRetire(textures, activeTextures, retiredTextures)
                || !canRetire(instances, stagedInstances, retiredInstances)) {
            return reject(RtDynamicSceneFailureCode.RETIRED_REVISION_CONFLICT,
                    "tombstone bound would be exceeded");
        }

        int retiredInstanceUpdates = retireRemoved(instances, stagedInstances, retiredInstances);
        int retiredMaterialUpdates = retireRemoved(materials, activeMaterials, retiredMaterials);
        int retiredTextureUpdates = retireRemoved(textures, activeTextures, retiredTextures);
        // Only resources in the published closure supersede a tombstone. Merely mentioning an
        // unreferenced resource in an otherwise valid frame must not erase its revision floor.
        removeSupersededTombstones(activeMaterials, retiredMaterials);
        removeSupersededTombstones(activeTextures, retiredTextures);
        removeSupersededTombstones(stagedInstances, retiredInstances);
        instances.clear();
        instances.putAll(stagedInstances);
        materials.clear();
        materials.putAll(activeMaterials);
        textures.clear();
        textures.putAll(activeTextures);

        publishedInstances = immutable(instances);
        publishedMaterials = immutable(materials);
        publishedTextures = immutable(textures);
        lastFrameSequence = frame.frameSequence();
        lastDynamicSceneRevision = frame.dynamicSceneRevision();
        lastTopologyRevision = frame.topologyRevision();
        lastMaterialRevision = frame.materialRevision();
        lastFrameFingerprint = fingerprint;
        lastFailure = RtDynamicSceneFailureCode.NONE;
        acceptedFrames = increment(acceptedFrames);
        instanceUpdates = saturatingAdd(instanceUpdates, instanceUpdateCount);
        materialUpdates = saturatingAdd(materialUpdates, materialUpdateCount);
        textureUpdates = saturatingAdd(textureUpdates, textureUpdateCount);
        retiredInstanceCount = saturatingAdd(retiredInstanceCount, retiredInstanceUpdates);
        retiredMaterialCount = saturatingAdd(retiredMaterialCount, retiredMaterialUpdates);
        retiredTextureCount = saturatingAdd(retiredTextureCount, retiredTextureUpdates);
        snapshot = new RtDynamicSceneSnapshot(
                lastFrameSequence, lastDynamicSceneRevision, lastTopologyRevision,
                lastMaterialRevision, frame.sourceFrameSequence(), publishedInstances,
                publishedMaterials, publishedTextures,
                fingerprint
        );
        return RtDynamicSceneCompileResult.pass(snapshot,
                "dynamic frame accepted instances=" + instances.size()
                        + " materials=" + materials.size() + " textures=" + textures.size());
    }

    public synchronized RtDynamicSceneSnapshot snapshot() {
        return snapshot;
    }

    /**
     * Rebinds an unchanged immutable resource closure to the newest capture frame. Camera/frame
     * progress is not a scene transaction, but the API source-frame contract still requires the
     * closure to identify the frame which supplied the persistent terrain snapshot. The maps and
     * all resource revisions remain shared, so this operation allocates only the small snapshot
     * shell and never rebuilds or republishes dynamic assets.
     */
    public synchronized RtDynamicSceneSnapshot rebindSourceFrame(long sourceFrameSequence) {
        if (snapshot == null || sourceFrameSequence < 0L
                || sourceFrameSequence < snapshot.sourceFrameSequence()) {
            return null;
        }
        if (sourceFrameSequence == snapshot.sourceFrameSequence()) return snapshot;
        snapshot = new RtDynamicSceneSnapshot(
                snapshot.frameSequence(), lastDynamicSceneRevision, lastTopologyRevision,
                lastMaterialRevision, sourceFrameSequence, publishedInstances,
                publishedMaterials, publishedTextures, snapshot.fingerprint()
        );
        return snapshot;
    }

    public synchronized RtDynamicSceneDiagnostics diagnostics() {
        return new RtDynamicSceneDiagnostics(
                lastFrameSequence, lastDynamicSceneRevision, lastTopologyRevision,
                lastMaterialRevision, instances.size(), materials.size(), textures.size(),
                acceptedFrames, rejectedFrames, instanceUpdates, materialUpdates, textureUpdates,
                retiredInstanceCount, retiredMaterialCount, retiredTextureCount, idempotentFrames,
                lastFailure
        );
    }

    public synchronized void reset() {
        instances.clear();
        materials.clear();
        textures.clear();
        retiredInstances.clear();
        retiredMaterials.clear();
        retiredTextures.clear();
        publishedInstances = Collections.emptyMap();
        publishedMaterials = Collections.emptyMap();
        publishedTextures = Collections.emptyMap();
        snapshot = null;
        lastFrameSequence = -1L;
        lastDynamicSceneRevision = -1L;
        lastTopologyRevision = -1L;
        lastMaterialRevision = -1L;
        lastFrameFingerprint = 0L;
        acceptedFrames = 0L;
        rejectedFrames = 0L;
        instanceUpdates = 0L;
        materialUpdates = 0L;
        textureUpdates = 0L;
        retiredInstanceCount = 0L;
        retiredMaterialCount = 0L;
        retiredTextureCount = 0L;
        idempotentFrames = 0L;
        lastFailure = RtDynamicSceneFailureCode.NONE;
    }

    private int stageTextures(List<RtDynamicTexture> updates, Map<Long, RtDynamicTexture> staged) {
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        int changed = 0;
        for (RtDynamicTexture update : updates) {
            Objects.requireNonNull(update, "texture update");
            if (!seen.add(update.textureId())) {
                throw failure(RtDynamicSceneFailureCode.DUPLICATE_TEXTURE_ID,
                        "duplicate texture identity=" + update.textureId());
            }
            RtDynamicTexture current = textures.get(update.textureId());
            if (!update.equals(current)) changed++;
            RtDynamicTexture retired = retiredTextures.get(update.textureId());
            RtDynamicTexture floor = current != null ? current : retired;
            if (floor != null && update.revision() < floor.revision()) {
                throw failure(RtDynamicSceneFailureCode.TEXTURE_REVISION_CONFLICT,
                        "texture revision regressed: " + update.textureId());
            }
            if (floor != null && update.revision() == floor.revision()
                    && !floor.equals(update)) {
                throw failure(RtDynamicSceneFailureCode.TEXTURE_REVISION_CONFLICT,
                        "texture revision carries different content: " + update.textureId());
            }
            staged.put(update.textureId(), update);
        }
        return changed;
    }

    private int stageMaterials(List<RtDynamicMaterial> updates, Map<Long, RtDynamicMaterial> staged) {
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        int changed = 0;
        for (RtDynamicMaterial update : updates) {
            Objects.requireNonNull(update, "material update");
            if (!seen.add(update.materialId())) {
                throw failure(RtDynamicSceneFailureCode.DUPLICATE_MATERIAL_ID,
                        "duplicate material identity=" + update.materialId());
            }
            RtDynamicMaterial current = materials.get(update.materialId());
            if (!update.equals(current)) changed++;
            RtDynamicMaterial retired = retiredMaterials.get(update.materialId());
            RtDynamicMaterial floor = current != null ? current : retired;
            if (floor != null && update.revision() < floor.revision()) {
                throw failure(RtDynamicSceneFailureCode.MATERIAL_REVISION_CONFLICT,
                        "material revision regressed: " + update.materialId());
            }
            if (floor != null && update.revision() == floor.revision()
                    && !floor.equals(update)) {
                throw failure(RtDynamicSceneFailureCode.MATERIAL_REVISION_CONFLICT,
                        "material revision carries different content: " + update.materialId());
            }
            staged.put(update.materialId(), update);
        }
        return changed;
    }

    private int stageInstances(List<RtDynamicInstance> updates, Map<Long, RtDynamicInstance> staged) {
        if (updates.size() > MAX_INSTANCES) {
            throw failure(RtDynamicSceneFailureCode.INSTANCE_LIMIT, "instance count exceeds bound");
        }
        int changed = 0;
        for (RtDynamicInstance update : updates) {
            Objects.requireNonNull(update, "instance update");
            if (staged.putIfAbsent(update.instanceId(), update) != null) {
                throw failure(RtDynamicSceneFailureCode.DUPLICATE_INSTANCE_ID,
                        "duplicate instance identity=" + update.instanceId());
            }
            RtDynamicInstance current = instances.get(update.instanceId());
            if (!update.equals(current)) changed++;
            if (current != null && update.instanceRevision() < current.instanceRevision()) {
                throw failure(RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                        "instance revision regressed: " + update.instanceId());
            }
            if (current != null && update.instanceRevision() == current.instanceRevision()
                    && !current.equals(update)) {
                throw failure(RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                        "active instance revision carries different content: " + update.instanceId());
            }
            RtDynamicInstance retired = retiredInstances.get(update.instanceId());
            if (retired != null && update.instanceRevision() < retired.instanceRevision()) {
                throw failure(RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                        "instance revision regressed: " + update.instanceId());
            }
            if (retired != null && update.instanceRevision() == retired.instanceRevision()
                    && !retired.equals(update)) {
                throw failure(RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                        "retired instance revision carries different content: " + update.instanceId());
            }
        }
        return changed;
    }

    private static void validateReferences(
            Map<Long, RtDynamicInstance> instances,
            Map<Long, RtDynamicMaterial> materials,
            Map<Long, RtDynamicTexture> textures
    ) {
        for (RtDynamicInstance instance : instances.values()) {
            RtDynamicMaterial material = materials.get(instance.materialId());
            if (material == null || material.revision() != instance.materialRevision()) {
                throw failure(RtDynamicSceneFailureCode.MISSING_MATERIAL,
                        "instance material closure missing identity=" + instance.materialId());
            }
            if (!textures.containsKey(material.textureId())) {
                throw failure(RtDynamicSceneFailureCode.MISSING_TEXTURE,
                        "material texture closure missing identity=" + material.textureId());
            }
        }
    }

    private static Map<Long, RtDynamicMaterial> referencedMaterials(
            Map<Long, RtDynamicInstance> instances, Map<Long, RtDynamicMaterial> candidates
    ) {
        Map<Long, RtDynamicMaterial> result = new LinkedHashMap<>();
        for (RtDynamicInstance instance : instances.values()) {
            RtDynamicMaterial material = candidates.get(instance.materialId());
            if (material != null) result.put(instance.materialId(), material);
        }
        return result;
    }

    private static Map<Long, RtDynamicTexture> referencedTextures(
            Map<Long, RtDynamicMaterial> materials, Map<Long, RtDynamicTexture> candidates
    ) {
        Map<Long, RtDynamicTexture> result = new LinkedHashMap<>();
        for (RtDynamicMaterial material : materials.values()) {
            RtDynamicTexture texture = candidates.get(material.textureId());
            if (texture != null) result.put(material.textureId(), texture);
        }
        return result;
    }

    private static <T> boolean canRetire(
            Map<Long, T> current, Map<Long, T> next, Map<Long, T> tombstones
    ) {
        int resultingTombstones = tombstones.size();
        for (Long id : next.keySet()) {
            if (tombstones.containsKey(id)) resultingTombstones--;
        }
        for (Long id : current.keySet()) {
            if (!next.containsKey(id) && !tombstones.containsKey(id)) resultingTombstones++;
        }
        return resultingTombstones <= MAX_TOMBSTONES;
    }

    private static <T> int retireRemoved(
            Map<Long, T> current, Map<Long, T> next, Map<Long, T> tombstones
    ) {
        int retired = 0;
        for (Map.Entry<Long, T> entry : current.entrySet()) {
            if (!next.containsKey(entry.getKey())) {
                tombstones.put(entry.getKey(), entry.getValue());
                retired++;
            }
        }
        return retired;
    }

    private static <T> void removeSupersededTombstones(
            Map<Long, T> active, Map<Long, T> tombstones
    ) {
        for (Long id : active.keySet()) tombstones.remove(id);
    }

    private static <T> Map<Long, T> immutable(Map<Long, T> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private RtDynamicSceneCompileResult reject(RtDynamicSceneFailureCode code, String detail) {
        rejectedFrames = increment(rejectedFrames);
        lastFailure = code;
        return RtDynamicSceneCompileResult.blocked(code, detail, snapshot);
    }

    private static DynamicFailure failure(RtDynamicSceneFailureCode code, String detail) {
        return new DynamicFailure(code, detail);
    }

    private static long fingerprint(RtDynamicSceneFrame frame) {
        long hash = 0xCBF29CE484222325L;
        hash = mix(hash, frame.frameSequence());
        hash = mix(hash, frame.dynamicSceneRevision());
        hash = mix(hash, frame.topologyRevision());
        hash = mix(hash, frame.materialRevision());
        for (RtDynamicInstance value : sortedInstances(frame.instances())) {
            hash = mix(hash, value.instanceId());
            hash = mix(hash, value.instanceRevision());
            hash = mix(hash, value.meshIdentity());
            hash = mix(hash, value.meshRevision());
            hash = mix(hash, value.materialId());
            hash = mix(hash, value.materialRevision());
            hash = mix(hash, value.transform().fingerprint());
            hash = mix(hash, value.visible() ? 1L : 0L);
        }
        for (RtDynamicMaterial value : sortedMaterials(frame.materials())) {
            hash = mix(hash, value.materialId());
            hash = mix(hash, value.revision());
            hash = mix(hash, value.textureId());
            hash = mix(hash, value.blendMode());
            hash = mix(hash, Float.floatToRawIntBits(value.alphaCutoff()));
            hash = mix(hash, value.tintRgba8());
        }
        for (RtDynamicTexture value : sortedTextures(frame.textures())) {
            hash = mix(hash, value.textureId());
            hash = mix(hash, value.revision());
            hash = mix(hash, value.contentFingerprint());
        }
        return hash;
    }

    private static List<RtDynamicInstance> sortedInstances(List<RtDynamicInstance> values) {
        return values.stream().sorted(java.util.Comparator.comparingLong(RtDynamicInstance::instanceId)).toList();
    }

    private static List<RtDynamicMaterial> sortedMaterials(List<RtDynamicMaterial> values) {
        return values.stream().sorted(java.util.Comparator.comparingLong(RtDynamicMaterial::materialId)).toList();
    }

    private static List<RtDynamicTexture> sortedTextures(List<RtDynamicTexture> values) {
        return values.stream().sorted(java.util.Comparator.comparingLong(RtDynamicTexture::textureId)).toList();
    }

    private static long mix(long hash, long value) {
        hash ^= value;
        return hash * 0x100000001B3L;
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0L) return left;
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static final class DynamicFailure extends RuntimeException {
        private final RtDynamicSceneFailureCode code;

        private DynamicFailure(RtDynamicSceneFailureCode code, String detail) {
            super(detail);
            this.code = code;
        }
    }
}
