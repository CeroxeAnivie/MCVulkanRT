package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode;
import top.ceroxe.mcvulkanrt.renderer.scene.FaceDirection;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Locks frame ownership, nesting, abort, and real-geometry-only commit semantics. */
public final class VanillaSubmitCaptureContextSelfTest {
    private static final int PRESSURE_FRAMES = 4096;
    private static final int OWNERS_PER_FRAME = 96;

    private VanillaSubmitCaptureContextSelfTest() {
    }

    public static void main(String[] args) {
        doesNotPublishAnalyticFallbackWithoutGeometry();
        abortsFailedSubmitsWithoutLeakingFacts();
        preservesNestedSubmitOrdering();
        rejectsDuplicateRegistrationAndClearsAtFrameStart();
        reusesDetachedCameraSnapshotPerFrame();
        sustainsFrameLocalOwnerPressure();
        keepsSmokeAggregateWindowsIndependentAndBounded();
        extractsFeatureGeometryWithoutSessionOwnership();
        preservesSubmittedLineTopology();
        reproducesVanillaLeashCurveAndLighting();
        isolatesFirstPersonIdsAndPrefixTransform();
        preservesModelSlotsAcrossOptionalFeatureChanges();
        rejectsUnboundedSameFrameModelPasses();
        preservesFeatureSlotsAcrossOptionalSubmissions();
        preservesSessionFeatureIdsAcrossOptionalSubmissions();
        ignoresEmptyFeatureSubmissionsForOccurrenceIdentity();
        isolatesFeatureSlotsByVanillaOrder();
        keepsDynamicPayloadOutsideFeatureIdentity();
        rejectsUnboundedSameFrameFeatures();
        versionsCustomGeometryPerOwnerSlot();
        retiresDynamicCaptureCachesAtClientBoundary();
        rejectsStaleLifecycleCacheWrites();
        rejectsStaleSessionCommitAcrossClientBoundary();
        preservesMovingBlockTopologyMaterialAndTransform();
        preservesTransparentItemAlphaCutoutSemantics();
        System.out.println("VanillaSubmitCaptureContextSelfTest passed");
    }

    private static void doesNotPublishAnalyticFallbackWithoutGeometry() {
        ArrayList<DynamicRenderScene.DynamicPrimitive> committed = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(committed::add)) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            DynamicRenderScene.DynamicPrimitive fallback = fallback(1L);
            VanillaSubmitCaptureContext.registerEntity(state, 1L, fallback);
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 1,
                    "entity extraction must register one pending owner");
            try (VanillaSubmitCaptureContext.CaptureSession session =
                         VanillaSubmitCaptureContext.open(state, camera())) {
                require(committed.isEmpty(), "opening submit must not publish fallback early");
                session.commit();
            }
            require(committed.isEmpty(),
                    "successful submit without real geometry must not publish an analytic placeholder");
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "submit must consume its owner registration");
        }
    }

    private static void abortsFailedSubmitsWithoutLeakingFacts() {
        ArrayList<DynamicRenderScene.DynamicPrimitive> committed = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(committed::add)) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            VanillaSubmitCaptureContext.registerEntity(state, 2L, fallback(2L));
            try (VanillaSubmitCaptureContext.CaptureSession session =
                         VanillaSubmitCaptureContext.open(state, camera())) {
                // Deliberately do not commit: this models renderer.submit throwing.
            }
            require(committed.isEmpty(), "aborted vanilla submit must not publish partial RT state");
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "aborted submit must still release its owner registration");
        }
    }

    private static void preservesNestedSubmitOrdering() {
        ArrayList<Long> committedIds = new ArrayList<>();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> committedIds.add(primitive.id()))) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState outer = new EntityRenderState();
            EntityRenderState inner = new EntityRenderState();
            VanillaSubmitCaptureContext.registerEntity(outer, 10L, fallback(10L));
            VanillaSubmitCaptureContext.registerEntity(inner, 11L, fallback(11L));
            try (VanillaSubmitCaptureContext.CaptureSession outerSession =
                         VanillaSubmitCaptureContext.open(outer, camera())) {
                try (VanillaSubmitCaptureContext.CaptureSession innerSession =
                             VanillaSubmitCaptureContext.open(inner, camera())) {
                    innerSession.commit();
                }
                outerSession.commit();
            }
            require(committedIds.isEmpty(),
                    "nested submits without real geometry must not leak analytic placeholders");
        }
    }

    private static void rejectsDuplicateRegistrationAndClearsAtFrameStart() {
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> {
                     })) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            DynamicRenderScene.DynamicPrimitive fallback = fallback(20L);
            VanillaSubmitCaptureContext.registerEntity(state, 20L, fallback);
            expectFailure(() -> VanillaSubmitCaptureContext.registerEntity(state, 20L, fallback));
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 1,
                    "duplicate rejection must preserve the original owner registration");
            VanillaSubmitCaptureContext.frameStart();
            require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                    "frame start must release render states that were extracted but never submitted");
        }
    }

    private static void sustainsFrameLocalOwnerPressure() {
        AtomicLong committed = new AtomicLong();
        EntityRenderState[] states = new EntityRenderState[OWNERS_PER_FRAME];
        for (int owner = 0; owner < states.length; owner++) {
            states[owner] = new EntityRenderState();
        }
        CameraRenderState camera = camera();
        long started = System.nanoTime();
        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSink(primitive -> committed.incrementAndGet())) {
            for (int frame = 0; frame < PRESSURE_FRAMES; frame++) {
                VanillaSubmitCaptureContext.frameStart();
                for (int owner = 0; owner < states.length; owner++) {
                    VanillaSubmitCaptureContext.registerEntity(states[owner], owner, fallback(owner));
                }
                for (EntityRenderState state : states) {
                    try (VanillaSubmitCaptureContext.CaptureSession session =
                                 VanillaSubmitCaptureContext.open(state, camera)) {
                        session.commit();
                    }
                }
                require(VanillaSubmitCaptureContext.registeredOwnerCount() == 0,
                        "pressure frame leaked owner registrations");
            }
        }
        long expectedSessions = (long) PRESSURE_FRAMES * OWNERS_PER_FRAME;
        require(committed.get() == 0L, "pressure test published analytic owner placeholders");
        double elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0D;
        System.out.println("Vanilla submit pressure: frames=" + PRESSURE_FRAMES
                + ", ownersPerFrame=" + OWNERS_PER_FRAME
                + ", sessionsPerSecond=" + Math.round(expectedSessions / elapsedSeconds));
    }

    private static void reusesDetachedCameraSnapshotPerFrame() {
        VanillaFrameCameraSnapshots snapshots = new VanillaFrameCameraSnapshots();
        CameraRenderState source = camera();
        source.pos = new Vec3(3.0D, 4.0D, 5.0D);
        source.viewRotationMatrix = new Matrix4f().translation(7.0F, 8.0F, 9.0F);

        VanillaFrameCameraSnapshots.Snapshot first = snapshots.snapshot(source);
        CameraRenderState firstCamera = first.camera();
        source.pos = new Vec3(30.0D, 40.0D, 50.0D);
        source.viewRotationMatrix.translation(70.0F, 80.0F, 90.0F);

        VanillaFrameCameraSnapshots.Snapshot shared = snapshots.snapshot(source);
        require(first == shared, "one vanilla camera must produce one shared frame snapshot");
        require(shared.camera() != source, "capture sessions must not retain vanilla's mutable camera state");
        require(firstCamera.pos.equals(new Vec3(3.0D, 4.0D, 5.0D)),
                "mutating vanilla camera state must not alter the active capture snapshot");
        requireNear(firstCamera.viewRotationMatrix.m30(), 7.0F,
                "snapshot matrix must remain isolated from source mutation");
        require(snapshots.count() == 1, "same-frame owners must share one detached camera snapshot");

        snapshots.clear();
        VanillaFrameCameraSnapshots.Snapshot nextFrame = snapshots.snapshot(source);
        require(nextFrame != first, "a new frame must publish a fresh camera snapshot");
        require(nextFrame.camera().pos.equals(new Vec3(30.0D, 40.0D, 50.0D)),
                "the next frame must capture the new vanilla camera position");
        requireNear(nextFrame.camera().viewRotationMatrix.m30(), 70.0F,
                "the next frame must capture the new vanilla camera matrix");
    }

    private static void keepsSmokeAggregateWindowsIndependentAndBounded() {
        long captureStart = 10_000_000_000L;
        long ownerStart = captureStart + 400_000_000L;
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(captureStart, captureStart + 999_999_999L),
                "capture diagnostics must not emit before one complete second");
        require(VanillaSubmitCaptureContext.smokeWindowElapsed(captureStart, captureStart + 1_000_000_000L),
                "capture diagnostics must emit at the one-second boundary");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, captureStart + 1_000_000_000L),
                "owner diagnostics require their own window instead of inheriting capture time");
        require(VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, ownerStart + 1_000_000_000L),
                "owner diagnostics must become due from their independent start");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart + 1_000_000_000L,
                        ownerStart + 1_000_000_001L),
                "resetting the owner window after emit must suppress per-frame log storms");
        require(!VanillaSubmitCaptureContext.smokeWindowElapsed(ownerStart, ownerStart - 1L),
                "a non-monotonic test clock must fail closed");
    }

    private static void versionsCustomGeometryPerOwnerSlot() {
        float[] positions = {
                0.0F, 0.0F, 0.0F,
                1.0F, 0.0F, 0.0F,
                1.0F, 1.0F, 0.0F,
                0.0F, 1.0F, 0.0F
        };
        int[] indices = {0, 1, 2, 0, 2, 3};
        List<DynamicMeshAsset.Face> faces = List.of(
                new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Z.ordinal(), true)
        );
        DynamicMeshAsset first = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY, 41L, 0, positions, indices, faces
        );
        DynamicMeshAsset second = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY, 41L, 0,
                positions.clone(), indices.clone(), faces
        );
        require(first == second, "unchanged owner geometry slot must reuse its persistent asset object");

        float[] changedPositions = positions.clone();
        changedPositions[3] = 2.0F;
        DynamicMeshAsset changed = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY, 41L, 0,
                changedPositions, indices, faces
        );
        require(changed.id() == first.id(), "changed owner geometry must preserve its persistent asset id");
        require(changed.revision() == first.revision() + 1L,
                "changed owner geometry must advance exactly one asset revision");

        DynamicMeshAsset otherOwner = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY, 42L, 0,
                changedPositions, indices, faces
        );
        require(otherOwner.id() != changed.id(),
                "different owners must never share mutable custom asset identity");
        require(otherOwner.revision() == 1L, "a different owner's custom slot must start at revision one");

        DynamicMeshAsset otherOrdinal = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY, 41L, 1,
                changedPositions, indices, faces
        );
        require(otherOrdinal.id() != changed.id(),
                "different custom ordinals for one owner must remain independent assets");
    }

    private static void retiresDynamicCaptureCachesAtClientBoundary() {
        DynamicMeshAsset beforeReset = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY,
                41L,
                0,
                new float[]{
                        0.0F, 0.0F, 0.0F,
                        1.0F, 0.0F, 0.0F,
                        1.0F, 1.0F, 0.0F,
                        0.0F, 1.0F, 0.0F
                },
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Z.ordinal(), true))
        );
        require(VanillaSubmitCaptureContext.cachedCustomGeometryAssetCount() > 0,
                "world capture cache must own the persistent custom asset before teardown");

        VanillaSubmitCaptureContext.resetClientCaches();
        require(VanillaSubmitCaptureContext.cachedCustomGeometryAssetCount() == 0,
                "client teardown must release every retained custom asset");

        DynamicMeshAsset afterReset = VanillaSubmitCaptureContext.customGeometryAsset(
                VanillaCaptureSession.OwnerKind.ENTITY,
                41L,
                0,
                new float[]{
                        0.0F, 0.0F, 0.0F,
                        1.0F, 0.0F, 0.0F,
                        1.0F, 1.0F, 0.0F,
                        0.0F, 1.0F, 0.0F
                },
                new int[]{0, 1, 2, 0, 2, 3},
                List.of(new DynamicMeshAsset.Face(FaceDirection.POSITIVE_Z.ordinal(), true))
        );
        require(afterReset.id() != beforeReset.id() && afterReset.revision() == 1L,
                "reused owner ids after teardown must receive a fresh dynamic asset identity");
    }

    private static void preservesMovingBlockTopologyMaterialAndTransform() {
        PoseStack poseStack = new PoseStack();
        poseStack.translate(7.25D, 3.5D, -2.75D);
        List<VanillaMovingBlockRenderStateAdapter.EmittedQuad> cube = List.of(
                movingQuad(FaceDirection.NEGATIVE_X, quad(0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 1.0F), 2, 5),
                movingQuad(FaceDirection.POSITIVE_X, quad(1.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F), 3, 6),
                movingQuad(FaceDirection.NEGATIVE_Y, quad(0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 1.0F), 4, 7),
                movingQuad(FaceDirection.POSITIVE_Y, quad(0.0F, 1.0F, 0.0F, 1.0F, 1.0F, 1.0F), 5, 8),
                movingQuad(FaceDirection.NEGATIVE_Z, quad(0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 0.0F), 6, 9),
                movingQuad(FaceDirection.POSITIVE_Z, quad(0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F), 7, 10)
        );
        VanillaMovingBlockRenderStateAdapter.Capture capture =
                VanillaMovingBlockRenderStateAdapter.buildCapture(poseStack, cube, false, 0);
        require(capture != null, "six emitted moving-block faces must produce an RT capture");
        DynamicMeshAsset asset = capture.mesh().geometry().createAsset(9_101L, 1L);
        require(asset.vertexCount() == 24 && asset.faceCount() == 6 && asset.triangleCount() == 12,
                "a full moving cube must remain six quads instead of collapsing to crossed item planes");
        requireNear(capture.mesh().transform().translateX(), 7.25F, "moving-block pose x");
        requireNear(capture.mesh().transform().translateY(), 3.5F, "moving-block pose y");
        requireNear(capture.mesh().transform().translateZ(), -2.75F, "moving-block pose z");
        require(LightCoordsUtil.block(capture.packedLight()) == 7
                        && LightCoordsUtil.sky(capture.packedLight()) == 10,
                "moving-block capture must retain the brightest emitted block and sky light channels");
        for (DynamicMeshInstance.FaceMaterial material : capture.mesh().faceMaterials()) {
            require(material.textureId() == 37 && material.tintRgba8() == 0xFF66_99CC,
                    "moving-block capture must retain final vanilla texture and tint facts");
            require(material.blendMode() == RtBlendMode.OPAQUE && !material.alphaCutout(),
                    "ordinary moving cube faces must retain their opaque material lane");
        }

        VanillaMovingBlockRenderStateAdapter.EmittedQuad leafLike = new VanillaMovingBlockRenderStateAdapter.EmittedQuad(
                quad(0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 0.0F),
                movingFace(FaceDirection.POSITIVE_Z, true, true),
                0xFF22_8844,
                LightCoordsUtil.pack(11, 13)
        );
        VanillaMovingBlockRenderStateAdapter.Capture forcedOpaque =
                VanillaMovingBlockRenderStateAdapter.buildCapture(new PoseStack(), List.of(leafLike), true, 0);
        DynamicMeshInstance.FaceMaterial forcedMaterial = forcedOpaque.mesh().faceMaterials().getFirst();
        require(forcedMaterial.blendMode() == RtBlendMode.OPAQUE && !forcedMaterial.alphaCutout(),
                "disabled cutout leaves must use vanilla's forced-solid moving-block material lane");

        VanillaCaptureSession session = worldSession(featureOwner(0x00FF_FF21L, "moving-block"), 401L);
        session.captureMovingBlock(
                session.beginFeature(0, VanillaCaptureSession.FeatureKind.MOVING_BLOCK, "moving-block"),
                capture
        );
        DynamicRenderScene.DynamicModelInstance instance = session.snapshot().modelInstances().getFirst();
        require(instance.debugName().endsWith("-moving-block"),
                "moving blocks must stay in their dedicated dynamic model lane instead of the item fallback");
        require(instance.packedLight() == capture.packedLight(),
                "moving-block packed light must reach the dynamic material publication");
    }

    private static void preservesTransparentItemAlphaCutoutSemantics() {
        require(VanillaItemRenderStateAdapter.itemAlphaCutout(false, true),
                "a transparent item sprite must use alpha rejection even when its baked quad is not a chunk CUTOUT layer");
        require(VanillaItemRenderStateAdapter.itemAlphaCutout(true, false),
                "source alpha-cutout metadata must remain authoritative for opaque texture regions");
        require(!VanillaItemRenderStateAdapter.itemAlphaCutout(false, false),
                "an opaque item face must not be moved into the alpha-cutout BLAS geometry");
    }

    private static VanillaMovingBlockRenderStateAdapter.EmittedQuad movingQuad(
            FaceDirection direction,
            float[] positions,
            int blockLight,
            int skyLight
    ) {
        return new VanillaMovingBlockRenderStateAdapter.EmittedQuad(
                positions,
                movingFace(direction, false, false),
                0xFF66_99CC,
                LightCoordsUtil.pack(blockLight, skyLight)
        );
    }

    private static VanillaMaterialExtractor.DynamicMeshFaceData movingFace(
            FaceDirection direction,
            boolean alphaCutout,
            boolean translucent
    ) {
        return new VanillaMaterialExtractor.DynamicMeshFaceData(
                direction.ordinal(),
                37,
                0x0001_0002,
                0x0003_0004,
                0x0005_0006,
                0x0007_0008,
                true,
                alphaCutout,
                translucent,
                true,
                0
        );
    }

    private static float[] quad(
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ
    ) {
        return new float[]{
                minX, minY, minZ,
                maxX, minY, minZ,
                maxX, maxY, maxZ,
                minX, maxY, maxZ
        };
    }

    private static void extractsFeatureGeometryWithoutSessionOwnership() {
        int rgba8 = 0xFF33_66CC;
        VanillaFeatureGeometryExtractor.CapturedMesh mesh = VanillaFeatureGeometryExtractor.captureGizmoQuad(
                new Vec3(0.0D, 0.0D, 0.0D),
                new Vec3(1.0D, 0.0D, 0.0D),
                new Vec3(1.0D, 1.0D, 0.0D),
                new Vec3(0.0D, 1.0D, 0.0D),
                rgba8
        );
        require(mesh != null, "quad feature extraction must produce immutable mesh facts");
        DynamicMeshAsset asset = mesh.geometry().createAsset(9_001L, 1L);
        require(asset.vertexCount() == 4, "feature extraction must preserve four source vertices");
        require(asset.faceCount() == 1 && asset.triangleCount() == 2,
                "feature extraction must convert one quad into one face and two triangles");
        require(mesh.faceMaterials().size() == 1 && mesh.faceMaterials().getFirst().tintRgba8() == rgba8,
                "feature extraction must preserve the submitted vertex color in face material state");
    }

    private static void preservesSubmittedLineTopology() {
        int packedLight = LightCoordsUtil.pack(7, 13);
        VanillaFeatureGeometryExtractor.CapturedGeometry geometry =
                VanillaFeatureGeometryExtractor.captureGeometry(
                        PrimitiveTopology.LINES,
                        DynamicMeshInstance.AffineTransform.identity(),
                        material(),
                        vertices -> {
                            vertices.addVertex(0.0F, 0.25F, 0.0F)
                                    .setColor(0xFF00_0000)
                                    .setLight(packedLight)
                                    .setLineWidth(2.0F);
                            vertices.addVertex(1.0F, 0.75F, 0.0F)
                                    .setColor(0xFF00_0000)
                                    .setLight(packedLight)
                                    .setLineWidth(2.0F);
                            vertices.addVertex(1.0F, 0.75F, 0.0F)
                                    .setColor(0xFF00_0000)
                                    .setLight(packedLight)
                                    .setLineWidth(2.0F);
                            vertices.addVertex(2.0F, 1.5F, 0.0F)
                                    .setColor(0xFF00_0000)
                                    .setLight(packedLight)
                                    .setLineWidth(2.0F);
                        }
                );
        require(geometry instanceof VanillaFeatureGeometryExtractor.CapturedLines,
                "LINES submissions must remain line facts instead of being coerced into triangle meshes");
        VanillaFeatureGeometryExtractor.CapturedLines lines =
                (VanillaFeatureGeometryExtractor.CapturedLines) geometry;
        require(lines.segments().size() == 2,
                "four fishing-line vertices must preserve two independent vanilla segments");
        requireNear(lines.segments().getFirst().radius(), 0.005F,
                "raster line width must convert to a bounded RT world radius");
        require(lines.segments().getFirst().packedLight() == packedLight,
                "custom line extraction must retain per-vertex packed light");
    }

    private static void reproducesVanillaLeashCurveAndLighting() {
        EntityRenderState.LeashState state = new EntityRenderState.LeashState();
        state.offset = new Vec3(0.25D, 1.0D, -0.5D);
        state.start = new Vec3(10.25D, 65.0D, -4.5D);
        state.end = new Vec3(14.25D, 61.0D, 1.5D);
        state.startBlockLight = 2;
        state.endBlockLight = 14;
        state.startSkyLight = 15;
        state.endSkyLight = 3;
        state.slack = true;
        PoseStack poseStack = new PoseStack();
        poseStack.translate(10.0D, 64.0D, -4.0D);

        VanillaFeatureGeometryExtractor.CapturedLines lines =
                VanillaFeatureGeometryExtractor.captureLeash(poseStack, state);
        require(lines != null && lines.segments().size() == 24,
                "vanilla leash capture must preserve exactly 24 curve segments");
        VanillaFeatureGeometryExtractor.LineSegment first = lines.segments().getFirst();
        VanillaFeatureGeometryExtractor.LineSegment last = lines.segments().getLast();
        require(first.start().equals(Vec3.ZERO),
                "leash geometry must start at the translated attachment origin");
        requireNear((float) last.end().x, 4.0F, "leash endpoint x");
        requireNear((float) last.end().y, -4.0F, "leash endpoint y");
        requireNear((float) last.end().z, 6.0F, "leash endpoint z");
        require(LightCoordsUtil.block(first.packedLight()) == 2
                        && LightCoordsUtil.sky(first.packedLight()) == 15,
                "first leash segment must retain start light");
        require(LightCoordsUtil.block(last.packedLight()) == 13
                        && LightCoordsUtil.sky(last.packedLight()) == 3,
                "last leash segment must use vanilla truncating light interpolation");
        double halfProgress = 12.0D / 24.0D;
        double slackMidpoint = lines.segments().get(12).start().y;
        require(Math.abs(slackMidpoint - (-4.0D * halfProgress)) > 0.25D,
                "slack leash must retain vanilla's quadratic curve rather than a straight line");
    }

    private static void isolatesFirstPersonIdsAndPrefixTransform() {
        VanillaCaptureSession.Owner worldOwner = new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                0L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00F0_00F0,
                "world-zero"
        );
        VanillaCaptureSession.Owner firstPersonOwner = new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.FIRST_PERSON,
                0L,
                DynamicRenderScene.PrimitiveKind.HAND_OR_TOOL,
                0x00F0_00F0,
                "first-person"
        );
        require(worldOwner.featurePrimitiveId(5, 0) != firstPersonOwner.featurePrimitiveId(5, 0),
                "first-person features must never collide with stable entity zero");
        require(firstPersonOwner.featurePrimitiveId(5, 0) == firstPersonOwner.featurePrimitiveId(5, 0),
                "first-person feature IDs must remain deterministic across frames");

        CameraRenderState camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.viewRotationMatrix = new Matrix4f();
        VanillaCaptureSession session = VanillaCaptureSession.firstPerson(
                new VanillaFrameCameraSnapshots().snapshot(camera),
                7L,
                1L,
                new Matrix4f().translation(3.0F, 4.0F, 5.0F),
                (owner, ordinal, geometry, lifecycle) -> geometry.createAsset(10_000L + ordinal, 1L),
                (owner, submitOrder, model, material, occurrence, epoch, lifecycle) -> occurrence,
                (owner, featureKind, submitOrder, classifier, occurrence, partOrdinal, epoch, lifecycle) -> partOrdinal
        );
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                0,
                VanillaCaptureSession.FeatureKind.LEASH,
                "first-person-line"
        );
        session.captureLines(submission, new VanillaFeatureGeometryExtractor.CapturedLines(
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(new VanillaFeatureGeometryExtractor.LineSegment(
                        Vec3.ZERO,
                        new Vec3(1.0D, 0.0D, 0.0D),
                        0.01F,
                        0xFFFF_FFFF,
                        0x00F0_00F0
                ))
        ));
        DynamicRenderScene.Beam beam = session.snapshot().beams().getFirst();
        requireNear((float) beam.startX(), 3.0F, "first-person prefix start x");
        requireNear((float) beam.startY(), 4.0F, "first-person prefix start y");
        requireNear((float) beam.startZ(), 5.0F, "first-person prefix start z");
        requireNear((float) beam.endX(), 4.0F, "first-person prefix end x");
        require(session.applyCaptureMode(material()).alwaysOnTop(),
                "every first-person material must route to the overlay depth lane");
    }

    private static void preservesModelSlotsAcrossOptionalFeatureChanges() {
        VanillaCaptureSession.Owner owner = new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                0x00FF_FF01L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00F0_00F0,
                "stable-model-slots"
        );
        net.minecraft.client.model.Model<Object> optional = model();
        net.minecraft.client.model.Model<Object> survivor = model();
        int optionalSlot = VanillaSubmitCaptureContext.stableModelOrdinal(owner, 0, optional, material(), 0, 100L);
        int survivorSlot = VanillaSubmitCaptureContext.stableModelOrdinal(owner, 1, survivor, material(), 0, 100L);
        require(optionalSlot != survivorSlot, "independent model passes require independent stable slots");

        VanillaMaterialPass changedMaterial = new VanillaMaterialPass(
                91,
                0xFF33_66CC,
                true,
                material().alphaCutout(),
                material().blendMode(),
                7,
                2,
                0,
                false,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                material().uvTransform()
        );
        int survivorNextFrame = VanillaSubmitCaptureContext.stableModelOrdinal(
                owner, 1, survivor, changedMaterial, 0, 101L
        );
        require(survivorNextFrame == survivorSlot,
                "texture, tint, emission, foil and other material payload changes must update one persistent model slot");
        require(VanillaSubmitCaptureContext.stableModelOrdinal(owner, 0, optional, material(), 0, 102L)
                        == optionalSlot,
                "a temporarily absent equipment layer must recover its original model slot");
    }

    private static void rejectsUnboundedSameFrameModelPasses() {
        VanillaCaptureSession.Owner owner = new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                0x00FF_FF02L,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00F0_00F0,
                "bounded-model-slots"
        );
        net.minecraft.client.model.Model<Object> model = model();
        for (int occurrence = 0; occurrence < 256; occurrence++) {
            require(VanillaSubmitCaptureContext.stableModelOrdinal(
                            owner, 0, model, material(), occurrence, 200L
                    ) == occurrence,
                    "fresh model pass slots must allocate the lowest free stable ordinal");
        }
        require(expectFailure(() -> VanillaSubmitCaptureContext.stableModelOrdinal(
                        owner, 0, model, material(), 256, 200L
                )) instanceof IllegalStateException,
                "one frame must never alias more model passes than the encoded 256-slot namespace");
    }

    private static void preservesFeatureSlotsAcrossOptionalSubmissions() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF03L, "stable-feature-slots");
        int optionalSlot = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 5, 0, "optional-custom-pipeline", 0, 0, 300L
        );
        int survivorSlot = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 1, 0, "held-item", 0, 0, 300L
        );
        require(optionalSlot != survivorSlot, "independent feature semantics require independent stable slots");

        int survivorWithoutOptional = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 1, 0, "held-item", 0, 0, 301L
        );
        require(survivorWithoutOptional == survivorSlot,
                "removing an earlier optional feature must not renumber a surviving item slot");
        require(VanillaSubmitCaptureContext.stableFeatureOrdinal(
                        owner, 5, 0, "optional-custom-pipeline", 0, 0, 302L
                ) == optionalSlot,
                "a returning optional custom feature must recover its persistent slot");
    }

    private static void preservesSessionFeatureIdsAcrossOptionalSubmissions() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF07L, "session-feature-slots");
        VanillaFeatureGeometryExtractor.CapturedLines line = singleLine();
        VanillaCaptureSession firstFrame = worldSession(owner, 340L);
        firstFrame.captureLines(
                firstFrame.beginFeature(0, VanillaCaptureSession.FeatureKind.SHADOW, "optional-shadow"),
                line
        );
        firstFrame.captureLines(
                firstFrame.beginFeature(1, VanillaCaptureSession.FeatureKind.LEASH, "surviving-leash"),
                line
        );
        long survivorId = firstFrame.snapshot().beams().get(1).id();

        VanillaCaptureSession secondFrame = worldSession(owner, 341L);
        secondFrame.captureLines(
                secondFrame.beginFeature(1, VanillaCaptureSession.FeatureKind.LEASH, "surviving-leash"),
                line
        );
        require(secondFrame.snapshot().beams().getFirst().id() == survivorId,
                "session wiring must preserve a surviving feature ID when an earlier feature disappears");
    }

    private static void ignoresEmptyFeatureSubmissionsForOccurrenceIdentity() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF08L, "empty-feature-occurrence");
        VanillaCaptureSession firstFrame = worldSession(owner, 350L);
        firstFrame.captureLines(
                firstFrame.beginFeature(0, VanillaCaptureSession.FeatureKind.LEASH, "same-classifier"),
                null
        );
        firstFrame.captureLines(
                firstFrame.beginFeature(0, VanillaCaptureSession.FeatureKind.LEASH, "same-classifier"),
                singleLine()
        );
        long firstId = firstFrame.snapshot().beams().getFirst().id();

        VanillaCaptureSession secondFrame = worldSession(owner, 351L);
        secondFrame.captureLines(
                secondFrame.beginFeature(0, VanillaCaptureSession.FeatureKind.LEASH, "same-classifier"),
                singleLine()
        );
        require(secondFrame.snapshot().beams().getFirst().id() == firstId,
                "a feature that emits no geometry must not consume a same-classifier occurrence");
    }

    private static void isolatesFeatureSlotsByVanillaOrder() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF04L, "ordered-feature-slots");
        int baseOrder = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 10, 0, "text", 0, 0, 310L
        );
        int overlayOrder = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 10, 1, "text", 0, 0, 310L
        );
        require(baseOrder != overlayOrder, "vanilla order zero and one must occupy independent feature slots");
        require(VanillaSubmitCaptureContext.stableFeatureOrdinal(
                        owner, 10, 1, "text", 0, 0, 311L
                ) == overlayOrder,
                "a higher-order pass must remain stable when the lower-order pass is absent");
    }

    private static void keepsDynamicPayloadOutsideFeatureIdentity() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF05L, "dynamic-feature-payload");
        int originalSlot = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 1, 0, "third-person-item", 0, 0, 320L
        );
        int changedPayloadSlot = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 1, 0, "third-person-item", 0, 0, 321L
        );
        require(changedPayloadSlot == originalSlot,
                "tint, UV, foil, material, pose and vertex revisions must update payload without changing identity");

        int secondPart = VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner, 1, 0, "third-person-item", 0, 1, 321L
        );
        require(secondPart != changedPayloadSlot,
                "independent parts of one vanilla submission must retain independent stable slots");
    }

    private static void rejectsUnboundedSameFrameFeatures() {
        VanillaCaptureSession.Owner owner = featureOwner(0x00FF_FF06L, "bounded-feature-slots");
        for (int partOrdinal = 0; partOrdinal < 4_096; partOrdinal++) {
            require(VanillaSubmitCaptureContext.stableFeatureOrdinal(
                            owner, 5, 0, "stress-custom-pipeline", 0, partOrdinal, 330L
                    ) == partOrdinal,
                    "fresh feature slots must allocate the lowest free stable ordinal");
        }
        require(expectFailure(() -> VanillaSubmitCaptureContext.stableFeatureOrdinal(
                        owner, 5, 0, "stress-custom-pipeline", 0, 4_096, 330L
                )) instanceof IllegalStateException,
                "one frame must never alias more features than the encoded 4096-slot namespace");
    }

    private static VanillaCaptureSession.Owner featureOwner(long stableId, String debugName) {
        return new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                stableId,
                DynamicRenderScene.PrimitiveKind.ENTITY,
                0x00F0_00F0,
                debugName
        );
    }

    private static VanillaCaptureSession worldSession(VanillaCaptureSession.Owner owner, long epoch) {
        return new VanillaCaptureSession(
                owner,
                new VanillaFrameCameraSnapshots().snapshot(camera()),
                epoch,
                VanillaSubmitCaptureContext.lifecycleEpochSnapshot(),
                false,
                (assetOwner, ordinal, geometry, lifecycle) -> geometry.createAsset(20_000L + ordinal, 1L),
                VanillaSubmitCaptureContext::stableModelOrdinal,
                VanillaSubmitCaptureContext::stableFeatureOrdinal
        );
    }

    private static void rejectsStaleLifecycleCacheWrites() {
        VanillaSubmitCaptureContext.resetClientCaches();
        long staleLifecycle = VanillaSubmitCaptureContext.lifecycleEpochSnapshot();
        VanillaCaptureSession.Owner owner = featureOwner(91L, "stale-lifecycle");
        VanillaSubmitCaptureContext.resetClientCaches();

        Throwable failure = expectFailure(() -> VanillaSubmitCaptureContext.stableFeatureOrdinal(
                owner,
                5,
                0,
                "stale-feature",
                0,
                0,
                1L,
                staleLifecycle
        ));
        require(failure instanceof IllegalStateException,
                "a reset-before-resolve session must not repopulate the new lifecycle's dynamic cache");
    }

    private static void rejectsStaleSessionCommitAcrossClientBoundary() {
        ArrayList<DynamicRenderScene.Beam> committedBeams = new ArrayList<>();
        CountDownLatch captureReady = new CountDownLatch(1);
        CountDownLatch lifecycleReset = new CountDownLatch(1);
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();

        try (VanillaSubmitCaptureContext.TestSinkScope ignored =
                     VanillaSubmitCaptureContext.installTestSinks(primitive -> { }, committedBeams::add)) {
            VanillaSubmitCaptureContext.frameStart();
            EntityRenderState state = new EntityRenderState();
            VanillaSubmitCaptureContext.registerEntity(state, 92L, fallback(92L));

            Thread worker = Thread.ofPlatform().name("stale-vanilla-capture-test").start(() -> {
                try (VanillaSubmitCaptureContext.CaptureSession session =
                             VanillaSubmitCaptureContext.open(state, camera())) {
                    VanillaSubmitCaptureContext.captureGizmoLine(
                            0,
                            new Vec3(0.0D, 0.0D, 0.0D),
                            new Vec3(1.0D, 0.0D, 0.0D),
                            0xFFFF_FFFF,
                            0.02F
                    );
                    captureReady.countDown();
                    await(lifecycleReset, "client lifecycle reset was not released");
                    session.commit();
                } catch (Throwable failure) {
                    workerFailure.set(failure);
                    captureReady.countDown();
                }
            });

            await(captureReady, "worker did not open and populate the stale capture session");
            VanillaSubmitCaptureContext.resetClientCaches();
            lifecycleReset.countDown();
            join(worker, "stale capture worker did not terminate");

            require(workerFailure.get() == null,
                    "retiring a stale cross-thread session must be a normal discard, failure=" + workerFailure.get());
            require(committedBeams.isEmpty(),
                    "a session opened before client reset must not publish old-world beam facts afterward");
        }
    }

    private static void await(CountDownLatch latch, String timeoutMessage) {
        try {
            require(latch.await(10L, TimeUnit.SECONDS), timeoutMessage);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while awaiting test coordination", interrupted);
        }
    }

    private static void join(Thread worker, String timeoutMessage) {
        try {
            worker.join(TimeUnit.SECONDS.toMillis(10L));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while joining test worker", interrupted);
        }
        require(!worker.isAlive(), timeoutMessage);
    }

    private static VanillaFeatureGeometryExtractor.CapturedLines singleLine() {
        return new VanillaFeatureGeometryExtractor.CapturedLines(
                DynamicMeshInstance.AffineTransform.identity(),
                List.of(new VanillaFeatureGeometryExtractor.LineSegment(
                        Vec3.ZERO,
                        new Vec3(1.0D, 0.0D, 0.0D),
                        0.01F,
                        0xFFFF_FFFF,
                        0x00F0_00F0
                ))
        );
    }

    private static net.minecraft.client.model.Model<Object> model() {
        return new net.minecraft.client.model.Model<>(
                new net.minecraft.client.model.geom.ModelPart(List.of(), java.util.Map.of()),
                ignored -> null
        ) {
            @Override
            public void setupAnim(Object state) {
            }
        };
    }

    private static VanillaMaterialPass material() {
        return new VanillaMaterialPass(
                0,
                0xFFFF_FFFF,
                false,
                false,
                RtBlendMode.OPAQUE,
                0,
                0,
                0,
                false,
                false,
                false,
                DynamicMeshInstance.FaceMaterial.NO_OVERLAY_COORDS,
                VanillaMaterialPass.UvTransform.identity()
        );
    }

    private static void requireNear(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-5F) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static CameraRenderState camera() {
        CameraRenderState camera = new CameraRenderState();
        camera.pos = new net.minecraft.world.phys.Vec3(128.5D, 70.0D, -42.25D);
        return camera;
    }

    private static DynamicRenderScene.DynamicPrimitive fallback(long entityId) {
        return new DynamicRenderScene.DynamicPrimitive(
                fallbackId(entityId),
                DynamicRenderScene.PrimitiveKind.ENTITY,
                DynamicRenderScene.PrimitiveGeometryKind.IMPOSTOR,
                entityId,
                64.0D,
                0.0D,
                0.0F,
                0.0F,
                0.0F,
                0.5F,
                1.0F,
                0.5F,
                0xFFFF_FFFF,
                0,
                0x00F0_00F0,
                true,
                "context-owner-" + entityId
        );
    }

    private static long fallbackId(long entityId) {
        return 0x0100_0000_0000_0000L | entityId;
    }

    private static RuntimeException expectFailure(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException ex) {
            return ex;
        }
        throw new AssertionError("expected failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
