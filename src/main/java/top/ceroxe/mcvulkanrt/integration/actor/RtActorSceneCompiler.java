package top.ceroxe.mcvulkanrt.integration.actor;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.InstanceRenderState;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.OutlineStyle;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;
import top.ceroxe.rt.renderer.api.UvTransform;

import java.util.Arrays;

/**
 * Synchronous G11 actor compiler with one immutable prepared batch at a time.
 *
 * <p>A prepared delta is retried verbatim until the enclosing SceneTransaction is accepted. No
 * subsequent borrowed Minecraft frame is consumed during that interval, so mutable frame pages
 * cannot escape and Provider backpressure cannot merge two camera/environment revisions.</p>
 */
public final class RtActorSceneCompiler implements RtActorFrameSink, AutoCloseable {
    private static final TextureAsset[] NO_TEXTURES = new TextureAsset[0];
    private static final MaterialAsset[] NO_MATERIALS = new MaterialAsset[0];
    private static final MeshAsset[] NO_MESHES = new MeshAsset[0];
    private static final SceneInstance[] NO_INSTANCES = new SceneInstance[0];
    private static final long[] NO_IDS = new long[0];

    private final RtActorMaterialCompiler materials;
    private final RtActorSceneIdentityTable identities = new RtActorSceneIdentityTable();
    private final RtActorSceneMeshBuilder meshBuilder = new RtActorSceneMeshBuilder();
    private final LongOpenHashSet acceptedTextureIds = new LongOpenHashSet();
    private final LongOpenHashSet acceptedMaterialIds = new LongOpenHashSet();
    private final LongOpenHashSet stagedTextureIds = new LongOpenHashSet();
    private final LongOpenHashSet stagedMaterialIds = new LongOpenHashSet();
    private final float[] rootRelative = new float[12];
    private final float[] rootWorld = new float[12];
    private final float[] inverseRoot = new float[12];
    private final float[] partRelative = new float[12];
    private final float[] localPart = new float[12];
    private RtActorSceneIdentityTable.Entry[] entryScratch =
            new RtActorSceneIdentityTable.Entry[16];

    private RtActorSceneCompileResult lastResult;
    private RtActorSceneDelta lastDelta;
    private RtActorMaterialCompiler.Status lastMaterialStatus;
    private long lastEnvironmentRevision;
    private long lastEnvironmentLevelEpoch;
    private RtActorSceneDelta prepared;
    private RtActorSceneIdentityTable.Entry[] preparedEntries;
    private int preparedEntryCount;
    private int preparedRetirementCount;
    private long resourceGeneration;
    private boolean closed;
    private long framesOffered;
    private long framesReady;
    private long framesUnchanged;
    private long framesPendingMaterial;
    private long framesBlocked;
    private long meshUpserts;
    private long instanceUpserts;
    private long meshRemovals;
    private long instanceRemovals;
    private long transformOnlyUpdates;
    private long lightOnlyUpdates;
    private long uvOnlyUpdates;
    private long outlineOnlyUpdates;
    private long poseUpdates;
    private long acceptedBatches;
    private RtActorSceneCompilerStatus lastStatus = RtActorSceneCompilerStatus.NO_CHANGES;

    public RtActorSceneCompiler() {
        this(new RtActorMaterialCompiler());
    }

    RtActorSceneCompiler(RtActorMaterialCompiler materials) {
        this.materials = java.util.Objects.requireNonNull(materials, "materials");
    }

    @Override
    public boolean publish(RtActorPublishedFrame frame) {
        compileInternal(frame);
        return lastStatus == RtActorSceneCompilerStatus.READY
                || lastStatus == RtActorSceneCompilerStatus.NO_CHANGES;
    }

    public RtActorSceneCompileResult compile(RtActorPublishedFrame frame) {
        publish(frame);
        return lastResult();
    }

    private void compileInternal(RtActorPublishedFrame frame) {
        java.util.Objects.requireNonNull(frame, "frame");
        lastResult = null;
        lastDelta = null;
        framesOffered++;
        if (closed) {
            finish(RtActorSceneCompilerStatus.CLOSED, 0L, 0L, null, null);
            return;
        }
        if (prepared != null) {
            finish(
                    RtActorSceneCompilerStatus.PENDING_ACCEPTANCE,
                    prepared.environmentRevision(), prepared.environmentLevelEpoch(), null, null
            );
            return;
        }
        long generation = frame.resourceGeneration();
        if (resourceGeneration == 0L) resourceGeneration = generation;
        if (generation != resourceGeneration) {
            finish(
                    RtActorSceneCompilerStatus.STALE_GENERATION,
                    frame.environmentRevision(), frame.environmentLevelEpoch(),
                    RtActorMaterialCompiler.Status.STALE_GENERATION, null
            );
            return;
        }
        if (!preflight(frame)) return;
        try {
            build(frame);
        } catch (IllegalStateException capacity) {
            framesBlocked++;
            discardPreparedAndClose();
            finish(
                    RtActorSceneCompilerStatus.CAPACITY_EXHAUSTED,
                    frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
            );
        } catch (IllegalArgumentException invalid) {
            framesBlocked++;
            discardPreparedAndClose();
            finish(
                    RtActorSceneCompilerStatus.INVALID_GEOMETRY,
                    frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
            );
        }
    }

    public RtActorSceneCompileResult lastResult() {
        RtActorSceneCompileResult result = lastResult;
        if (result != null) return result;
        RtActorSceneDelta delta = lastDelta;
        if (lastStatus == RtActorSceneCompilerStatus.NO_CHANGES) {
            delta = new RtActorSceneDelta(
                    lastEnvironmentRevision, lastEnvironmentLevelEpoch, resourceGeneration,
                    NO_TEXTURES, NO_MATERIALS, NO_MESHES, NO_INSTANCES, NO_IDS, NO_IDS
            );
        }
        result = new RtActorSceneCompileResult(
                lastStatus, lastEnvironmentRevision, lastMaterialStatus, delta
        );
        lastResult = result;
        return result;
    }
    public RtActorSceneCompilerStatus lastStatus() { return lastStatus; }
    public RtActorSceneDelta preparedDelta() { return prepared; }

    /** Called only after the enclosing transaction reports the exact expected accepted revision. */
    public boolean acceptPrepared(long environmentRevision) {
        if (!canAcceptPrepared(environmentRevision)) return false;
        acceptedTextureIds.addAll(stagedTextureIds);
        acceptedMaterialIds.addAll(stagedMaterialIds);
        identities.accept(preparedEntries, preparedEntryCount, preparedRetirementCount);
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
        preparedEntries = null;
        preparedEntryCount = 0;
        preparedRetirementCount = 0;
        prepared = null;
        acceptedBatches++;
        return true;
    }

    /** Validates the local half of acceptance before the transaction crosses into Provider ownership. */
    public boolean canAcceptPrepared(long environmentRevision) {
        return !closed && prepared != null
                && prepared.environmentRevision() == environmentRevision
                && preparedEntries != null
                && preparedEntryCount >= 0 && preparedEntryCount <= preparedEntries.length
                && preparedRetirementCount >= 0
                && preparedRetirementCount <= identities.retirementCount();
    }

    /** Provider/transaction terminal failure invalidates speculative compiler state. */
    public void discardPreparedAndClose() {
        prepared = null;
        preparedEntries = null;
        preparedEntryCount = 0;
        preparedRetirementCount = 0;
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
        close();
    }

    public boolean retireOwner(
            RtActorModelOwnerKind kind, long ownerKey, long ownerGeneration
    ) {
        if (closed) return false;
        identities.retireOwner(kind, ownerKey, ownerGeneration);
        return true;
    }

    /** ID reuse is legal only after an accepted scene reset has retired the prior generation. */
    public boolean resetAfterAcceptedSceneReset(long generation) {
        if (!canResetAfterAcceptedSceneReset(generation)) return false;
        prepared = null;
        preparedEntries = null;
        preparedEntryCount = 0;
        preparedRetirementCount = 0;
        identities.clearAfterAcceptedReset();
        acceptedTextureIds.clear();
        acceptedMaterialIds.clear();
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
        resourceGeneration = generation;
        lastStatus = RtActorSceneCompilerStatus.NO_CHANGES;
        return true;
    }

    /** A zero generation is valid for the initial empty scene and binds on the first actor frame. */
    public boolean canResetAfterAcceptedSceneReset(long generation) {
        return !closed && generation >= 0L;
    }

    public RtActorSceneCompilerSnapshot snapshot() {
        return new RtActorSceneCompilerSnapshot(
                resourceGeneration, identities.size(), identities.activeCount(),
                identities.retainedObjectMaskOwnerCount(),
                identities.retirementCount(), framesOffered, framesReady, framesUnchanged,
                framesPendingMaterial, framesBlocked, meshUpserts, instanceUpserts,
                meshRemovals, instanceRemovals, transformOnlyUpdates, lightOnlyUpdates,
                uvOnlyUpdates, outlineOnlyUpdates, poseUpdates, acceptedBatches,
                prepared != null, closed, lastStatus,
                materials.snapshot()
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        prepared = null;
        preparedEntries = null;
        preparedEntryCount = 0;
        preparedRetirementCount = 0;
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
        materials.close();
    }

    private boolean preflight(RtActorPublishedFrame frame) {
        RtActorMaterialCompiler.Status pending = null;
        for (int submission = 0; submission < frame.submissionCount(); submission++) {
            if (frame.submissionPartCount(submission) <= 0) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.INVALID_GEOMETRY,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            int flags = frame.flags(submission);
            if ((flags & MinecraftActorModelCapture.FLAG_DECAL) != 0 || frame.hasDecal(submission)) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.BLOCKED_DECAL_TRANSFORM,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            if ((flags & MinecraftActorModelCapture.FLAG_OUTLINE) != 0) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.BLOCKED_OUTLINE,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            RtActorRenderTypeDefinition renderType = frame.renderType(frame.renderTypeId(submission));
            RtActorSpriteDefinition sprite = frame.sprite(frame.spriteId(submission));
            if (renderType == null || (frame.spriteId(submission) >= 0 && sprite == null)) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.INVALID_GEOMETRY,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            if (renderType.applyTextureMatrix() != frame.hasTextureTransform(submission)) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.INVALID_GEOMETRY,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            if (frame.outlineColor(submission) != 0
                    && frame.outlineColor(submission) >>> 24 == 0) {
                framesBlocked++;
                finish(
                        RtActorSceneCompilerStatus.INVALID_GEOMETRY,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), null, null
                );
                return false;
            }
            RtActorMaterialCompiler.Status status = materials.request(
                    renderType, sprite, frame.tint(submission), frame.overlay(submission)
            );
            if (status == RtActorMaterialCompiler.Status.PENDING_TEXTURE) {
                pending = status;
                continue;
            }
            if (status != RtActorMaterialCompiler.Status.READY) {
                framesBlocked++;
                finish(
                        status == RtActorMaterialCompiler.Status.CAPACITY_EXHAUSTED
                                ? RtActorSceneCompilerStatus.CAPACITY_EXHAUSTED
                                : status == RtActorMaterialCompiler.Status.STALE_GENERATION
                                ? RtActorSceneCompilerStatus.STALE_GENERATION
                                : status == RtActorMaterialCompiler.Status.CLOSED
                                ? RtActorSceneCompilerStatus.CLOSED
                                : RtActorSceneCompilerStatus.BLOCKED_MATERIAL,
                        frame.environmentRevision(), frame.environmentLevelEpoch(), status, null
                );
                return false;
            }
        }
        if (pending != null) {
            framesPendingMaterial++;
            finish(
                    RtActorSceneCompilerStatus.PENDING_MATERIAL,
                    frame.environmentRevision(), frame.environmentLevelEpoch(), pending, null
            );
            return false;
        }
        return true;
    }

    private void build(RtActorPublishedFrame frame) {
        int submissionCount = frame.submissionCount();
        MeshAsset[] meshes = null;
        SceneInstance[] instances = null;
        MaterialAsset[] materialAssets = null;
        TextureAsset[] textureAssets = null;
        int meshCount = 0, instanceCount = 0, materialCount = 0, textureCount = 0;
        RtActorSceneIdentityTable.Entry[] stagedEntries = ensureEntryScratch(submissionCount);
        int stagedEntryCount = 0;
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
        for (int submission = 0; submission < submissionCount; submission++) {
            RtActorSceneIdentityTable.Entry entry = identities.findOrCreate(frame, submission);
            if (entry == null) throw new IllegalStateException("actor identity capacity exhausted");
            if (entry.seenFrameSequence == frame.frameSequence()) {
                throw new IllegalArgumentException("duplicate actor submission identity");
            }
            entry.seenFrameSequence = frame.frameSequence();
            entry.staged = true;
            stagedEntries[stagedEntryCount++] = entry;
            RtActorRenderTypeDefinition renderType = frame.renderType(frame.renderTypeId(submission));
            RtActorSpriteDefinition sprite = frame.sprite(frame.spriteId(submission));
            MaterialAsset material = materials.material(
                    renderType, sprite, frame.tint(submission), frame.overlay(submission)
            );
            if (material == null) throw new IllegalStateException("preflight-ready material vanished");
            boolean poseChanged = poseChanged(frame, submission, entry);
            RtActorAffineMath.rootWorld(frame, submission, rootWorld);
            if (!RtActorAffineMath.finite(rootWorld)) {
                throw new IllegalArgumentException("actor root transform is not finite");
            }
            boolean rootChanged = !entry.active
                    || !RtActorAffineMath.same(entry.root, 0, rootWorld, 0, 12);
            boolean materialChanged = !entry.active || entry.materialId != material.id();
            boolean lightChanged = !entry.active || entry.packedLight != frame.packedLight(submission);
            boolean uvChanged = !entry.active || textureTransformChanged(frame, submission, entry);
            boolean outlineChanged = !entry.active
                    || entry.outlineColor != frame.outlineColor(submission);
            boolean directionalLightingChanged = !entry.active
                    || entry.directionalLightingProfile != frame.directionalLightingProfile();
            long meshId = RtStableAssetIdLedger.actorMesh(entry.ordinal);
            long instanceId = RtStableAssetIdLedger.actorInstance(entry.ordinal);
            if (!entry.active || poseChanged || materialChanged) {
                if (meshes == null) meshes = new MeshAsset[submissionCount];
                float[] localTransforms = captureLocalTransforms(frame, submission);
                meshes[meshCount++] = meshBuilder.build(
                        frame, submission, meshId, material.id(), localTransforms
                );
                commitPose(frame, submission, entry, localTransforms);
                poseUpdates++;
            }
            if (!entry.active || poseChanged || materialChanged || rootChanged
                    || lightChanged || directionalLightingChanged || uvChanged || outlineChanged) {
                if (instances == null) instances = new SceneInstance[submissionCount];
                instances[instanceCount++] = SceneInstance.builder(instanceId, meshId)
                        .transform(new AffineTransform(rootWorld))
                        .mobility(SceneInstance.Mobility.DYNAMIC)
                        .packedLight(frame.packedLight(submission))
                        .renderState(renderState(frame, submission, entry, renderType))
                        .build();
                if (entry.active && !poseChanged && !materialChanged) {
                    if (rootChanged) transformOnlyUpdates++;
                    if ((lightChanged || directionalLightingChanged) && !rootChanged) {
                        lightOnlyUpdates++;
                    }
                    if (uvChanged && !rootChanged && !lightChanged) uvOnlyUpdates++;
                    if (outlineChanged && !rootChanged && !lightChanged && !uvChanged) {
                        outlineOnlyUpdates++;
                    }
                }
            }
            if (!acceptedMaterialIds.contains(material.id())
                    && stagedMaterialIds.add(material.id())) {
                if (materialAssets == null) materialAssets = new MaterialAsset[submissionCount];
                if (textureAssets == null) {
                    textureAssets = new TextureAsset[Math.multiplyExact(submissionCount, 2)];
                }
                materialAssets[materialCount++] = material;
                textureCount = appendTexture(
                        material.baseColorTextureId(), textureAssets, textureCount
                );
                textureCount = appendTexture(
                        material.emissiveTextureId(), textureAssets, textureCount
                );
            }
            System.arraycopy(rootWorld, 0, entry.root, 0, 12);
            entry.materialId = material.id();
            entry.packedLight = frame.packedLight(submission);
            entry.outlineColor = frame.outlineColor(submission);
            entry.directionalLightingProfile = frame.directionalLightingProfile();
            commitTextureTransform(frame, submission, entry);
        }
        int retirementCount = identities.retirementCount();
        long[] removedMeshes = retirementCount == 0 ? NO_IDS : new long[retirementCount];
        long[] removedInstances = retirementCount == 0 ? NO_IDS : new long[retirementCount];
        for (int index = 0; index < retirementCount; index++) {
            RtActorSceneIdentityTable.Entry entry = identities.retirement(index);
            removedMeshes[index] = RtStableAssetIdLedger.actorMesh(entry.ordinal);
            removedInstances[index] = RtStableAssetIdLedger.actorInstance(entry.ordinal);
        }
        if (meshCount == 0 && instanceCount == 0 && materialCount == 0
                && textureCount == 0 && retirementCount == 0) {
            identities.accept(stagedEntries, stagedEntryCount, 0);
            framesUnchanged++;
            finish(
                    RtActorSceneCompilerStatus.NO_CHANGES,
                    frame.environmentRevision(), frame.environmentLevelEpoch(),
                    RtActorMaterialCompiler.Status.READY, null
            );
            return;
        }
        RtActorSceneDelta delta = new RtActorSceneDelta(
                frame.environmentRevision(), frame.environmentLevelEpoch(), resourceGeneration,
                trim(textureAssets, textureCount, NO_TEXTURES),
                trim(materialAssets, materialCount, NO_MATERIALS),
                trim(meshes, meshCount, NO_MESHES), trim(instances, instanceCount, NO_INSTANCES),
                removedMeshes, removedInstances
        );
        prepared = delta;
        preparedEntries = stagedEntries;
        preparedEntryCount = stagedEntryCount;
        preparedRetirementCount = retirementCount;
        framesReady++;
        meshUpserts += meshCount;
        instanceUpserts += instanceCount;
        meshRemovals += retirementCount;
        instanceRemovals += retirementCount;
        finish(
                RtActorSceneCompilerStatus.READY,
                frame.environmentRevision(), frame.environmentLevelEpoch(),
                RtActorMaterialCompiler.Status.READY, delta
        );
    }

    private boolean poseChanged(
            RtActorPublishedFrame frame,
            int submission,
            RtActorSceneIdentityTable.Entry entry
    ) {
        int partCount = frame.submissionPartCount(submission);
        if (!entry.active || entry.partAssetIds == null || entry.partAssetIds.length != partCount
                || entry.localPartTransforms == null
                || entry.localPartTransforms.length != partCount * 12) return true;
        RtActorAffineMath.rootRelative(frame, submission, rootRelative);
        if (!RtActorAffineMath.invert(rootRelative, inverseRoot)) {
            throw new IllegalArgumentException("actor root transform is not invertible");
        }
        int firstPart = frame.firstPart(submission);
        for (int offset = 0; offset < partCount; offset++) {
            int part = firstPart + offset;
            if (frame.partSubmission(part) != submission
                    || entry.partAssetIds[offset] != frame.partAssetId(part)) return true;
            RtActorAffineMath.partRelative(frame, part, partRelative);
            RtActorAffineMath.multiply(inverseRoot, partRelative, localPart);
            if (!RtActorAffineMath.finite(localPart)
                    || !RtActorAffineMath.sameDerivedPose(
                    entry.localPartTransforms, offset * 12, localPart, 0, 12
            )) return true;
        }
        return false;
    }

    private static boolean textureTransformChanged(
            RtActorPublishedFrame frame,
            int submission,
            RtActorSceneIdentityTable.Entry entry
    ) {
        for (int element = 0; element < 6; element++) {
            if (Float.compare(
                    entry.textureTransform[element],
                    frame.textureTransformElement(submission, element)
            ) != 0) return true;
        }
        return false;
    }

    private static void commitTextureTransform(
            RtActorPublishedFrame frame,
            int submission,
            RtActorSceneIdentityTable.Entry entry
    ) {
        for (int element = 0; element < 6; element++) {
            entry.textureTransform[element] = frame.textureTransformElement(submission, element);
        }
    }

    private static InstanceRenderState renderState(
            RtActorPublishedFrame frame,
            int submission,
            RtActorSceneIdentityTable.Entry entry,
            RtActorRenderTypeDefinition renderType
    ) {
        boolean transformedUv = frame.hasTextureTransform(submission);
        int outlineColor = frame.outlineColor(submission);
        boolean directionalLighting = !renderType.emissive() && !renderType.noCardinalLighting();
        if (!transformedUv && outlineColor == 0 && !directionalLighting) {
            return InstanceRenderState.defaults();
        }
        InstanceRenderState.Builder builder = InstanceRenderState.builder();
        if (transformedUv) {
            builder.uvTransform(UvTransform.of(
                    frame.textureTransformElement(submission, 0),
                    frame.textureTransformElement(submission, 1),
                    frame.textureTransformElement(submission, 2),
                    frame.textureTransformElement(submission, 3),
                    frame.textureTransformElement(submission, 4),
                    frame.textureTransformElement(submission, 5)
            ));
        }
        if (outlineColor != 0) {
            builder.objectMask(entry.objectMask).outline(OutlineStyle.of(
                    argbToRgba8(outlineColor), 1.0F
            ));
        }
        if (directionalLighting) {
            builder.directionalDiffuse(frame.directionalLightingProfile().state(
                    renderType.perFaceLighting()
            ));
        }
        return builder.build();
    }

    static int argbToRgba8(int argb) {
        return (argb & 0xff00ff00)
                | (argb >>> 16 & 0x000000ff)
                | (argb << 16 & 0x00ff0000);
    }

    private float[] captureLocalTransforms(RtActorPublishedFrame frame, int submission) {
        int partCount = frame.submissionPartCount(submission);
        float[] transforms = new float[Math.multiplyExact(partCount, 12)];
        RtActorAffineMath.rootRelative(frame, submission, rootRelative);
        if (!RtActorAffineMath.invert(rootRelative, inverseRoot)) {
            throw new IllegalArgumentException("actor root transform is not invertible");
        }
        int firstPart = frame.firstPart(submission);
        for (int offset = 0; offset < partCount; offset++) {
            int part = firstPart + offset;
            if (frame.partSubmission(part) != submission) {
                throw new IllegalArgumentException("actor part crossed submission boundary");
            }
            RtActorAffineMath.partRelative(frame, part, partRelative);
            RtActorAffineMath.multiply(inverseRoot, partRelative, localPart);
            if (!RtActorAffineMath.finite(localPart)) {
                throw new IllegalArgumentException("actor local transform is not finite");
            }
            System.arraycopy(localPart, 0, transforms, offset * 12, 12);
        }
        return transforms;
    }

    private static void commitPose(
            RtActorPublishedFrame frame,
            int submission,
            RtActorSceneIdentityTable.Entry entry,
            float[] localTransforms
    ) {
        int partCount = frame.submissionPartCount(submission);
        int[] assetIds = entry.partAssetIds;
        if (assetIds == null || assetIds.length != partCount) assetIds = new int[partCount];
        int firstPart = frame.firstPart(submission);
        for (int offset = 0; offset < partCount; offset++) {
            assetIds[offset] = frame.partAssetId(firstPart + offset);
        }
        entry.partAssetIds = assetIds;
        entry.localPartTransforms = localTransforms;
    }

    private int appendTexture(long textureId, TextureAsset[] output, int count) {
        if (textureId < 0L || acceptedTextureIds.contains(textureId)
                || !stagedTextureIds.add(textureId)) return count;
        TextureAsset texture = materials.textureById(textureId);
        if (texture == null) throw new IllegalStateException("ready material texture vanished");
        output[count] = texture;
        return count + 1;
    }

    private void finish(
            RtActorSceneCompilerStatus status,
            long environmentRevision,
            long environmentLevelEpoch,
            RtActorMaterialCompiler.Status materialStatus,
            RtActorSceneDelta delta
    ) {
        lastStatus = status;
        lastEnvironmentRevision = environmentRevision;
        lastEnvironmentLevelEpoch = environmentLevelEpoch;
        lastMaterialStatus = materialStatus;
        lastDelta = delta;
    }

    private RtActorSceneIdentityTable.Entry[] ensureEntryScratch(int required) {
        if (required <= entryScratch.length) return entryScratch;
        int capacity = entryScratch.length;
        while (capacity < required) capacity = Math.min(1 << 16, capacity << 1);
        if (capacity < required) throw new IllegalStateException("actor entry scratch capacity exhausted");
        entryScratch = Arrays.copyOf(entryScratch, capacity);
        return entryScratch;
    }

    private static TextureAsset[] trim(TextureAsset[] values, int count, TextureAsset[] empty) {
        return count == 0 ? empty : count == values.length ? values : Arrays.copyOf(values, count);
    }
    private static MaterialAsset[] trim(MaterialAsset[] values, int count, MaterialAsset[] empty) {
        return count == 0 ? empty : count == values.length ? values : Arrays.copyOf(values, count);
    }
    private static MeshAsset[] trim(MeshAsset[] values, int count, MeshAsset[] empty) {
        return count == 0 ? empty : count == values.length ? values : Arrays.copyOf(values, count);
    }
    private static SceneInstance[] trim(SceneInstance[] values, int count, SceneInstance[] empty) {
        return count == 0 ? empty : count == values.length ? values : Arrays.copyOf(values, count);
    }
}
