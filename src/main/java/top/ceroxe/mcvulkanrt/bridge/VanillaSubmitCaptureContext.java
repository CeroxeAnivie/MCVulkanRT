package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.BlockBreakingRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialPass;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderSceneCollector;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Owns frame-local vanilla submit sessions and commits model captures atomically. */
public final class VanillaSubmitCaptureContext {
    /*
     * A normal scene submits many owner batches of similar size on the same
     * render thread. Retain that thread's primitive-id scratch table rather
     * than allocating and rehashing it once per owner close; cap retention so
     * one pathological model cannot become a permanent thread-local heap cost.
     */
    private static final int MAX_RETAINED_BATCH_VALIDATION_IDS = 65_536;
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<Object, VanillaCaptureSession.Owner> OWNERS = new IdentityHashMap<>();
    /*
     * Dynamic IDs are a renderer-owned, frame-local primitive domain. Keep them
     * unboxed: this validation runs for every vanilla submit batch and must not
     * turn duplicate detection itself into a GC source.
     */
    private static final LongOpenHashSet COMMITTED_PRIMITIVE_IDS = new LongOpenHashSet();
    private static final VanillaDynamicCaptureCache WORLD_CAPTURE_CACHE = new VanillaDynamicCaptureCache();
    private static final VanillaFrameCameraSnapshots FRAME_CAMERAS = new VanillaFrameCameraSnapshots();
    private static final ThreadLocal<ArrayDeque<VanillaCaptureSession>> ACTIVE_SESSIONS =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<BatchPrimitiveIdValidator> BATCH_PRIMITIVE_ID_VALIDATORS =
            ThreadLocal.withInitial(BatchPrimitiveIdValidator::new);
    private static Consumer<DynamicRenderScene.DynamicPrimitive> primitiveSink =
            RenderObservationHooks::dynamicPrimitive;
    private static Consumer<DynamicRenderScene.DynamicModelObservation> modelInstanceSink =
            RenderObservationHooks::dynamicModelObservation;
    private static Consumer<DynamicRenderScene.BillboardParticle> particleSink =
            RenderObservationHooks::dynamicParticle;
    private static Consumer<DynamicRenderScene.Beam> beamSink = RenderObservationHooks::dynamicBeam;
    private static boolean testSinkInstalled;
    private static long frameEpoch;
    private static long lifecycleEpoch = 1L;

    private VanillaSubmitCaptureContext() {
    }

    public static void frameStart() {
        long completedFrameEpoch;
        long nextFrameEpoch;
        synchronized (LOCK) {
            completedFrameEpoch = frameEpoch;
            frameEpoch = Math.addExact(frameEpoch, 1L);
            nextFrameEpoch = frameEpoch;
            OWNERS.clear();
            COMMITTED_PRIMITIVE_IDS.clear();
            FRAME_CAMERAS.clear();
        }
        VanillaCaptureSession.beginRetainedModelFrame(nextFrameEpoch);
        VanillaCaptureDiagnostics.frameStart(completedFrameEpoch);
        ACTIVE_SESSIONS.get().clear();
    }

    /**
     * Retires stable dynamic identities that can retain client model objects.
     * Frame-local sessions are also cleared so a teardown cannot leave a
     * thread-local capture scope referring to the prior world.
     */
    public static void resetClientCaches() {
        synchronized (LOCK) {
            lifecycleEpoch = Math.addExact(lifecycleEpoch, 1L);
            WORLD_CAPTURE_CACHE.resetWorld();
            OWNERS.clear();
            COMMITTED_PRIMITIVE_IDS.clear();
            FRAME_CAMERAS.clear();
        }
        ACTIVE_SESSIONS.get().clear();
    }

    public static void registerEntity(
            EntityRenderState state,
            long entityId,
            DynamicRenderScene.DynamicPrimitive fallback
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(fallback, "fallback");
        if (entityId < 0L || entityId > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("entityId must be an unsigned 32-bit value");
        }
        register(state, new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.ENTITY,
                entityId,
                fallback.kind(),
                fallback.packedLight(),
                fallback.debugName()
        ));
    }

    public static void registerBlockEntity(
            BlockEntityRenderState state,
            DynamicRenderScene.DynamicPrimitive fallback
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(fallback, "fallback");
        register(state, new VanillaCaptureSession.Owner(
                VanillaCaptureSession.OwnerKind.BLOCK_ENTITY,
                fallback.id(),
                fallback.kind(),
                fallback.packedLight(),
                fallback.debugName()
        ));
    }

    public static CaptureSession open(EntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    public static CaptureSession open(BlockEntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    /** Opens the renderer-owned first-person overlay namespace for hands, items, and maps. */
    public static CaptureSession openFirstPerson(CameraRenderState camera, org.joml.Matrix4fc modelViewMatrix) {
        Objects.requireNonNull(camera, "camera");
        Objects.requireNonNull(modelViewMatrix, "modelViewMatrix");
        long epoch;
        long capturedLifecycleEpoch;
        VanillaFrameCameraSnapshots.Snapshot cameraSnapshot;
        synchronized (LOCK) {
            epoch = frameEpoch;
            capturedLifecycleEpoch = lifecycleEpoch;
            cameraSnapshot = FRAME_CAMERAS.snapshot(camera);
        }
        VanillaCaptureSession session = VanillaCaptureSession.firstPerson(
                cameraSnapshot,
                epoch,
                capturedLifecycleEpoch,
                modelViewMatrix,
                VanillaSubmitCaptureContext::customGeometryAsset,
                VanillaSubmitCaptureContext::stableModelOrdinal,
                VanillaSubmitCaptureContext::stableFeatureOrdinal
        );
        ACTIVE_SESSIONS.get().push(session);
        VanillaCaptureDiagnostics.sessionOpened(session);
        return new CaptureSession(session);
    }

    public static void captureModel(
            int submitOrder,
            Model<?> model,
            Object state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int overlayCoords,
            int tintedColor,
            TextureAtlasSprite sprite,
            int outlineColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(renderType, "renderType");
        ArrayDeque<VanillaCaptureSession> stack = ACTIVE_SESSIONS.get();
        VanillaCaptureSession session = stack.peek();
        if (session == null) {
            return;
        }
        if (!session.hasOwner()) {
            return;
        }

        boolean profile = VanillaCaptureDiagnostics.enabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        Optional<VanillaMaterialPass> resolvedMaterial =
                VanillaModelMaterialResolver.resolve(renderType, sprite, tintedColor);
        VanillaCaptureDiagnostics.recordStage(
                profile,
                VanillaCaptureDiagnostics.Stage.MATERIAL_RESOLVE,
                stageStart
        );
        if (resolvedMaterial.isEmpty()) {
            return;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        PoseStack.Pose submitPose = poseStack.last().copy();
        VanillaMaterialPass material = session.applyCaptureMode(resolvedMaterial.get()
                .withOverlayCoords(overlayCoords)
                .withOutlineColor(outlineColor, renderType.isOutline()));
        VanillaModelRenderStateAdapter.DecalProjection decalProjection = resolveCrumblingProjection(
                renderType,
                crumblingOverlay
        );
        int modelOrdinal = session.claimModelOrdinal(
                submitOrder,
                model,
                state,
                submitPose.pose(),
                material,
                decalProjection
        );
        if (modelOrdinal < 0) {
            VanillaCaptureDiagnostics.recordStage(profile, VanillaCaptureDiagnostics.Stage.DEDUP, stageStart);
            return;
        }
        VanillaCaptureDiagnostics.recordStage(profile, VanillaCaptureDiagnostics.Stage.DEDUP, stageStart);
        stageStart = profile ? System.nanoTime() : 0L;
        int capturedCubes = session.captureModel(
                model,
                state,
                submitPose,
                material,
                modelOrdinal,
                lightCoords,
                decalProjection
        );
        VanillaCaptureDiagnostics.recordStage(profile, VanillaCaptureDiagnostics.Stage.CUBE_CAPTURE, stageStart);
        VanillaCaptureDiagnostics.recordStage(profile, VanillaCaptureDiagnostics.Stage.PRIMITIVE_BUILD, stageStart);
        if (profile) {
            VanillaCaptureDiagnostics.modelCaptured(capturedCubes);
        }
    }

    private static VanillaModelRenderStateAdapter.DecalProjection resolveCrumblingProjection(
            RenderType baseRenderType,
            ModelFeatureRenderer.CrumblingOverlay overlay
    ) {
        if (overlay == null || !baseRenderType.affectsCrumbling()) {
            return null;
        }
        int progress = overlay.progress();
        VanillaMaterialPass destroyMaterial = resolveCrumblingMaterial(progress);
        return VanillaModelRenderStateAdapter.DecalProjection.from(
                Objects.requireNonNull(overlay.cameraPose(), "crumblingOverlay.cameraPose"),
                destroyMaterial.textureId()
        );
    }

    public static void captureBlockDecals(List<BlockBreakingRenderState> breakingStates) {
        Objects.requireNonNull(breakingStates, "breakingStates");
        if (!RenderObservationHooks.capturesDynamicWorldFacts()) {
            return;
        }
        for (BlockBreakingRenderState breaking : breakingStates) {
            Objects.requireNonNull(breaking, "breakingState");
            if (breaking.blockState().getRenderShape() != RenderShape.MODEL) {
                continue;
            }
            int progress = breaking.progress();
            VanillaMaterialPass destroyMaterial = resolveCrumblingMaterial(progress);
            Vec3 offset = breaking.blockState().getOffset(breaking.blockPos());
            RenderObservationHooks.dynamicBlockDecal(new DynamicRenderScene.BlockDecal(
                    breaking.blockPos().getX(),
                    breaking.blockPos().getY(),
                    breaking.blockPos().getZ(),
                    (float) offset.x,
                    (float) offset.y,
                    (float) offset.z,
                    destroyMaterial.textureId(),
                    progress
            ));
        }
    }

    private static VanillaMaterialPass resolveCrumblingMaterial(int progress) {
        if (progress < 0 || progress >= ModelBakery.DESTROY_TYPES.size()) {
            throw new IllegalArgumentException("crumbling progress outside vanilla destroy-stage range: " + progress);
        }
        VanillaMaterialPass destroyMaterial = VanillaModelMaterialResolver.resolve(
                ModelBakery.DESTROY_TYPES.get(progress),
                null,
                -1
        ).orElseThrow(() -> new IllegalStateException("vanilla crumbling material did not resolve"));
        if (destroyMaterial.blendMode() != top.ceroxe.mcvulkanrt.renderer.rt.material.RtBlendMode.MULTIPLY) {
            throw new IllegalStateException("vanilla crumbling pass must retain multiply blending");
        }
        return destroyMaterial;
    }

    /** Adds a raw vanilla item-quad submission to the current owner's stable RT model lane. */
    public static void captureSubmittedItem(
            int submitOrder,
            ItemSubmissionKind submissionKind,
            PoseStack poseStack,
            ItemDisplayContext displayContext,
            int lightCoords,
            int[] tintLayers,
            List<BakedQuad> quads,
            ItemStackRenderState.FoilType foilType
    ) {
        VanillaCaptureSession session = ACTIVE_SESSIONS.get().peek();
        if (session == null || !session.hasOwner()) {
            return;
        }
        VanillaItemRenderStateAdapter.SubmittedQuadCapture capture =
                VanillaItemRenderStateAdapter.captureSubmittedQuads(
                        displayContext,
                        poseStack,
                        tintLayers,
                        quads,
                        foilType
                );
        if (capture == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.ITEM,
                new ItemFeatureClassifier(submissionKind, displayContext)
        );
        session.captureSubmittedItem(submission, capture, lightCoords);
    }

    /** Captures the final vanilla moving-block tessellation without routing it through item semantics. */
    public static void captureMovingBlock(
            int submitOrder,
            PoseStack poseStack,
            MovingBlockRenderState movingBlockRenderState,
            int outlineColor
    ) {
        VanillaCaptureSession session = ACTIVE_SESSIONS.get().peek();
        if (session == null || !session.hasOwner()) {
            return;
        }
        VanillaMovingBlockRenderStateAdapter.Capture capture =
                VanillaMovingBlockRenderStateAdapter.capture(poseStack, movingBlockRenderState, outlineColor);
        if (capture == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.MOVING_BLOCK,
                FixedFeatureClassifier.MOVING_BLOCK
        );
        session.captureMovingBlock(submission, capture);
    }

    public static void captureFlame(
            int submitOrder,
            PoseStack poseStack,
            EntityRenderState state,
            float rotationX,
            float rotationY,
            float rotationZ,
            float rotationW
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.FLAME,
                FixedFeatureClassifier.FLAME
        );
        VanillaFeatureGeometryExtractor.captureFlame(
                poseStack,
                state,
                rotationX,
                rotationY,
                rotationZ,
                rotationW,
                (mesh, packedLight) -> session.captureCustomGeometry(submission, mesh, packedLight)
        );
    }

    public static void captureShadow(
            int submitOrder,
            PoseStack poseStack,
            float radius,
            List<EntityRenderState.ShadowPiece> pieces
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.SHADOW,
                FixedFeatureClassifier.SHADOW
        );
        VanillaFeatureGeometryExtractor.captureShadow(
                poseStack,
                radius,
                pieces,
                (mesh, packedLight) -> session.captureCustomGeometry(submission, mesh, packedLight)
        );
    }

    public static void captureLeash(
            int submitOrder,
            PoseStack poseStack,
            EntityRenderState.LeashState leashState
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.LEASH,
                    FixedFeatureClassifier.LEASH
            );
            session.captureLines(submission, VanillaFeatureGeometryExtractor.captureLeash(poseStack, leashState));
        }
    }

    public static void captureGizmoLine(
            int submitOrder,
            Vec3 start,
            Vec3 end,
            int rgba8,
            float width
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.GIZMO,
                    FixedFeatureClassifier.GIZMO_LINE
            );
            session.captureGizmoLine(submission, 0, start, end, rgba8, width);
        }
    }

    public static void captureGizmoPoint(int submitOrder, Vec3 position, int rgba8, float size) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.GIZMO,
                    FixedFeatureClassifier.GIZMO_POINT
            );
            session.captureGizmoPoint(submission, 0, position, rgba8, size);
        }
    }

    public static void captureGizmoQuad(int submitOrder, Vec3 a, Vec3 b, Vec3 c, Vec3 d, int rgba8) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.GIZMO,
                    FixedFeatureClassifier.GIZMO_QUAD
            );
            session.captureCustomGeometry(
                    submission,
                    VanillaFeatureGeometryExtractor.captureGizmoQuad(a, b, c, d, rgba8)
            );
        }
    }

    public static void captureGizmoFan(int submitOrder, Vec3[] points, int rgba8) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.GIZMO,
                    FixedFeatureClassifier.GIZMO_FAN
            );
            session.captureCustomGeometry(submission, VanillaFeatureGeometryExtractor.captureGizmoFan(points, rgba8));
        }
    }

    public static void captureShapeOutline(
            int submitOrder,
            boolean afterTerrain,
            PoseStack poseStack,
            VoxelShape shape,
            int rgba8,
            float width
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session != null) {
            VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                    submitOrder,
                    VanillaCaptureSession.FeatureKind.SHAPE_OUTLINE,
                    afterTerrain ? FixedFeatureClassifier.OUTLINE_AFTER_TERRAIN
                            : FixedFeatureClassifier.OUTLINE_BEFORE_TERRAIN
            );
            session.captureShapeOutline(submission, poseStack, shape, rgba8, width);
        }
    }

    public static void captureCustomGeometry(
            int submitOrder,
            PoseStack poseStack,
            RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer renderer
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.CUSTOM_GEOMETRY,
                renderType.pipeline()
        );
        session.captureGeometry(
                submission,
                VanillaFeatureGeometryExtractor.captureCustomGeometry(poseStack, renderType, renderer)
        );
    }

    public static void captureText(
            int submitOrder,
            TextSubmissionKind submissionKind,
            PoseStack poseStack,
            FormattedCharSequence text,
            float x,
            float y,
            boolean dropShadow,
            Font.DisplayMode displayMode,
            int lightCoords,
            int color,
            int backgroundColor,
            int outlineColor
    ) {
        VanillaCaptureSession session = activeFeatureSession();
        if (session == null) {
            return;
        }
        VanillaCaptureSession.FeatureSubmission submission = session.beginFeature(
                submitOrder,
                VanillaCaptureSession.FeatureKind.TEXT,
                submissionKind
        );
        VanillaFeatureGeometryExtractor.captureText(
                poseStack,
                text,
                x,
                y,
                dropShadow,
                displayMode,
                lightCoords,
                color,
                backgroundColor,
                outlineColor,
                (mesh, packedLight) -> session.captureCustomGeometry(submission, mesh, packedLight)
        );
    }

    private static VanillaCaptureSession activeFeatureSession() {
        VanillaCaptureSession session = ACTIVE_SESSIONS.get().peek();
        return session == null || !session.hasOwner() ? null : session;
    }

    static int registeredOwnerCount() {
        synchronized (LOCK) {
            return OWNERS.size();
        }
    }

    static TestSinkScope installTestSink(Consumer<DynamicRenderScene.DynamicPrimitive> sink) {
        return installTestSinks(sink, RenderObservationHooks::dynamicBeam);
    }

    static TestSinkScope installTestSinks(
            Consumer<DynamicRenderScene.DynamicPrimitive> sink,
            Consumer<DynamicRenderScene.Beam> capturedBeamSink
    ) {
        Objects.requireNonNull(sink, "sink");
        Objects.requireNonNull(capturedBeamSink, "capturedBeamSink");
        synchronized (LOCK) {
            if (testSinkInstalled) {
                throw new IllegalStateException("vanilla submit test sink is already installed");
            }
            testSinkInstalled = true;
            primitiveSink = sink;
            beamSink = capturedBeamSink;
            return new TestSinkScope();
        }
    }

    private static void register(Object state, VanillaCaptureSession.Owner owner) {
        long epoch;
        synchronized (LOCK) {
            VanillaCaptureSession.Owner previous = OWNERS.put(state, owner);
            if (previous != null) {
                OWNERS.put(state, previous);
                throw new IllegalStateException("render state registered more than once in one frame");
            }
            epoch = frameEpoch;
        }
        VanillaCaptureDiagnostics.ownerRegistered(owner, epoch);
    }

    private static CaptureSession openOwner(Object state, CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        Objects.requireNonNull(camera.pos, "camera.pos");
        VanillaCaptureSession.Owner owner;
        long epoch;
        long capturedLifecycleEpoch;
        VanillaFrameCameraSnapshots.Snapshot cameraSnapshot;
        synchronized (LOCK) {
            owner = OWNERS.remove(state);
            epoch = frameEpoch;
            capturedLifecycleEpoch = lifecycleEpoch;
            cameraSnapshot = FRAME_CAMERAS.snapshot(camera);
        }
        if (owner != null) {
            VanillaCaptureDiagnostics.ownerOpened(owner, epoch);
        }
        boolean legacyTestSink;
        synchronized (LOCK) {
            legacyTestSink = testSinkInstalled;
        }
        VanillaCaptureSession session = new VanillaCaptureSession(
                owner,
                cameraSnapshot,
                epoch,
                capturedLifecycleEpoch,
                legacyTestSink,
                VanillaSubmitCaptureContext::customGeometryAsset,
                VanillaSubmitCaptureContext::stableModelOrdinal,
                VanillaSubmitCaptureContext::stableFeatureOrdinal
        );
        ACTIVE_SESSIONS.get().push(session);
        VanillaCaptureDiagnostics.sessionOpened(session);
        return new CaptureSession(session);
    }

    private static void close(VanillaCaptureSession session, boolean commit) {
        boolean profile = VanillaCaptureDiagnostics.enabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        ArrayDeque<VanillaCaptureSession> stack = ACTIVE_SESSIONS.get();
        if (stack.peek() != session) {
            throw new IllegalStateException("vanilla submit capture sessions closed out of order");
        }
        stack.pop();
        if (!commit) {
            session.discardModelObservations();
            VanillaCaptureDiagnostics.sessionAborted(session);
            return;
        }
        if (!session.hasOwner()) {
            return;
        }
        synchronized (LOCK) {
            if (session.lifecycleEpoch() != lifecycleEpoch) {
                session.discardModelObservations();
                VanillaCaptureDiagnostics.sessionAborted(session);
                return;
            }
            if (session.frameEpoch() != frameEpoch) {
                throw new IllegalStateException("vanilla submit capture crossed a frame boundary");
            }
        }
        VanillaCaptureSession.CommitBatch batch = session.snapshot();
        List<DynamicRenderScene.DynamicPrimitive> committed = batch.primitives();
        List<DynamicRenderScene.DynamicModelObservation> committedModelObservations = batch.modelObservations();
        if (profile) {
            VanillaCaptureDiagnostics.ownerCommitted(
                    session.frameEpoch(),
                    session.owner(),
                    committed,
                    committedModelObservations
            );
        }
        VanillaCaptureDiagnostics.recordStage(
                profile,
                VanillaCaptureDiagnostics.Stage.SESSION_CLOSE,
                stageStart
        );
        stageStart = profile ? System.nanoTime() : 0L;
        synchronized (LOCK) {
            BatchPrimitiveIdValidator batchIds = BATCH_PRIMITIVE_ID_VALIDATORS.get();
            batchIds.begin();
            for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
                if (!batchIds.add(primitive.id()) || COMMITTED_PRIMITIVE_IDS.contains(primitive.id())) {
                    throw new IllegalStateException("duplicate dynamic primitive id in vanilla submit frame: "
                            + primitive.id());
                }
            }
            for (DynamicRenderScene.DynamicModelObservation observation : committedModelObservations) {
                if (!batchIds.add(observation.id()) || COMMITTED_PRIMITIVE_IDS.contains(observation.id())) {
                    throw new IllegalStateException("duplicate dynamic model instance id in vanilla submit frame: "
                            + observation.id());
                }
            }
            COMMITTED_PRIMITIVE_IDS.addAll(batchIds.ids());
            batchIds.finish();
        }
        VanillaCaptureDiagnostics.recordStage(
                profile,
                VanillaCaptureDiagnostics.Stage.ID_VALIDATION,
                stageStart
        );
        Consumer<DynamicRenderScene.DynamicPrimitive> sink;
        Consumer<DynamicRenderScene.DynamicModelObservation> modelSink;
        Consumer<DynamicRenderScene.BillboardParticle> particleConsumer;
        Consumer<DynamicRenderScene.Beam> beamConsumer;
        synchronized (LOCK) {
            sink = primitiveSink;
            modelSink = modelInstanceSink;
            particleConsumer = particleSink;
            beamConsumer = beamSink;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
            sink.accept(primitive);
        }
        for (DynamicRenderScene.DynamicModelObservation observation : committedModelObservations) {
            modelSink.accept(observation);
        }
        for (DynamicRenderScene.BillboardParticle particle : batch.particles()) {
            particleConsumer.accept(particle);
        }
        for (DynamicRenderScene.Beam beam : batch.beams()) {
            beamConsumer.accept(beam);
        }
        VanillaCaptureDiagnostics.recordStage(profile, VanillaCaptureDiagnostics.Stage.SINK, stageStart);
        VanillaCaptureDiagnostics.commitCompleted(
                session.owner(),
                committed,
                committedModelObservations,
                profile
        );
        VanillaCaptureDiagnostics.firstPersonCommitted(session, batch);
        for (DynamicRenderScene.DynamicModelObservation observation : committedModelObservations) {
            DynamicRenderSceneCollector.commitCapturedModelObservation(observation);
        }
    }

    static boolean smokeWindowElapsed(long windowStartNanos, long nowNanos) {
        return VanillaCaptureDiagnostics.windowElapsed(windowStartNanos, nowNanos);
    }

    /** Thread-confined transient validation state; it is accessed only while LOCK is held. */
    private static final class BatchPrimitiveIdValidator {
        private LongOpenHashSet ids = new LongOpenHashSet();

        private void begin() {
            ids.clear();
        }

        private boolean add(long id) {
            return ids.add(id);
        }

        private LongOpenHashSet ids() {
            return ids;
        }

        private void finish() {
            if (ids.size() > MAX_RETAINED_BATCH_VALIDATION_IDS) {
                ids = new LongOpenHashSet();
            }
        }
    }

    static final class TestSinkScope implements AutoCloseable {
        private boolean closed;

        @Override
        public void close() {
            synchronized (LOCK) {
                if (closed) {
                    throw new IllegalStateException("vanilla submit test sink scope is already closed");
                }
                closed = true;
                primitiveSink = RenderObservationHooks::dynamicPrimitive;
                beamSink = RenderObservationHooks::dynamicBeam;
                testSinkInstalled = false;
            }
        }
    }

    public static final class CaptureSession implements AutoCloseable {
        private final VanillaCaptureSession session;
        private boolean commit;
        private boolean closed;

        private CaptureSession(VanillaCaptureSession session) {
            this.session = Objects.requireNonNull(session, "session");
        }

        public void commit() {
            if (closed) {
                throw new IllegalStateException("vanilla submit capture session is already closed");
            }
            commit = true;
        }

        @Override
        public void close() {
            if (closed) {
                throw new IllegalStateException("vanilla submit capture session is already closed");
            }
            closed = true;
            VanillaSubmitCaptureContext.close(session, commit);
        }
    }

    static DynamicMeshAsset customGeometryAsset(
            VanillaCaptureSession.OwnerKind ownerKind,
            long ownerStableId,
            int ordinal,
            float[] positions,
            int[] indices,
            List<DynamicMeshAsset.Face> faces
    ) {
        synchronized (LOCK) {
            return WORLD_CAPTURE_CACHE.customGeometryAsset(
                    ownerKind, ownerStableId, ordinal, positions, indices, faces
            );
        }
    }

    private static DynamicMeshAsset customGeometryAsset(
            VanillaCaptureSession.Owner owner,
            int ordinal,
            VanillaFeatureGeometryExtractor.GeometryKey geometry,
            long capturedLifecycleEpoch
    ) {
        synchronized (LOCK) {
            requireCurrentLifecycle(capturedLifecycleEpoch);
            return WORLD_CAPTURE_CACHE.customGeometryAsset(owner, ordinal, geometry);
        }
    }

    static int stableModelOrdinal(
            VanillaCaptureSession.Owner owner,
            int submitOrder,
            Model<?> model,
            VanillaMaterialPass material,
            int occurrence,
            long epoch
    ) {
        long currentLifecycle;
        synchronized (LOCK) {
            currentLifecycle = lifecycleEpoch;
        }
        return stableModelOrdinal(owner, submitOrder, model, material, occurrence, epoch, currentLifecycle);
    }

    static int stableModelOrdinal(
            VanillaCaptureSession.Owner owner,
            int submitOrder,
            Model<?> model,
            VanillaMaterialPass material,
            int occurrence,
            long epoch,
            long capturedLifecycleEpoch
    ) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(material, "material");
        if (occurrence < 0) {
            throw new IllegalArgumentException("model pass occurrence must not be negative");
        }
        synchronized (LOCK) {
            requireCurrentLifecycle(capturedLifecycleEpoch);
            return WORLD_CAPTURE_CACHE.stableModelOrdinal(owner, submitOrder, model, material, occurrence, epoch);
        }
    }

    static int stableFeatureOrdinal(
            VanillaCaptureSession.Owner owner,
            int featureKind,
            int submitOrder,
            Object classifier,
            int occurrence,
            int partOrdinal,
            long epoch
    ) {
        long currentLifecycle;
        synchronized (LOCK) {
            currentLifecycle = lifecycleEpoch;
        }
        return stableFeatureOrdinal(
                owner, featureKind, submitOrder, classifier, occurrence, partOrdinal, epoch, currentLifecycle
        );
    }

    static int stableFeatureOrdinal(
            VanillaCaptureSession.Owner owner,
            int featureKind,
            int submitOrder,
            Object classifier,
            int occurrence,
            int partOrdinal,
            long epoch,
            long capturedLifecycleEpoch
    ) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(classifier, "classifier");
        synchronized (LOCK) {
            requireCurrentLifecycle(capturedLifecycleEpoch);
            return WORLD_CAPTURE_CACHE.stableFeatureOrdinal(
                    owner,
                    featureKind,
                    submitOrder,
                    classifier,
                    occurrence,
                    partOrdinal,
                    epoch
            );
        }
    }

    private static void requireCurrentLifecycle(long capturedLifecycleEpoch) {
        if (capturedLifecycleEpoch != lifecycleEpoch) {
            throw new IllegalStateException("vanilla submit capture crossed a client lifecycle boundary");
        }
    }

    static long lifecycleEpochSnapshot() {
        synchronized (LOCK) {
            return lifecycleEpoch;
        }
    }

    static int cachedCustomGeometryAssetCount() {
        synchronized (LOCK) {
            return WORLD_CAPTURE_CACHE.customAssetCount();
        }
    }

    enum ItemSubmissionKind {
        ITEM,
        BLOCK_MODEL
    }

    enum TextSubmissionKind {
        TEXT,
        NAME_TAG_NORMAL,
        NAME_TAG_EMISSIVE,
        NAME_TAG_SEE_THROUGH,
        GIZMO_TEXT
    }

    private enum FixedFeatureClassifier {
        FLAME,
        SHADOW,
        LEASH,
        GIZMO_LINE,
        GIZMO_POINT,
        GIZMO_QUAD,
        GIZMO_FAN,
        OUTLINE_BEFORE_TERRAIN,
        OUTLINE_AFTER_TERRAIN,
        MOVING_BLOCK
    }

    private record ItemFeatureClassifier(ItemSubmissionKind kind, ItemDisplayContext displayContext) {
        private ItemFeatureClassifier {
            kind = Objects.requireNonNull(kind, "kind");
            displayContext = Objects.requireNonNull(displayContext, "displayContext");
        }
    }

    /** Binds one vanilla submitModel call to its stable owner/model namespace. */
}
