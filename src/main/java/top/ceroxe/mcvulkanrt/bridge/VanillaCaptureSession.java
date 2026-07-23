package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicModelIdentity;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderSceneCollector;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderLane;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Owns all mutable capture state for one vanilla render owner. */
final class VanillaCaptureSession {
    private static final long BLOCK_ENTITY_MODEL_NAMESPACE = 0x0500_0000_0000_0000L;
    private static final long FEATURE_NAMESPACE = 0x0600_0000_0000_0000L;
    private static final long FIRST_PERSON_MODEL_NAMESPACE = 0x0700_0000_0000_0000L;
    private static final long FIRST_PERSON_FEATURE_NAMESPACE = 0x0800_0000_0000_0000L;
    private static final int MAX_MODELS_PER_OWNER = 256;
    private static final int MAX_FEATURES_PER_OWNER = 4_096;
    private static final int MAX_CUBES_PER_MODEL = 65_536;

    private final Owner owner;
    private final VanillaFrameCameraSnapshots.Snapshot cameraSnapshot;
    private final Matrix4f submitPrefix;
    private final long frameEpoch;
    private final long lifecycleEpoch;
    private final CaptureMode captureMode;
    private final boolean legacyTestSink;
    private final GeometryAssetResolver geometryAssetResolver;
    private final ModelOrdinalResolver modelOrdinalResolver;
    private final FeatureOrdinalResolver featureOrdinalResolver;
    private final List<SeenSubmission> submissions = new ArrayList<>();
    private Map<FeatureOccurrenceKey, Integer> featureOccurrences;
    private List<DynamicRenderScene.DynamicPrimitive> pendingPrimitives;
    private final List<DynamicRenderScene.DynamicModelObservation> pendingModelInstances = new ArrayList<>();
    private List<DynamicRenderScene.BillboardParticle> pendingParticles;
    private List<DynamicRenderScene.Beam> pendingBeams;
    private final ModelSubmissionSink modelSubmissionSink = new ModelSubmissionSink(this);
    VanillaCaptureSession(
            Owner owner,
            VanillaFrameCameraSnapshots.Snapshot cameraSnapshot,
            long frameEpoch,
            long lifecycleEpoch,
            boolean legacyTestSink,
            GeometryAssetResolver geometryAssetResolver,
            ModelOrdinalResolver modelOrdinalResolver,
            FeatureOrdinalResolver featureOrdinalResolver
    ) {
        this.owner = owner;
        this.cameraSnapshot = Objects.requireNonNull(cameraSnapshot, "cameraSnapshot");
        this.submitPrefix = new Matrix4f();
        this.frameEpoch = frameEpoch;
        this.lifecycleEpoch = lifecycleEpoch;
        this.captureMode = CaptureMode.WORLD;
        this.legacyTestSink = legacyTestSink;
        this.geometryAssetResolver = Objects.requireNonNull(geometryAssetResolver, "geometryAssetResolver");
        this.modelOrdinalResolver = Objects.requireNonNull(modelOrdinalResolver, "modelOrdinalResolver");
        this.featureOrdinalResolver = Objects.requireNonNull(featureOrdinalResolver, "featureOrdinalResolver");
    }

    private VanillaCaptureSession(
            VanillaFrameCameraSnapshots.Snapshot cameraSnapshot,
            long frameEpoch,
            long lifecycleEpoch,
            Matrix4fc submitPrefix,
            GeometryAssetResolver geometryAssetResolver,
            ModelOrdinalResolver modelOrdinalResolver,
            FeatureOrdinalResolver featureOrdinalResolver
    ) {
        this.owner = new Owner(
                OwnerKind.FIRST_PERSON,
                0L,
                DynamicRenderScene.PrimitiveKind.HAND_OR_TOOL,
                0x00F0_00F0,
                "first-person"
        );
        this.cameraSnapshot = Objects.requireNonNull(cameraSnapshot, "cameraSnapshot");
        this.submitPrefix = new Matrix4f(Objects.requireNonNull(submitPrefix, "submitPrefix"));
        this.frameEpoch = frameEpoch;
        this.lifecycleEpoch = lifecycleEpoch;
        this.captureMode = CaptureMode.FIRST_PERSON_OVERLAY;
        this.legacyTestSink = false;
        this.geometryAssetResolver = Objects.requireNonNull(geometryAssetResolver, "geometryAssetResolver");
        this.modelOrdinalResolver = Objects.requireNonNull(modelOrdinalResolver, "modelOrdinalResolver");
        this.featureOrdinalResolver = Objects.requireNonNull(featureOrdinalResolver, "featureOrdinalResolver");
    }

    static VanillaCaptureSession firstPerson(
            VanillaFrameCameraSnapshots.Snapshot cameraSnapshot,
            long frameEpoch,
            long lifecycleEpoch,
            Matrix4fc submitPrefix,
            GeometryAssetResolver geometryAssetResolver,
            ModelOrdinalResolver modelOrdinalResolver,
            FeatureOrdinalResolver featureOrdinalResolver
    ) {
        return new VanillaCaptureSession(
                cameraSnapshot,
                frameEpoch,
                lifecycleEpoch,
                submitPrefix,
                geometryAssetResolver,
                modelOrdinalResolver,
                featureOrdinalResolver
        );
    }

    static int requireFeatureOrdinal(int ordinal) {
        if (ordinal < 0 || ordinal >= MAX_FEATURES_PER_OWNER) {
            throw new IllegalArgumentException("vanilla feature ordinal outside encoded range");
        }
        return ordinal;
    }

    Owner owner() {
        return owner;
    }

    boolean hasOwner() {
        return owner != null;
    }

    long frameEpoch() {
        return frameEpoch;
    }

    long lifecycleEpoch() {
        return lifecycleEpoch;
    }

    CameraRenderState diagnosticCamera() {
        return cameraSnapshot.camera();
    }

    Matrix4fc diagnosticSubmitPrefix() {
        return submitPrefix;
    }

    boolean isFirstPerson() {
        return captureMode == CaptureMode.FIRST_PERSON_OVERLAY;
    }

    VanillaMaterialPass applyCaptureMode(VanillaMaterialPass material) {
        Objects.requireNonNull(material, "material");
        return isFirstPerson() ? material.withAlwaysOnTop(true) : material;
    }

    int claimModelOrdinal(
            int submitOrder,
            Model<?> model,
            Object state,
            Matrix4f pose,
            VanillaMaterialPass material,
            VanillaModelRenderStateAdapter.DecalProjection decalProjection
    ) {
        SeenSubmission candidate = SeenSubmission.of(
                submitOrder,
                model,
                state,
                pose,
                material,
                decalProjection
        );
        for (int index = 0; index < submissions.size(); index++) {
            if (submissions.get(index).sameSubmission(candidate)) {
                return -1;
            }
        }
        int occurrence = 0;
        for (int index = 0; index < submissions.size(); index++) {
            if (submissions.get(index).sameModelPass(candidate)) {
                occurrence++;
            }
        }
        submissions.add(candidate);
        return modelOrdinalResolver.resolve(
                owner, submitOrder, model, material, occurrence, frameEpoch, lifecycleEpoch
        );
    }

    int captureModel(
            Model<?> model,
            Object state,
            PoseStack.Pose submitPose,
            VanillaMaterialPass material,
            int modelOrdinal,
            int lightCoords,
            VanillaModelRenderStateAdapter.DecalProjection decalProjection
    ) {
        if (modelOrdinal < 0 || modelOrdinal >= MAX_MODELS_PER_OWNER) {
            throw new IllegalArgumentException("vanilla model ordinal outside encoded range");
        }
        int primitiveStart = legacyTestSink ? pendingPrimitiveCount() : pendingModelInstances.size();
        modelSubmissionSink.configure(material, modelOrdinal, lightCoords);
        VanillaModelRenderStateAdapter.captureInto(
                model,
                state,
                submitPose,
                cameraSnapshot.camera(),
                submitPrefix,
                submitTransformSpace(),
                material,
                decalProjection,
                modelSubmissionSink
        );
        return (legacyTestSink ? pendingPrimitiveCount() : pendingModelInstances.size()) - primitiveStart;
    }

    FeatureSubmission beginFeature(int submitOrder, FeatureKind kind, Object classifier) {
        if (!hasOwner()) {
            throw new IllegalStateException("feature submission requires a registered vanilla owner");
        }
        return new FeatureSubmission(submitOrder, kind, classifier);
    }

    void captureSubmittedItem(
            FeatureSubmission submission,
            VanillaItemRenderStateAdapter.SubmittedQuadCapture capture,
            int lightCoords
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(capture, "capture");
        int ordinal = submission.ordinalForPart(0);
        long primitiveId = owner.featurePrimitiveId(submission.kind.id, ordinal);
        List<DynamicMeshInstance.FaceMaterial> faceMaterials = capture.faceMaterials();
        pendingModelInstances.add(retainedModelInstance(
                primitiveId,
                owner.primitiveKind(),
                capture.asset(),
                worldTransform(capture.transform()),
                faceMaterials,
                lightCoords,
                owner.debugName() + "-item",
                captureRenderLane()
        ));
    }

    void captureMovingBlock(
            FeatureSubmission submission,
            VanillaMovingBlockRenderStateAdapter.Capture capture
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(capture, "capture");
        captureMesh(submission, capture.mesh(), capture.packedLight(), "moving-block");
    }

    void captureGizmoLine(
            FeatureSubmission submission,
            int partOrdinal,
            Vec3 start,
            Vec3 end,
            int rgba8,
            float width
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (start.equals(end) || !Float.isFinite(width) || width <= 0.0F) {
            return;
        }
        pendingBeams().add(new DynamicRenderScene.Beam(
                owner.featurePrimitiveId(submission.kind.id, submission.ordinalForPart(partOrdinal)),
                DynamicRenderScene.BeamKind.GENERIC,
                start.x, start.y, start.z, end.x, end.y, end.z,
                width * 0.5F, rgba8, 0, 0x00F0_00F0, false
        ));
    }

    void captureGizmoPoint(
            FeatureSubmission submission,
            int partOrdinal,
            Vec3 position,
            int rgba8,
            float size
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(position, "position");
        if (!Float.isFinite(size) || size <= 0.0F) {
            return;
        }
        pendingParticles().add(new DynamicRenderScene.BillboardParticle(
                owner.featurePrimitiveId(submission.kind.id, submission.ordinalForPart(partOrdinal)),
                DynamicRenderScene.ParticleKind.OPAQUE_BILLBOARD,
                position.x, position.y, position.z, size, rgba8, 0,
                owner.packedLight(), 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F,
                0.0F, 1.0F, 0.0F, 1.0F, ((rgba8 >>> 24) & 0xFF) / 255.0F
        ));
    }

    void captureShapeOutline(
            FeatureSubmission submission,
            PoseStack poseStack,
            VoxelShape shape,
            int rgba8,
            float width
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(shape, "shape");
        if (!Float.isFinite(width) || width <= 0.0F) {
            return;
        }
        Matrix4f matrix = poseStack.last().pose();
        int boxOrdinal = 0;
        for (AABB box : shape.toAabbs()) {
            Vec3[] corners = {
                    transformPoint(matrix, box.minX, box.minY, box.minZ),
                    transformPoint(matrix, box.maxX, box.minY, box.minZ),
                    transformPoint(matrix, box.maxX, box.maxY, box.minZ),
                    transformPoint(matrix, box.minX, box.maxY, box.minZ),
                    transformPoint(matrix, box.minX, box.minY, box.maxZ),
                    transformPoint(matrix, box.maxX, box.minY, box.maxZ),
                    transformPoint(matrix, box.maxX, box.maxY, box.maxZ),
                    transformPoint(matrix, box.minX, box.maxY, box.maxZ)
            };
            int[][] edges = {
                    {0, 1}, {1, 2}, {2, 3}, {3, 0},
                    {4, 5}, {5, 6}, {6, 7}, {7, 4},
                    {0, 4}, {1, 5}, {2, 6}, {3, 7}
            };
            for (int edgeOrdinal = 0; edgeOrdinal < edges.length; edgeOrdinal++) {
                int[] edge = edges[edgeOrdinal];
                Vec3 start = corners[edge[0]];
                Vec3 end = corners[edge[1]];
                if (start.equals(end)) {
                    continue;
                }
                pendingBeams().add(new DynamicRenderScene.Beam(
                        owner.featurePrimitiveId(
                                submission.kind.id,
                                submission.ordinalForPart(Math.addExact(Math.multiplyExact(boxOrdinal, 12), edgeOrdinal))
                        ),
                        DynamicRenderScene.BeamKind.GENERIC,
                        start.x, start.y, start.z, end.x, end.y, end.z,
                        width * 0.5F, rgba8, 0, 0x00F0_00F0, false
                ));
            }
            boxOrdinal++;
        }
    }

    void captureCustomGeometry(
            FeatureSubmission submission,
            VanillaFeatureGeometryExtractor.CapturedMesh mesh
    ) {
        captureCustomGeometry(submission, mesh, owner.packedLight());
    }

    void captureCustomGeometry(
            FeatureSubmission submission,
            VanillaFeatureGeometryExtractor.CapturedMesh mesh,
            int packedLight
    ) {
        captureMesh(submission, mesh, packedLight, "custom");
    }

    private void captureMesh(
            FeatureSubmission submission,
            VanillaFeatureGeometryExtractor.CapturedMesh mesh,
            int packedLight,
            String debugSuffix
    ) {
        Objects.requireNonNull(submission, "submission");
        Objects.requireNonNull(debugSuffix, "debugSuffix");
        if (mesh == null) {
            return;
        }
        int ordinal = submission.ordinalForNextPart();
        DynamicMeshAsset asset = geometryAssetResolver.resolve(owner, ordinal, mesh.geometry(), lifecycleEpoch);
        List<DynamicMeshInstance.FaceMaterial> faceMaterials = mesh.faceMaterials();
        pendingModelInstances.add(retainedModelInstance(
                owner.featurePrimitiveId(submission.kind.id, ordinal),
                owner.primitiveKind(),
                asset,
                worldTransform(mesh.transform()),
                faceMaterials,
                packedLight,
                owner.debugName() + "-" + debugSuffix,
                captureRenderLane()
        ));
    }

    void captureGeometry(FeatureSubmission submission, VanillaFeatureGeometryExtractor.CapturedGeometry geometry) {
        Objects.requireNonNull(submission, "submission");
        if (geometry instanceof VanillaFeatureGeometryExtractor.CapturedMesh mesh) {
            captureCustomGeometry(submission, mesh);
        } else if (geometry instanceof VanillaFeatureGeometryExtractor.CapturedLines lines) {
            captureLines(submission, lines);
        }
    }

    void captureLines(FeatureSubmission submission, VanillaFeatureGeometryExtractor.CapturedLines lines) {
        Objects.requireNonNull(submission, "submission");
        if (lines == null) {
            return;
        }
        DynamicMeshInstance.AffineTransform transform = worldTransform(lines.transform());
        for (int segmentOrdinal = 0; segmentOrdinal < lines.segments().size(); segmentOrdinal++) {
            VanillaFeatureGeometryExtractor.LineSegment segment = lines.segments().get(segmentOrdinal);
            Vec3 start = transformPoint(transform, segment.start());
            Vec3 end = transformPoint(transform, segment.end());
            if (start.equals(end)) {
                continue;
            }
            pendingBeams().add(new DynamicRenderScene.Beam(
                    owner.featurePrimitiveId(submission.kind.id, submission.ordinalForPart(segmentOrdinal)),
                    DynamicRenderScene.BeamKind.GENERIC,
                    start.x, start.y, start.z,
                    end.x, end.y, end.z,
                    segment.radius(),
                    segment.rgba8(),
                    0,
                    segment.packedLight(),
                    false
            ));
        }
    }

    CommitBatch snapshot() {
        return new CommitBatch(
                snapshotList(pendingPrimitives),
                List.copyOf(pendingModelInstances),
                snapshotList(pendingParticles),
                snapshotList(pendingBeams)
        );
    }

    void discardModelObservations() {
        for (DynamicRenderScene.DynamicModelObservation observation : pendingModelInstances) {
            DynamicRenderSceneCollector.discardCapturedModelObservation(observation);
        }
    }

    private int pendingPrimitiveCount() {
        return pendingPrimitives == null ? 0 : pendingPrimitives.size();
    }

    private List<DynamicRenderScene.DynamicPrimitive> pendingPrimitives() {
        if (pendingPrimitives == null) {
            pendingPrimitives = new ArrayList<>();
        }
        return pendingPrimitives;
    }

    private List<DynamicRenderScene.BillboardParticle> pendingParticles() {
        if (pendingParticles == null) {
            pendingParticles = new ArrayList<>();
        }
        return pendingParticles;
    }

    private List<DynamicRenderScene.Beam> pendingBeams() {
        if (pendingBeams == null) {
            pendingBeams = new ArrayList<>();
        }
        return pendingBeams;
    }

    private static <T> List<T> snapshotList(List<T> values) {
        return values == null || values.isEmpty() ? List.of() : List.copyOf(values);
    }

    private List<DynamicMeshInstance.FaceMaterial> applyCaptureMode(
            List<DynamicMeshInstance.FaceMaterial> faceMaterials
    ) {
        Objects.requireNonNull(faceMaterials, "faceMaterials");
        if (!isFirstPerson()) {
            return faceMaterials;
        }
        ArrayList<DynamicMeshInstance.FaceMaterial> overlayMaterials = new ArrayList<>(faceMaterials.size());
        for (DynamicMeshInstance.FaceMaterial material : faceMaterials) {
            overlayMaterials.add(new DynamicMeshInstance.FaceMaterial(
                    material.textureId(),
                    material.uv0(),
                    material.uv1(),
                    material.uv2(),
                    material.uv3(),
                    material.tintRgba8(),
                    material.tinted(),
                    material.alphaCutout(),
                    material.blendMode(),
                    material.lightEmission(),
                    material.foilMode(),
                    material.outlineRgba8(),
                    material.outlineOnly(),
                    true,
                    material.overlayCoords(),
                    material.decal()
            ));
        }
        return List.copyOf(overlayMaterials);
    }

    private DynamicRenderLane captureRenderLane() {
        return isFirstPerson() ? DynamicRenderLane.ALWAYS_ON_TOP : null;
    }

    private DynamicMeshInstance.AffineTransform worldTransform(
            DynamicMeshInstance.AffineTransform submitTransform
    ) {
        return VanillaModelRenderStateAdapter.worldTransform(
                submitTransform,
                cameraSnapshot.camera(),
                submitPrefix,
                submitTransformSpace()
        );
    }

    private VanillaModelRenderStateAdapter.SubmitTransformSpace submitTransformSpace() {
        return isFirstPerson()
                ? VanillaModelRenderStateAdapter.SubmitTransformSpace.MODEL_VIEW_RELATIVE
                : VanillaModelRenderStateAdapter.SubmitTransformSpace.CAMERA_RELATIVE_WORLD;
    }

    private static Vec3 transformPoint(Matrix4f matrix, double x, double y, double z) {
        return new Vec3(
                matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30(),
                matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31(),
                matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32()
        );
    }

    private static Vec3 transformPoint(DynamicMeshInstance.AffineTransform transform, Vec3 point) {
        return new Vec3(
                transform.m00() * point.x + transform.m01() * point.y
                        + transform.m02() * point.z + transform.m03(),
                transform.m10() * point.x + transform.m11() * point.y
                        + transform.m12() * point.z + transform.m13(),
                transform.m20() * point.x + transform.m21() * point.y
                        + transform.m22() * point.z + transform.m23()
        );
    }

    enum OwnerKind {
        ENTITY,
        BLOCK_ENTITY,
        FIRST_PERSON
    }

    enum FeatureKind {
        ITEM(1),
        MOVING_BLOCK(2),
        LEASH(3),
        SHAPE_OUTLINE(4),
        CUSTOM_GEOMETRY(5),
        GIZMO(6),
        FLAME(8),
        SHADOW(9),
        TEXT(10);

        private final int id;

        FeatureKind(int id) {
            this.id = id;
        }
    }

    private enum CaptureMode {
        WORLD,
        FIRST_PERSON_OVERLAY
    }

    record Owner(
            OwnerKind kind,
            long stableId,
            DynamicRenderScene.PrimitiveKind primitiveKind,
            int packedLight,
            String debugName
    ) {
        Owner {
            kind = Objects.requireNonNull(kind, "kind");
            primitiveKind = Objects.requireNonNull(primitiveKind, "primitiveKind");
            debugName = Objects.requireNonNull(debugName, "debugName");
            if (debugName.isBlank()) {
                throw new IllegalArgumentException("vanilla submit owner debug name must not be blank");
            }
            if (stableId < 0L) {
                throw new IllegalArgumentException("vanilla submit owner id must not be negative");
            }
        }

        long modelPrimitiveId(int modelOrdinal, int cubeOrdinal) {
            if (modelOrdinal < 0 || modelOrdinal >= MAX_MODELS_PER_OWNER
                    || cubeOrdinal < 0 || cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalArgumentException("vanilla model primitive ordinal outside encoded range");
            }
            if (kind == OwnerKind.ENTITY) {
                return DynamicModelIdentity.entityModelPrimitiveId(stableId, modelOrdinal, cubeOrdinal);
            }
            if (kind == OwnerKind.FIRST_PERSON) {
                return FIRST_PERSON_MODEL_NAMESPACE | ((long) modelOrdinal << 16) | cubeOrdinal;
            }
            long mixed = mix64(stableId
                    ^ (long) modelOrdinal * 0x9E37_79B9_7F4A_7C15L
                    ^ (long) cubeOrdinal * 0xD1B5_4A32_D192_ED03L);
            return BLOCK_ENTITY_MODEL_NAMESPACE | (mixed & 0x00FF_FFFF_FFFF_FFFFL);
        }

        long featurePrimitiveId(int featureKind, int ordinal) {
            if (featureKind < 0 || featureKind > 255 || ordinal < 0 || ordinal >= MAX_FEATURES_PER_OWNER) {
                throw new IllegalArgumentException("feature primitive identity outside encoded range");
            }
            long mixed = mix64(stableId
                    ^ (long) featureKind * 0x9E37_79B9_7F4A_7C15L
                    ^ (long) ordinal * 0xD1B5_4A32_D192_ED03L);
            long namespace = kind == OwnerKind.FIRST_PERSON
                    ? FIRST_PERSON_FEATURE_NAMESPACE
                    : FEATURE_NAMESPACE;
            return namespace | (mixed & 0x00FF_FFFF_FFFF_FFFFL);
        }
    }

    static final class CommitBatch {
        private final List<DynamicRenderScene.DynamicPrimitive> primitives;
        private final List<DynamicRenderScene.DynamicModelObservation> modelObservations;
        private final List<DynamicRenderScene.BillboardParticle> particles;
        private final List<DynamicRenderScene.Beam> beams;

        CommitBatch(
                List<DynamicRenderScene.DynamicPrimitive> primitives,
                List<DynamicRenderScene.DynamicModelObservation> modelObservations,
                List<DynamicRenderScene.BillboardParticle> particles,
                List<DynamicRenderScene.Beam> beams
        ) {
            this.primitives = List.copyOf(primitives);
            this.modelObservations = List.copyOf(modelObservations);
            this.particles = List.copyOf(particles);
            this.beams = List.copyOf(beams);
        }

        List<DynamicRenderScene.DynamicPrimitive> primitives() { return primitives; }
        List<DynamicRenderScene.DynamicModelObservation> modelObservations() { return modelObservations; }
        List<DynamicRenderScene.BillboardParticle> particles() { return particles; }
        List<DynamicRenderScene.Beam> beams() { return beams; }

        /** Test/legacy view; the production sink consumes split lanes directly. */
        List<DynamicRenderScene.DynamicModelInstance> modelInstances() {
            if (modelObservations.isEmpty()) {
                return List.of();
            }
            ArrayList<DynamicRenderScene.DynamicModelInstance> instances =
                    new ArrayList<>(modelObservations.size());
            for (DynamicRenderScene.DynamicModelObservation observation : modelObservations) {
                instances.add(observation.materialize());
            }
            return List.copyOf(instances);
        }
    }

    @FunctionalInterface
    interface GeometryAssetResolver {
        DynamicMeshAsset resolve(
                Owner owner,
                int ordinal,
                VanillaFeatureGeometryExtractor.GeometryKey geometry,
                long lifecycleEpoch
        );
    }

    @FunctionalInterface
    interface ModelOrdinalResolver {
        int resolve(
                Owner owner,
                int submitOrder,
                Model<?> model,
                VanillaMaterialPass material,
                int occurrence,
                long frameEpoch,
                long lifecycleEpoch
        );
    }

    @FunctionalInterface
    interface FeatureOrdinalResolver {
        int resolve(
                Owner owner,
                int featureKind,
                int submitOrder,
                Object classifier,
                int occurrence,
                int partOrdinal,
                long frameEpoch,
                long lifecycleEpoch
        );
    }

    /**
     * Scopes every mesh or line emitted by one vanilla submit call. The first
     * materialized part claims the call occurrence lazily, so submissions that
     * resolve to no geometry cannot perturb identities later in the frame.
     */
    final class FeatureSubmission {
        private final int submitOrder;
        private final FeatureKind kind;
        private final Object classifier;
        private int occurrence = -1;
        private int nextPartOrdinal;

        private FeatureSubmission(int submitOrder, FeatureKind kind, Object classifier) {
            this.submitOrder = submitOrder;
            this.kind = Objects.requireNonNull(kind, "kind");
            this.classifier = Objects.requireNonNull(classifier, "classifier");
        }

        int ordinalForNextPart() {
            return ordinalForPart(nextPartOrdinal++);
        }

        int ordinalForPart(int partOrdinal) {
            if (partOrdinal < 0) {
                throw new IllegalArgumentException("feature part ordinal must not be negative");
            }
            if (occurrence < 0) {
                FeatureOccurrenceKey key = new FeatureOccurrenceKey(kind, submitOrder, classifier);
                if (featureOccurrences == null) {
                    featureOccurrences = new HashMap<>();
                }
                occurrence = featureOccurrences.getOrDefault(key, 0);
                featureOccurrences.put(key, Math.addExact(occurrence, 1));
            }
            int ordinal = featureOrdinalResolver.resolve(
                    owner,
                    kind.id,
                    submitOrder,
                    classifier,
                    occurrence,
                    partOrdinal,
                    frameEpoch,
                    lifecycleEpoch
            );
            return requireFeatureOrdinal(ordinal);
        }
    }

    private record FeatureOccurrenceKey(FeatureKind kind, int submitOrder, Object classifier) {
        private FeatureOccurrenceKey {
            kind = Objects.requireNonNull(kind, "kind");
            classifier = Objects.requireNonNull(classifier, "classifier");
        }
    }

    private static final class ModelSubmissionSink implements VanillaModelRenderStateAdapter.CubeSink {
        private final VanillaCaptureSession session;
        private VanillaMaterialPass material;
        private int modelOrdinal;
        private int lightCoords;

        private ModelSubmissionSink(VanillaCaptureSession session) {
            this.session = Objects.requireNonNull(session, "session");
        }

        private void configure(VanillaMaterialPass material, int modelOrdinal, int lightCoords) {
            this.material = Objects.requireNonNull(material, "material");
            this.modelOrdinal = modelOrdinal;
            this.lightCoords = lightCoords;
        }

        @Override
        public void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeOrdinal
        ) {
            if (cubeOrdinal < 0 || cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
            }
            long primitiveId = session.owner.modelPrimitiveId(modelOrdinal, cubeOrdinal);
            if (session.legacyTestSink) {
                session.pendingPrimitives().add(new DynamicRenderScene.DynamicPrimitive(
                        primitiveId,
                        session.owner.primitiveKind(),
                        DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                        transform.translateX(), transform.translateY(), transform.translateZ(),
                        0.0F, 0.0F, 0.0F,
                        1.0F, 1.0F, 1.0F,
                        lightCoords,
                        material.textureId(),
                        0,
                        true,
                        session.owner.debugName(),
                        new DynamicMeshInstance(asset, transform, faceMaterials)
                ));
                return;
            }
            session.pendingModelInstances.add(session.retainedModelInstance(
                    primitiveId,
                    session.owner.primitiveKind(),
                    asset,
                    transform,
                    faceMaterials,
                    lightCoords,
                    session.owner.debugName()
            ));
        }

        @Override
        public void acceptMatrix(
                DynamicMeshAsset asset,
                Matrix4fc objectToWorld,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeOrdinal
        ) {
            if (cubeOrdinal < 0 || cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
            }
            long primitiveId = session.owner.modelPrimitiveId(modelOrdinal, cubeOrdinal);
            if (session.legacyTestSink) {
                accept(asset, new DynamicMeshInstance.AffineTransform(
                        objectToWorld.m00(), objectToWorld.m10(), objectToWorld.m20(), objectToWorld.m30(),
                        objectToWorld.m01(), objectToWorld.m11(), objectToWorld.m21(), objectToWorld.m31(),
                        objectToWorld.m02(), objectToWorld.m12(), objectToWorld.m22(), objectToWorld.m32()
                ), faceMaterials, cubeOrdinal);
                return;
            }
            session.pendingModelInstances.add(session.retainedModelInstance(
                    primitiveId,
                    session.owner.primitiveKind(),
                    asset,
                    objectToWorld,
                    faceMaterials,
                    lightCoords,
                    session.owner.debugName()
            ));
        }
    }

    private DynamicRenderScene.DynamicModelObservation retainedModelInstance(
            long id,
            DynamicRenderScene.PrimitiveKind kind,
            DynamicMeshAsset asset,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials,
            int packedLight,
            String debugName
    ) {
        return retainedModelInstance(
                id, kind, asset, transform, faceMaterials, packedLight, debugName, null
        );
    }

    private DynamicRenderScene.DynamicModelObservation retainedModelInstance(
            long id,
            DynamicRenderScene.PrimitiveKind kind,
            DynamicMeshAsset asset,
            DynamicMeshInstance.AffineTransform transform,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials,
            int packedLight,
            String debugName,
            DynamicRenderLane renderLane
    ) {
        return DynamicRenderSceneCollector.retainCapturedModelObservation(
                id, kind, asset, transform, faceMaterials, packedLight, debugName, renderLane, frameEpoch
        );
    }

    private DynamicRenderScene.DynamicModelObservation retainedModelInstance(
            long id,
            DynamicRenderScene.PrimitiveKind kind,
            DynamicMeshAsset asset,
            Matrix4fc objectToWorld,
            List<DynamicMeshInstance.FaceMaterial> faceMaterials,
            int packedLight,
            String debugName
    ) {
        return DynamicRenderSceneCollector.retainCapturedModelObservation(
                id, kind, asset, objectToWorld, faceMaterials, packedLight, debugName, frameEpoch
        );
    }

    /** Advances the renderer-owned capture-slot epoch without retaining session-local model state. */
    static void beginRetainedModelFrame(long nextFrameEpoch) {
        DynamicRenderSceneCollector.beginCapturedModelFrame(nextFrameEpoch);
    }

    static int retainedModelInstanceCount() {
        return DynamicRenderSceneCollector.retainedCapturedModelInstanceCount();
    }

    private record SeenSubmission(
            int submitOrder,
            Model<?> model,
            Object state,
            VanillaMaterialPass material,
            VanillaModelRenderStateAdapter.DecalProjection decalProjection,
            int m00, int m01, int m02, int m03,
            int m10, int m11, int m12, int m13,
            int m20, int m21, int m22, int m23,
            int m30, int m31, int m32, int m33
    ) {
        private static SeenSubmission of(
                int submitOrder,
                Model<?> model,
                Object state,
                Matrix4f matrix,
                VanillaMaterialPass material,
                VanillaModelRenderStateAdapter.DecalProjection decalProjection
        ) {
            return new SeenSubmission(
                    submitOrder,
                    Objects.requireNonNull(model, "model"),
                    state,
                    Objects.requireNonNull(material, "material"),
                    decalProjection,
                    Float.floatToRawIntBits(matrix.m00()), Float.floatToRawIntBits(matrix.m01()),
                    Float.floatToRawIntBits(matrix.m02()), Float.floatToRawIntBits(matrix.m03()),
                    Float.floatToRawIntBits(matrix.m10()), Float.floatToRawIntBits(matrix.m11()),
                    Float.floatToRawIntBits(matrix.m12()), Float.floatToRawIntBits(matrix.m13()),
                    Float.floatToRawIntBits(matrix.m20()), Float.floatToRawIntBits(matrix.m21()),
                    Float.floatToRawIntBits(matrix.m22()), Float.floatToRawIntBits(matrix.m23()),
                    Float.floatToRawIntBits(matrix.m30()), Float.floatToRawIntBits(matrix.m31()),
                    Float.floatToRawIntBits(matrix.m32()), Float.floatToRawIntBits(matrix.m33())
            );
        }

        private boolean sameSubmission(SeenSubmission other) {
            return submitOrder == other.submitOrder
                    && model == other.model && state == other.state && material.equals(other.material)
                    && Objects.equals(decalProjection, other.decalProjection)
                    && m00 == other.m00 && m01 == other.m01 && m02 == other.m02 && m03 == other.m03
                    && m10 == other.m10 && m11 == other.m11 && m12 == other.m12 && m13 == other.m13
                    && m20 == other.m20 && m21 == other.m21 && m22 == other.m22 && m23 == other.m23
                    && m30 == other.m30 && m31 == other.m31 && m32 == other.m32 && m33 == other.m33;
        }

        private boolean sameModelPass(SeenSubmission other) {
            return submitOrder == other.submitOrder
                    && model == other.model
                    && material.textureId() == other.material.textureId()
                    && material.alphaCutout() == other.material.alphaCutout()
                    && material.blendMode() == other.material.blendMode()
                    && material.outlineOnly() == other.material.outlineOnly()
                    && material.alwaysOnTop() == other.material.alwaysOnTop();
        }
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xFF51_AFD7_ED55_8CCDL;
        value ^= value >>> 33;
        value *= 0xC4CE_B9FE_1A85_EC53L;
        return value ^ value >>> 33;
    }
}
