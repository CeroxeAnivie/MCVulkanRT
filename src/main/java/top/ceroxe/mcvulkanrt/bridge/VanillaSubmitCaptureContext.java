package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshAsset;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Owns frame-local vanilla submit sessions and commits model captures atomically. */
public final class VanillaSubmitCaptureContext {
    private static final long ENTITY_MODEL_NAMESPACE = 0x0400_0000_0000_0000L;
    private static final long BLOCK_ENTITY_MODEL_NAMESPACE = 0x0500_0000_0000_0000L;
    private static final int MAX_MODELS_PER_OWNER = 256;
    private static final int MAX_CUBES_PER_MODEL = 65_536;
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<Object, Owner> OWNERS = new IdentityHashMap<>();
    private static final Set<Long> COMMITTED_PRIMITIVE_IDS = new HashSet<>();
    private static final ThreadLocal<ArrayDeque<Session>> ACTIVE_SESSIONS =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final AtomicLong COMMITTED_MODEL_BATCHES = new AtomicLong();
    private static final AtomicLong COMMITTED_MODEL_PRIMITIVES = new AtomicLong();
    private static Consumer<DynamicRenderScene.DynamicPrimitive> primitiveSink =
            RenderObservationHooks::dynamicPrimitive;
    private static Consumer<DynamicRenderScene.DynamicModelInstance> modelInstanceSink =
            RenderObservationHooks::dynamicModelInstance;
    private static boolean testSinkInstalled;
    private static long frameEpoch;
    private static long smokeCaptureWindowStartNanos;
    private static long smokeOwnerWindowStartNanos;
    private static long smokeCaptureCalls;
    private static long smokeCapturedCubes;
    private static long smokeCommittedOwners;
    private static long smokeCommittedPrimitives;
    private static final long[] smokeStageNanos = new long[SmokeStage.values().length];
    /*
     * Vanilla gives us a view-local submission list, while the RT TLAS needs
     * persistent primitive identities. Keep the causality ledger completely
     * out of the normal path: it exists to prove whether a topology change was
     * caused by vanilla extraction/culling, model-part visibility, or our ID
     * encoding before any lifetime policy is changed.
     */
    private static final Map<OwnerIdentity, OwnerTopology> smokeCurrentOwners = new LinkedHashMap<>();
    private static Map<OwnerIdentity, OwnerTopology> smokePreviousOwners = Map.of();
    private static long smokeRegisteredOwners;
    private static long smokeOpenedOwners;
    private static long smokeCommittedModelOwners;
    private static long smokeCommittedFallbackOwners;
    private static long smokeOwnerAdded;
    private static long smokeOwnerRemoved;
    private static long smokeOwnerTopologyChanged;
    private static long smokeOwnerTransformChanged;
    private static long smokeOwnerTransformChangedPrimitives;
    private static long smokeOwnerModeChanged;
    private static long smokeOwnerDuplicateCommit;
    private static final ArrayList<String> smokeTopologySamples = new ArrayList<>(8);

    private VanillaSubmitCaptureContext() {
    }

    public static void frameStart() {
        finalizeSmokeFrame();
        synchronized (LOCK) {
            frameEpoch = Math.addExact(frameEpoch, 1L);
            OWNERS.clear();
            COMMITTED_PRIMITIVE_IDS.clear();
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
        register(state, new Owner(OwnerKind.ENTITY, entityId, fallback));
    }

    public static void registerBlockEntity(
            BlockEntityRenderState state,
            DynamicRenderScene.DynamicPrimitive fallback
    ) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(fallback, "fallback");
        register(state, new Owner(OwnerKind.BLOCK_ENTITY, fallback.id(), fallback));
    }

    public static CaptureSession open(EntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    public static CaptureSession open(BlockEntityRenderState state, CameraRenderState camera) {
        return openOwner(Objects.requireNonNull(state, "state"), camera);
    }

    /**
     * Opens an observation-only boundary around Minecraft's first-person hand pass.
     *
     * <p>The hand pass is not yet renderer-owned, so treating its submit nodes as
     * RT geometry would silently mix a view-space overlay into world TLAS data.
     * Keep this session diagnostic-only until the full hand composition path has
     * an explicit renderer-owned coordinate contract. It samples only a bounded
     * transform fingerprint and never resolves a material, captures a cube, or
     * submits a primitive.</p>
     */
    public static CaptureSession openFirstPersonHandDiagnostic(CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        long epoch;
        synchronized (LOCK) {
            epoch = frameEpoch;
        }
        Session session = Session.handDiagnostic(camera, epoch);
        ACTIVE_SESSIONS.get().push(session);
        return new CaptureSession(session);
    }

    public static void captureModel(
            Model<?> model,
            Object state,
            PoseStack poseStack,
            RenderType renderType,
            int lightCoords,
            int tintedColor,
            TextureAtlasSprite sprite
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(poseStack, "poseStack");
        Objects.requireNonNull(renderType, "renderType");
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        Session session = stack.peek();
        if (session == null) {
            return;
        }
        if (session.handDiagnostic != null) {
            session.handDiagnostic.observe(model, state, poseStack.last().pose());
            return;
        }
        if (session.owner == null) {
            return;
        }

        boolean profile = RtTakeoverTimeline.edgeLoggingEnabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        Optional<VanillaModelRenderStateAdapter.MaterialPass> resolvedMaterial =
                VanillaModelMaterialResolver.resolve(renderType, sprite, tintedColor);
        recordSmokeStage(profile, SmokeStage.MATERIAL_RESOLVE, stageStart);
        if (resolvedMaterial.isEmpty()) {
            return;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        PoseStack.Pose submitPose = poseStack.last().copy();
        if (!session.markSubmission(model, state, submitPose.pose())) {
            recordSmokeStage(profile, SmokeStage.DEDUP, stageStart);
            return;
        }
        recordSmokeStage(profile, SmokeStage.DEDUP, stageStart);
        int modelOrdinal = session.submissionCount() - 1;
        if (modelOrdinal >= MAX_MODELS_PER_OWNER) {
            throw new IllegalStateException("vanilla model submissions exceeded per-owner identity capacity");
        }

        VanillaModelRenderStateAdapter.MaterialPass material = resolvedMaterial.get();
        stageStart = profile ? System.nanoTime() : 0L;
        int capturedCubes = session.captureModelIntoPendingPrimitives(
                model,
                state,
                submitPose,
                material,
                modelOrdinal,
                lightCoords
        );
        recordSmokeStage(profile, SmokeStage.CUBE_CAPTURE, stageStart);
        if (capturedCubes > MAX_CUBES_PER_MODEL) {
            throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
        }
        recordSmokeStage(profile, SmokeStage.PRIMITIVE_BUILD, stageStart);
        if (profile) {
            smokeCaptureCalls++;
            smokeCapturedCubes += capturedCubes;
        }
    }

    static int registeredOwnerCount() {
        synchronized (LOCK) {
            return OWNERS.size();
        }
    }

    static TestSinkScope installTestSink(Consumer<DynamicRenderScene.DynamicPrimitive> sink) {
        Objects.requireNonNull(sink, "sink");
        synchronized (LOCK) {
            if (testSinkInstalled) {
                throw new IllegalStateException("vanilla submit test sink is already installed");
            }
            testSinkInstalled = true;
            primitiveSink = sink;
            return new TestSinkScope();
        }
    }

    private static void register(Object state, Owner owner) {
        synchronized (LOCK) {
            Owner previous = OWNERS.put(state, owner);
            if (previous != null) {
                OWNERS.put(state, previous);
                throw new IllegalStateException("render state registered more than once in one frame");
            }
            if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                smokeRegisteredOwners++;
            }
        }
    }

    private static CaptureSession openOwner(Object state, CameraRenderState camera) {
        Objects.requireNonNull(camera, "camera");
        Vec3 cameraPosition = Objects.requireNonNull(camera.pos, "camera.pos");
        Owner owner;
        long epoch;
        synchronized (LOCK) {
            owner = OWNERS.remove(state);
            epoch = frameEpoch;
        }
        if (owner != null && RtTakeoverTimeline.edgeLoggingEnabled()) {
            smokeOpenedOwners++;
        }
        boolean legacyTestSink;
        synchronized (LOCK) {
            legacyTestSink = testSinkInstalled;
        }
        Session session = new Session(owner, camera, epoch, legacyTestSink);
        ACTIVE_SESSIONS.get().push(session);
        return new CaptureSession(session);
    }

    private static void close(Session session, boolean commit) {
        boolean profile = RtTakeoverTimeline.edgeLoggingEnabled();
        long stageStart = profile ? System.nanoTime() : 0L;
        ArrayDeque<Session> stack = ACTIVE_SESSIONS.get();
        if (stack.peek() != session) {
            throw new IllegalStateException("vanilla submit capture sessions closed out of order");
        }
        stack.pop();
        if (!commit) {
            return;
        }
        if (session.handDiagnostic != null) {
            session.handDiagnostic.commit();
            return;
        }
        if (session.owner == null) {
            return;
        }
        synchronized (LOCK) {
            if (session.frameEpoch != frameEpoch) {
                throw new IllegalStateException("vanilla submit capture crossed a frame boundary");
            }
        }
        List<DynamicRenderScene.DynamicPrimitive> committed = session.pendingPrimitives.isEmpty()
                && session.pendingModelInstances.isEmpty()
                ? List.of(session.owner.fallback())
                : List.copyOf(session.pendingPrimitives);
        List<DynamicRenderScene.DynamicModelInstance> committedModelInstances =
                List.copyOf(session.pendingModelInstances);
        if (profile) {
            recordSmokeOwnerCommit(session.owner, committed, committedModelInstances);
        }
        recordSmokeStage(profile, SmokeStage.SESSION_CLOSE, stageStart);
        stageStart = profile ? System.nanoTime() : 0L;
        synchronized (LOCK) {
            HashSet<Long> batchIds = new HashSet<>(committed.size());
            for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
                if (!batchIds.add(primitive.id()) || COMMITTED_PRIMITIVE_IDS.contains(primitive.id())) {
                    throw new IllegalStateException("duplicate dynamic primitive id in vanilla submit frame: "
                            + primitive.id());
                }
            }
            for (DynamicRenderScene.DynamicModelInstance instance : committedModelInstances) {
                if (!batchIds.add(instance.id()) || COMMITTED_PRIMITIVE_IDS.contains(instance.id())) {
                    throw new IllegalStateException("duplicate dynamic model instance id in vanilla submit frame: "
                            + instance.id());
                }
            }
            COMMITTED_PRIMITIVE_IDS.addAll(batchIds);
        }
        recordSmokeStage(profile, SmokeStage.ID_VALIDATION, stageStart);
        Consumer<DynamicRenderScene.DynamicPrimitive> sink;
        Consumer<DynamicRenderScene.DynamicModelInstance> modelSink;
        synchronized (LOCK) {
            sink = primitiveSink;
            modelSink = modelInstanceSink;
        }
        stageStart = profile ? System.nanoTime() : 0L;
        for (DynamicRenderScene.DynamicPrimitive primitive : committed) {
            sink.accept(primitive);
        }
        for (DynamicRenderScene.DynamicModelInstance instance : committedModelInstances) {
            modelSink.accept(instance);
        }
        recordSmokeStage(profile, SmokeStage.SINK, stageStart);
        if (profile) {
            smokeCommittedOwners++;
            smokeCommittedPrimitives += committed.size() + committedModelInstances.size();
            maybeLogSmokeWindow();
        }
        if (!session.pendingModelInstances.isEmpty()) {
            long batches = COMMITTED_MODEL_BATCHES.incrementAndGet();
            long primitives = COMMITTED_MODEL_PRIMITIVES.addAndGet(session.pendingModelInstances.size());
            /*
             * The per-second smoke aggregate above is the complete evidence
             * stream.  Re-formatting a model batch every 256 owners made the
             * render thread contend on Log4j while camera motion submitted
             * thousands of owners per second.  Keep the initial marker for
             * launch audit compatibility, then sample rarely outside smoke.
             */
            if (batches <= 4L || batches % modelCaptureLogInterval() == 0L) {
                long assets = session.pendingModelInstances.stream()
                        .map(DynamicRenderScene.DynamicModelInstance::asset)
                        .map(asset -> asset.id())
                        .distinct()
                        .count();
                MCVulkanRT.LOGGER.info(
                        "vanilla model RT capture committed: batches={}, batchPrimitives={}, totalPrimitives={}, assets={}, ownerKind={}",
                        batches,
                        session.pendingModelInstances.size(),
                        primitives,
                        assets,
                        session.owner.kind()
                );
            }
        }
    }

    private static long modelCaptureLogInterval() {
        return MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled()
                || RtTakeoverTimeline.edgeLoggingEnabled()
                ? 16_384L
                : 256L;
    }

    private static void recordSmokeStage(boolean profile, SmokeStage stage, long startNanos) {
        if (profile) {
            smokeStageNanos[stage.ordinal()] += System.nanoTime() - startNanos;
        }
    }

    private static void maybeLogSmokeWindow() {
        long now = System.nanoTime();
        if (smokeCaptureWindowStartNanos == 0L) {
            smokeCaptureWindowStartNanos = now;
            return;
        }
        if (!smokeWindowElapsed(smokeCaptureWindowStartNanos, now)) {
            return;
        }
        StringBuilder stages = new StringBuilder(160);
        for (SmokeStage stage : SmokeStage.values()) {
            if (!stages.isEmpty()) {
                stages.append(',');
            }
            stages.append(stage.name().toLowerCase(java.util.Locale.ROOT))
                    .append('=')
                    .append(smokeStageNanos[stage.ordinal()] / 1_000L);
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaModelCapture",
                "windowMs=" + (now - smokeCaptureWindowStartNanos) / 1_000_000L
                        + ", captureCalls=" + smokeCaptureCalls
                        + ", capturedCubes=" + smokeCapturedCubes
                        + ", committedOwners=" + smokeCommittedOwners
                        + ", committedPrimitives=" + smokeCommittedPrimitives
                        + ", micros={" + stages + "}"
        );
        smokeCaptureWindowStartNanos = now;
        smokeCaptureCalls = 0L;
        smokeCapturedCubes = 0L;
        smokeCommittedOwners = 0L;
        smokeCommittedPrimitives = 0L;
        java.util.Arrays.fill(smokeStageNanos, 0L);
    }

    private static void finalizeSmokeFrame() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : smokeCurrentOwners.entrySet()) {
            OwnerTopology previous = smokePreviousOwners.get(entry.getKey());
            if (previous == null) {
                smokeOwnerAdded++;
                rememberSmokeTopologySample("added", entry.getKey(), entry.getValue());
            } else if (!previous.sameTopology(entry.getValue())) {
                smokeOwnerTopologyChanged++;
                if (previous.modelGeometry() != entry.getValue().modelGeometry()) {
                    smokeOwnerModeChanged++;
                }
                rememberSmokeTopologySample("changed", entry.getKey(), entry.getValue());
            }
            if (previous != null && previous.transformFingerprint() != entry.getValue().transformFingerprint()) {
                smokeOwnerTransformChanged++;
                smokeOwnerTransformChangedPrimitives += entry.getValue().primitiveCount();
                rememberSmokeTopologySample("transform", entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : smokePreviousOwners.entrySet()) {
            if (!smokeCurrentOwners.containsKey(entry.getKey())) {
                smokeOwnerRemoved++;
                rememberSmokeTopologySample("removed", entry.getKey(), entry.getValue());
            }
        }
        smokePreviousOwners = Map.copyOf(smokeCurrentOwners);
        smokeCurrentOwners.clear();
        maybeLogSmokeOwnerLedger();
    }

    private static void recordSmokeOwnerCommit(
            Owner owner,
            List<DynamicRenderScene.DynamicPrimitive> primitives,
            List<DynamicRenderScene.DynamicModelInstance> modelInstances
    ) {
        OwnerIdentity identity = new OwnerIdentity(owner.kind(), owner.stableId());
        long topologyFingerprint = 0x9E37_79B9_7F4A_7C15L;
        long transformFingerprint = 0xD1B5_4A32_D192_ED03L;
        boolean modelGeometry = false;
        for (DynamicRenderScene.DynamicPrimitive primitive : primitives) {
            modelGeometry |= primitive.meshInstance() != null;
            topologyFingerprint = mix64(topologyFingerprint ^ primitive.id());
            if (primitive.meshInstance() != null) {
                topologyFingerprint = mix64(topologyFingerprint ^ primitive.meshInstance().asset().id());
                DynamicMeshInstance.AffineTransform transform = primitive.meshInstance().transform();
                for (int matrixIndex = 0; matrixIndex < 12; matrixIndex++) {
                    transformFingerprint = mix64(transformFingerprint
                            ^ Float.floatToRawIntBits(transform.value(matrixIndex)));
                }
            }
        }
        for (DynamicRenderScene.DynamicModelInstance instance : modelInstances) {
            modelGeometry = true;
            topologyFingerprint = mix64(topologyFingerprint ^ instance.id());
            topologyFingerprint = mix64(topologyFingerprint ^ instance.asset().id());
            DynamicMeshInstance.AffineTransform transform = instance.transform();
            for (int matrixIndex = 0; matrixIndex < 12; matrixIndex++) {
                transformFingerprint = mix64(transformFingerprint
                        ^ Float.floatToRawIntBits(transform.value(matrixIndex)));
            }
        }
        OwnerTopology topology = new OwnerTopology(
                modelGeometry,
                Math.addExact(primitives.size(), modelInstances.size()),
                topologyFingerprint,
                transformFingerprint
        );
        OwnerTopology previous = smokeCurrentOwners.put(identity, topology);
        if (previous != null) {
            smokeOwnerDuplicateCommit++;
            rememberSmokeTopologySample("duplicate", identity, topology);
        }
        if (modelGeometry) {
            smokeCommittedModelOwners++;
        } else {
            smokeCommittedFallbackOwners++;
        }
    }

    private static void maybeLogSmokeOwnerLedger() {
        long now = System.nanoTime();
        if (smokeOwnerWindowStartNanos == 0L) {
            smokeOwnerWindowStartNanos = now;
            return;
        }
        if (!smokeWindowElapsed(smokeOwnerWindowStartNanos, now)) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaEntityOwnership",
                "windowMs=" + (now - smokeOwnerWindowStartNanos) / 1_000_000L
                        + ", registered=" + smokeRegisteredOwners
                        + ", opened=" + smokeOpenedOwners
                        + ", modelOwners=" + smokeCommittedModelOwners
                        + ", fallbackOwners=" + smokeCommittedFallbackOwners
                        + ", added=" + smokeOwnerAdded
                        + ", removed=" + smokeOwnerRemoved
                        + ", topologyChanged=" + smokeOwnerTopologyChanged
                        + ", transformChanged=" + smokeOwnerTransformChanged
                        + ", transformChangedPrimitives=" + smokeOwnerTransformChangedPrimitives
                        + ", modeChanged=" + smokeOwnerModeChanged
                        + ", duplicateCommit=" + smokeOwnerDuplicateCommit
                        + ", previousActive=" + smokePreviousOwners.size()
                        + ", samples=" + smokeTopologySamples
        );
        smokeOwnerWindowStartNanos = now;
        smokeRegisteredOwners = 0L;
        smokeOpenedOwners = 0L;
        smokeCommittedModelOwners = 0L;
        smokeCommittedFallbackOwners = 0L;
        smokeOwnerAdded = 0L;
        smokeOwnerRemoved = 0L;
        smokeOwnerTopologyChanged = 0L;
        smokeOwnerTransformChanged = 0L;
        smokeOwnerTransformChangedPrimitives = 0L;
        smokeOwnerModeChanged = 0L;
        smokeOwnerDuplicateCommit = 0L;
        smokeTopologySamples.clear();
    }

    static boolean smokeWindowElapsed(long windowStartNanos, long nowNanos) {
        if (windowStartNanos <= 0L) {
            return false;
        }
        if (nowNanos < windowStartNanos) {
            return false;
        }
        return nowNanos - windowStartNanos >= 1_000_000_000L;
    }

    private static void rememberSmokeTopologySample(
            String event,
            OwnerIdentity identity,
            OwnerTopology topology
    ) {
        if (smokeTopologySamples.size() >= 8) {
            return;
        }
        smokeTopologySamples.add(event
                + ':' + identity.kind()
                + '#' + Long.toUnsignedString(identity.stableId())
                + "/model=" + topology.modelGeometry()
                + "/count=" + topology.primitiveCount()
                + "/topologyFp=0x" + Long.toUnsignedString(topology.topologyFingerprint(), 16)
                + "/transformFp=0x" + Long.toUnsignedString(topology.transformFingerprint(), 16));
    }

    private enum SmokeStage {
        MATERIAL_RESOLVE,
        DEDUP,
        CUBE_CAPTURE,
        PRIMITIVE_BUILD,
        SESSION_CLOSE,
        ID_VALIDATION,
        SINK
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
                testSinkInstalled = false;
            }
        }
    }

    public static final class CaptureSession implements AutoCloseable {
        private final Session session;
        private boolean commit;
        private boolean closed;

        private CaptureSession(Session session) {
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

    private static final class Session {
        private final Owner owner;
        private final CameraRenderState camera;
        private final long frameEpoch;
        private final HandDiagnostic handDiagnostic;
        private final boolean legacyTestSink;
        private final List<SeenSubmission> submissions = new ArrayList<>();
        private final List<DynamicRenderScene.DynamicPrimitive> pendingPrimitives = new ArrayList<>();
        private final List<DynamicRenderScene.DynamicModelInstance> pendingModelInstances = new ArrayList<>();

        private Session(Owner owner, CameraRenderState camera, long frameEpoch, boolean legacyTestSink) {
            this.owner = owner;
            CameraRenderState source = Objects.requireNonNull(camera, "camera");
            this.camera = new CameraRenderState();
            this.camera.pos = new Vec3(source.pos.x, source.pos.y, source.pos.z);
            this.camera.viewRotationMatrix = new Matrix4f(source.viewRotationMatrix);
            this.frameEpoch = frameEpoch;
            this.handDiagnostic = null;
            this.legacyTestSink = legacyTestSink;
        }

        private Session(CameraRenderState camera, long frameEpoch, HandDiagnostic handDiagnostic) {
            this.owner = null;
            CameraRenderState source = Objects.requireNonNull(camera, "camera");
            this.camera = new CameraRenderState();
            this.camera.pos = new Vec3(source.pos.x, source.pos.y, source.pos.z);
            this.camera.viewRotationMatrix = new Matrix4f(source.viewRotationMatrix);
            this.frameEpoch = frameEpoch;
            this.handDiagnostic = Objects.requireNonNull(handDiagnostic, "handDiagnostic");
            this.legacyTestSink = false;
        }

        private static Session handDiagnostic(CameraRenderState camera, long frameEpoch) {
            return new Session(camera, frameEpoch, new HandDiagnostic(camera.yRot, frameEpoch));
        }

        private boolean markSubmission(Model<?> model, Object state, Matrix4f pose) {
            SeenSubmission candidate = SeenSubmission.of(model, state, pose);
            for (SeenSubmission submission : submissions) {
                if (submission.sameSubmission(candidate)) {
                    return false;
                }
            }
            submissions.add(candidate);
            return true;
        }

        private int submissionCount() {
            return submissions.size();
        }

        private int captureModelIntoPendingPrimitives(
                Model<?> model,
                Object state,
                PoseStack.Pose submitPose,
                VanillaModelRenderStateAdapter.MaterialPass material,
                int modelOrdinal,
                int lightCoords
        ) {
            int primitiveStart = legacyTestSink ? pendingPrimitives.size() : pendingModelInstances.size();
            VanillaModelRenderStateAdapter.captureInto(
                    model,
                    state,
                    submitPose,
                    camera,
                    material,
                    new ModelSubmissionSink(this, material, modelOrdinal, lightCoords)
            );
            return (legacyTestSink ? pendingPrimitives.size() : pendingModelInstances.size()) - primitiveStart;
        }
    }

    /** Binds one vanilla submitModel call to its stable owner/model namespace. */
    private static final class ModelSubmissionSink implements VanillaModelRenderStateAdapter.CubeSink {
        private final Session session;
        private final VanillaModelRenderStateAdapter.MaterialPass material;
        private final int modelOrdinal;
        private final int lightCoords;
        private int cubeOrdinal;

        private ModelSubmissionSink(
                Session session,
                VanillaModelRenderStateAdapter.MaterialPass material,
                int modelOrdinal,
                int lightCoords
        ) {
            this.session = Objects.requireNonNull(session, "session");
            this.material = Objects.requireNonNull(material, "material");
            this.modelOrdinal = modelOrdinal;
            this.lightCoords = lightCoords;
        }

        @Override
        public void accept(
                DynamicMeshAsset asset,
                DynamicMeshInstance.AffineTransform transform,
                List<DynamicMeshInstance.FaceMaterial> faceMaterials,
                int cubeIndex
        ) {
            if (cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalStateException("vanilla model cubes exceeded per-model identity capacity");
            }
            int ordinal = cubeOrdinal++;
            long primitiveId = session.owner.modelPrimitiveId(modelOrdinal, ordinal);
            if (session.legacyTestSink) {
                session.pendingPrimitives.add(new DynamicRenderScene.DynamicPrimitive(
                    primitiveId,
                    session.owner.fallback().kind(),
                    DynamicRenderScene.PrimitiveGeometryKind.MODEL,
                    transform.translateX(), transform.translateY(), transform.translateZ(),
                    0.0F, 0.0F, 0.0F,
                    1.0F, 1.0F, 1.0F,
                    lightCoords,
                    material.textureId(),
                    0,
                    true,
                    session.owner.fallback().debugName(),
                    new DynamicMeshInstance(asset, transform, faceMaterials)
                ));
                return;
            }
            session.pendingModelInstances.add(new DynamicRenderScene.DynamicModelInstance(
                    primitiveId,
                    session.owner.fallback().kind(),
                    asset,
                    transform,
                    faceMaterials,
                    lightCoords,
                    session.owner.fallback().debugName()
            ));
        }
    }

    /**
     * Fixed-size, allocation-free first-person hand observation. The yaw value
     * is unwrapped from Minecraft's [-180, 180] representation so a real full
     * camera turn can be distinguished from a normal per-frame pose update.
     */
    private static final class HandDiagnostic {
        private static boolean initialized;
        private static float previousYaw;
        private static double unwrappedYaw;
        private static long completedTurns;
        private static long previousFrameEpoch;
        private static int previousModelSubmissions;
        private static long previousPoseFingerprint;
        private static long previousModelFingerprint;

        private final float yaw;
        private final long frameEpoch;
        private int modelSubmissions;
        private long poseFingerprint = 0x6A09_E667_F3BC_C909L;
        private long modelFingerprint = 0xBB67_AE85_84CA_A73BL;

        private HandDiagnostic(float yaw, long frameEpoch) {
            this.yaw = yaw;
            this.frameEpoch = frameEpoch;
        }

        private void observe(Model<?> model, Object state, Matrix4f pose) {
            modelSubmissions++;
            modelFingerprint = mix64(modelFingerprint ^ System.identityHashCode(model));
            modelFingerprint = mix64(modelFingerprint ^ System.identityHashCode(state));
            poseFingerprint = mix64(poseFingerprint ^ matrixFingerprint(pose));
        }

        private void commit() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
                return;
            }
            if (!initialized) {
                initialized = true;
                previousYaw = yaw;
                unwrappedYaw = yaw;
                completedTurns = completedTurn(unwrappedYaw);
                remember();
                return;
            }
            float delta = yaw - previousYaw;
            if (delta > 180.0F) {
                delta -= 360.0F;
            } else if (delta < -180.0F) {
                delta += 360.0F;
            }
            unwrappedYaw += delta;
            long turn = completedTurn(unwrappedYaw);
            if (turn != completedTurns) {
                MCVulkanRT.LOGGER.info(
                        "rt first-person hand yaw-turn evidence: turn={}, frameEpoch={}, previousFrameEpoch={}, rawYaw={}=>{}, unwrappedYaw={}, modelSubmissions={}=>{}, poseFingerprint=0x{}=>0x{}, modelFingerprint=0x{}=>0x{}, captureMode=diagnosticOnly, rtHandOwnerSubmitted=false",
                        turn,
                        frameEpoch,
                        previousFrameEpoch,
                        previousYaw,
                        yaw,
                        unwrappedYaw,
                        previousModelSubmissions,
                        modelSubmissions,
                        Long.toUnsignedString(previousPoseFingerprint, 16),
                        Long.toUnsignedString(poseFingerprint, 16),
                        Long.toUnsignedString(previousModelFingerprint, 16),
                        Long.toUnsignedString(modelFingerprint, 16)
                );
                completedTurns = turn;
            }
            previousYaw = yaw;
            remember();
        }

        private void remember() {
            previousFrameEpoch = frameEpoch;
            previousModelSubmissions = modelSubmissions;
            previousPoseFingerprint = poseFingerprint;
            previousModelFingerprint = modelFingerprint;
        }

        private static long completedTurn(double yaw) {
            return (long) Math.floor(yaw / 360.0D);
        }

        private static long matrixFingerprint(Matrix4f matrix) {
            long value = 0x3C6E_F372_FE94_F82BL;
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m00()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m01()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m02()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m03()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m10()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m11()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m12()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m13()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m20()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m21()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m22()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m23()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m30()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m31()));
            value = mix64(value ^ Float.floatToRawIntBits(matrix.m32()));
            return mix64(value ^ Float.floatToRawIntBits(matrix.m33()));
        }
    }

    /** Exact pose identity without a per-submit int[16] clone. */
    private record SeenSubmission(
            Model<?> model, Object state,
            int m00, int m01, int m02, int m03,
            int m10, int m11, int m12, int m13,
            int m20, int m21, int m22, int m23,
            int m30, int m31, int m32, int m33
    ) {
        private static SeenSubmission of(Model<?> model, Object state, Matrix4f matrix) {
            return new SeenSubmission(
                    Objects.requireNonNull(model, "model"), state,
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
            return model == other.model && state == other.state
                    && m00 == other.m00 && m01 == other.m01 && m02 == other.m02 && m03 == other.m03
                    && m10 == other.m10 && m11 == other.m11 && m12 == other.m12 && m13 == other.m13
                    && m20 == other.m20 && m21 == other.m21 && m22 == other.m22 && m23 == other.m23
                    && m30 == other.m30 && m31 == other.m31 && m32 == other.m32 && m33 == other.m33;
        }
    }

    private record Owner(OwnerKind kind, long stableId, DynamicRenderScene.DynamicPrimitive fallback) {
        private Owner {
            kind = Objects.requireNonNull(kind, "kind");
            fallback = Objects.requireNonNull(fallback, "fallback");
            if (stableId < 0L) {
                throw new IllegalArgumentException("vanilla submit owner id must not be negative");
            }
        }

        private long modelPrimitiveId(int modelOrdinal, int cubeOrdinal) {
            if (modelOrdinal < 0 || modelOrdinal >= MAX_MODELS_PER_OWNER
                    || cubeOrdinal < 0 || cubeOrdinal >= MAX_CUBES_PER_MODEL) {
                throw new IllegalArgumentException("vanilla model primitive ordinal outside encoded range");
            }
            if (kind == OwnerKind.ENTITY) {
                return ENTITY_MODEL_NAMESPACE
                        | (stableId << 24)
                        | ((long) modelOrdinal << 16)
                        | cubeOrdinal;
            }
            long mixed = mix64(stableId
                    ^ (long) modelOrdinal * 0x9E37_79B9_7F4A_7C15L
                    ^ (long) cubeOrdinal * 0xD1B5_4A32_D192_ED03L);
            return BLOCK_ENTITY_MODEL_NAMESPACE | (mixed & 0x00FF_FFFF_FFFF_FFFFL);
        }
    }

    private record OwnerIdentity(OwnerKind kind, long stableId) {
    }

    private record OwnerTopology(
            boolean modelGeometry,
            int primitiveCount,
            long topologyFingerprint,
            long transformFingerprint
    ) {
        private boolean sameTopology(OwnerTopology other) {
            return modelGeometry == other.modelGeometry
                    && primitiveCount == other.primitiveCount
                    && topologyFingerprint == other.topologyFingerprint;
        }
    }

    private enum OwnerKind {
        ENTITY,
        BLOCK_ENTITY
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xFF51_AFD7_ED55_8CCDL;
        value ^= value >>> 33;
        value *= 0xC4CE_B9FE_1A85_EC53L;
        return value ^ value >>> 33;
    }
}
