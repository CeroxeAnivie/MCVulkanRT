package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.DynamicMeshInstance;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Low-overhead smoke telemetry for vanilla capture ownership and stage timing. */
final class VanillaCaptureDiagnostics {
    private static final AtomicLong COMMITTED_MODEL_BATCHES = new AtomicLong();
    private static final AtomicLong COMMITTED_MODEL_PRIMITIVES = new AtomicLong();
    private static final long[] STAGE_NANOS = new long[Stage.values().length];
    private static final Map<OwnerIdentity, OwnerTopology> CURRENT_OWNERS = new LinkedHashMap<>();
    private static Map<OwnerIdentity, OwnerTopology> previousOwners = Map.of();
    private static final ArrayList<String> TOPOLOGY_SAMPLES = new ArrayList<>(8);

    private static long captureWindowStartNanos;
    private static long ownerWindowStartNanos;
    private static long captureCalls;
    private static long capturedCubes;
    private static long committedOwners;
    private static long committedPrimitives;
    private static long registeredOwners;
    private static long openedOwners;
    private static long committedModelOwners;
    private static long committedFallbackOwners;
    private static long ownerAdded;
    private static long ownerRemoved;
    private static long ownerTopologyChanged;
    private static long ownerTransformChanged;
    private static long ownerTransformChangedPrimitives;
    private static long ownerModeChanged;
    private static long ownerDuplicateCommit;
    private static long frameRegisteredOwners;
    private static long frameOpenedOwners;
    private static long frameCommittedOwners;
    private static long frameModelOwners;
    private static long frameFallbackOwners;

    private VanillaCaptureDiagnostics() {
    }

    static boolean enabled() {
        return VanillaCaptureFlightRecorder.enabled() || textLoggingEnabled();
    }

    private static boolean textLoggingEnabled() {
        return RtTakeoverTimeline.edgeLoggingEnabled();
    }

    static void frameStart(long completedFrameEpoch) {
        if (!enabled()) {
            return;
        }
        VanillaCaptureFlightRecorder.ownerFrame(
                completedFrameEpoch,
                frameRegisteredOwners,
                frameOpenedOwners,
                frameCommittedOwners,
                frameModelOwners,
                frameFallbackOwners,
                CURRENT_OWNERS.size(),
                previousOwners.size()
        );
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : CURRENT_OWNERS.entrySet()) {
            OwnerTopology previous = previousOwners.get(entry.getKey());
            if (previous == null) {
                ownerAdded++;
                rememberTopologySample("added", entry.getKey(), entry.getValue());
                recordOwnerTransition("added", completedFrameEpoch, entry.getValue(), null);
            } else if (!previous.sameTopology(entry.getValue())) {
                ownerTopologyChanged++;
                if (previous.modelGeometry() != entry.getValue().modelGeometry()) {
                    ownerModeChanged++;
                }
                rememberTopologySample("changed", entry.getKey(), entry.getValue());
                recordOwnerTransition("topologyChanged", completedFrameEpoch, entry.getValue(), previous);
            }
            if (previous != null && previous.transformFingerprint() != entry.getValue().transformFingerprint()) {
                ownerTransformChanged++;
                ownerTransformChangedPrimitives += entry.getValue().primitiveCount();
                rememberTopologySample("transform", entry.getKey(), entry.getValue());
                recordOwnerTransition("transformChanged", completedFrameEpoch, entry.getValue(), previous);
            }
        }
        for (Map.Entry<OwnerIdentity, OwnerTopology> entry : previousOwners.entrySet()) {
            if (!CURRENT_OWNERS.containsKey(entry.getKey())) {
                ownerRemoved++;
                rememberTopologySample("removed", entry.getKey(), entry.getValue());
                recordOwnerTransition("removed", completedFrameEpoch, entry.getValue(), null);
            }
        }
        previousOwners = Map.copyOf(CURRENT_OWNERS);
        CURRENT_OWNERS.clear();
        frameRegisteredOwners = 0L;
        frameOpenedOwners = 0L;
        frameCommittedOwners = 0L;
        frameModelOwners = 0L;
        frameFallbackOwners = 0L;
        maybeLogOwnerLedger();
    }

    static void ownerRegistered(VanillaCaptureSession.Owner owner, long frameEpoch) {
        if (enabled()) {
            registeredOwners++;
            frameRegisteredOwners++;
            VanillaCaptureFlightRecorder.ownerObserved("registered", frameEpoch, owner);
        }
    }

    static void ownerOpened(VanillaCaptureSession.Owner owner, long frameEpoch) {
        if (enabled()) {
            openedOwners++;
            frameOpenedOwners++;
            VanillaCaptureFlightRecorder.ownerObserved("opened", frameEpoch, owner);
        }
    }

    static void sessionOpened(VanillaCaptureSession session) {
        if (!enabled() || !session.isFirstPerson()) {
            return;
        }
        VanillaCaptureFlightRecorder.firstPersonSession(
                "opened",
                session.frameEpoch(),
                session.diagnosticCamera(),
                session.diagnosticSubmitPrefix(),
                0,
                0,
                0,
                0
        );
    }

    static void sessionAborted(VanillaCaptureSession session) {
        if (!enabled() || !session.isFirstPerson()) {
            return;
        }
        VanillaCaptureFlightRecorder.firstPersonSession(
                "aborted",
                session.frameEpoch(),
                session.diagnosticCamera(),
                session.diagnosticSubmitPrefix(),
                0,
                0,
                0,
                0
        );
    }

    static void modelCaptured(int cubeCount) {
        captureCalls++;
        capturedCubes += cubeCount;
    }

    static void recordStage(boolean profile, Stage stage, long startNanos) {
        if (profile) {
            STAGE_NANOS[stage.ordinal()] += System.nanoTime() - startNanos;
        }
    }

    static void ownerCommitted(
            long frameEpoch,
            VanillaCaptureSession.Owner owner,
            List<DynamicRenderScene.DynamicPrimitive> primitives,
            List<? extends DynamicRenderScene.DynamicModelObservation> modelInstances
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
                transformFingerprint = mixTransform(transformFingerprint, primitive.meshInstance().transform());
            }
        }
        for (DynamicRenderScene.DynamicModelObservation instance : modelInstances) {
            modelGeometry = true;
            topologyFingerprint = mix64(topologyFingerprint ^ instance.id());
            topologyFingerprint = mix64(topologyFingerprint ^ instance.asset().id());
            transformFingerprint = mixTransform(transformFingerprint, instance);
        }
        OwnerTopology topology = new OwnerTopology(
                owner,
                modelGeometry,
                Math.addExact(primitives.size(), modelInstances.size()),
                topologyFingerprint,
                transformFingerprint
        );
        OwnerTopology duplicate = CURRENT_OWNERS.put(identity, topology);
        VanillaCaptureFlightRecorder.ownerInstances(frameEpoch, owner, modelInstances);
        if (duplicate != null) {
            ownerDuplicateCommit++;
            rememberTopologySample("duplicate", identity, topology);
            recordOwnerTransition("duplicateCommit", frameEpoch, topology, duplicate);
        }
        frameCommittedOwners++;
        if (modelGeometry) {
            committedModelOwners++;
            frameModelOwners++;
        } else {
            committedFallbackOwners++;
            frameFallbackOwners++;
        }
    }

    static void firstPersonCommitted(
            VanillaCaptureSession session,
            VanillaCaptureSession.CommitBatch batch
    ) {
        if (!enabled() || !session.isFirstPerson()) {
            return;
        }
        VanillaCaptureFlightRecorder.firstPersonSession(
                "committed",
                session.frameEpoch(),
                session.diagnosticCamera(),
                session.diagnosticSubmitPrefix(),
                batch.modelObservations().size(),
                batch.primitives().size(),
                batch.particles().size(),
                batch.beams().size()
        );
        for (DynamicRenderScene.DynamicModelObservation instance : batch.modelObservations()) {
            VanillaCaptureFlightRecorder.firstPersonInstance(session.frameEpoch(), instance);
        }
    }

    static void commitCompleted(
            VanillaCaptureSession.Owner owner,
            List<DynamicRenderScene.DynamicPrimitive> primitives,
            List<? extends DynamicRenderScene.DynamicModelObservation> modelInstances,
            boolean profile
    ) {
        if (profile) {
            committedOwners++;
            committedPrimitives += primitives.size() + modelInstances.size();
            maybeLogCaptureWindow();
        }
        if (modelInstances.isEmpty()) {
            return;
        }
        long batches = COMMITTED_MODEL_BATCHES.incrementAndGet();
        long totalPrimitives = COMMITTED_MODEL_PRIMITIVES.addAndGet(modelInstances.size());
        if (batches > 4L && batches % modelCaptureLogInterval() != 0L) {
            return;
        }
        long assets = modelInstances.stream()
                .map(DynamicRenderScene.DynamicModelObservation::asset)
                .map(asset -> asset.id())
                .distinct()
                .count();
        MCVulkanRT.LOGGER.info(
                "vanilla model RT capture committed: batches={}, batchPrimitives={}, totalPrimitives={}, assets={}, ownerKind={}",
                batches,
                modelInstances.size(),
                totalPrimitives,
                assets,
                owner.kind()
        );
    }

    static boolean windowElapsed(long windowStartNanos, long nowNanos) {
        return windowStartNanos > 0L
                && nowNanos >= windowStartNanos
                && nowNanos - windowStartNanos >= 1_000_000_000L;
    }

    private static long modelCaptureLogInterval() {
        return MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled() || enabled() ? 16_384L : 256L;
    }

    private static void maybeLogCaptureWindow() {
        long now = System.nanoTime();
        if (captureWindowStartNanos == 0L) {
            captureWindowStartNanos = now;
            return;
        }
        if (!windowElapsed(captureWindowStartNanos, now)) {
            return;
        }
        if (textLoggingEnabled()) {
            StringBuilder stages = new StringBuilder(160);
            for (Stage stage : Stage.values()) {
                if (!stages.isEmpty()) {
                    stages.append(',');
                }
                stages.append(stage.name().toLowerCase(Locale.ROOT))
                        .append('=')
                        .append(STAGE_NANOS[stage.ordinal()] / 1_000L);
            }
            RtTakeoverTimeline.logSmokeAggregate(
                    "vanillaModelCapture",
                    "windowMs=" + (now - captureWindowStartNanos) / 1_000_000L
                            + ", captureCalls=" + captureCalls
                            + ", capturedCubes=" + capturedCubes
                            + ", committedOwners=" + committedOwners
                            + ", committedPrimitives=" + committedPrimitives
                            + ", retainedCaptureSlots=" + VanillaCaptureSession.retainedModelInstanceCount()
                            + ", cachedCubeTemplates=" + VanillaModelRenderStateAdapter.cachedAssetCount()
                            + ", micros={" + stages + "}"
            );
        }
        captureWindowStartNanos = now;
        captureCalls = 0L;
        capturedCubes = 0L;
        committedOwners = 0L;
        committedPrimitives = 0L;
        Arrays.fill(STAGE_NANOS, 0L);
    }

    private static void maybeLogOwnerLedger() {
        long now = System.nanoTime();
        if (ownerWindowStartNanos == 0L) {
            ownerWindowStartNanos = now;
            return;
        }
        if (!windowElapsed(ownerWindowStartNanos, now)) {
            return;
        }
        if (textLoggingEnabled()) {
            RtTakeoverTimeline.logSmokeAggregate(
                    "vanillaEntityOwnership",
                    "windowMs=" + (now - ownerWindowStartNanos) / 1_000_000L
                            + ", registered=" + registeredOwners
                            + ", opened=" + openedOwners
                            + ", modelOwners=" + committedModelOwners
                            + ", fallbackOwners=" + committedFallbackOwners
                            + ", added=" + ownerAdded
                            + ", removed=" + ownerRemoved
                            + ", topologyChanged=" + ownerTopologyChanged
                            + ", transformChanged=" + ownerTransformChanged
                            + ", transformChangedPrimitives=" + ownerTransformChangedPrimitives
                            + ", modeChanged=" + ownerModeChanged
                            + ", duplicateCommit=" + ownerDuplicateCommit
                            + ", previousActive=" + previousOwners.size()
                            + ", samples=" + TOPOLOGY_SAMPLES
            );
        }
        ownerWindowStartNanos = now;
        registeredOwners = 0L;
        openedOwners = 0L;
        committedModelOwners = 0L;
        committedFallbackOwners = 0L;
        ownerAdded = 0L;
        ownerRemoved = 0L;
        ownerTopologyChanged = 0L;
        ownerTransformChanged = 0L;
        ownerTransformChangedPrimitives = 0L;
        ownerModeChanged = 0L;
        ownerDuplicateCommit = 0L;
        TOPOLOGY_SAMPLES.clear();
    }

    private static void rememberTopologySample(String event, OwnerIdentity identity, OwnerTopology topology) {
        if (TOPOLOGY_SAMPLES.size() >= 8) {
            return;
        }
        TOPOLOGY_SAMPLES.add(event
                + ':' + identity.kind()
                + '#' + Long.toUnsignedString(identity.stableId())
                + "/model=" + topology.modelGeometry()
                + "/count=" + topology.primitiveCount()
                + "/topologyFp=0x" + Long.toUnsignedString(topology.topologyFingerprint(), 16)
                + "/transformFp=0x" + Long.toUnsignedString(topology.transformFingerprint(), 16));
    }

    private static void recordOwnerTransition(
            String stage,
            long frameEpoch,
            OwnerTopology current,
            OwnerTopology previous
    ) {
        VanillaCaptureFlightRecorder.ownerTransition(
                stage,
                frameEpoch,
                current.owner(),
                current.modelGeometry(),
                current.primitiveCount(),
                current.topologyFingerprint(),
                current.transformFingerprint(),
                previous == null ? 0 : previous.primitiveCount(),
                previous == null ? 0L : previous.topologyFingerprint(),
                previous == null ? 0L : previous.transformFingerprint()
        );
    }

    private static long mixTransform(long fingerprint, DynamicMeshInstance.AffineTransform transform) {
        long mixed = fingerprint;
        for (int matrixIndex = 0; matrixIndex < 12; matrixIndex++) {
            mixed = mix64(mixed ^ Float.floatToRawIntBits(transform.value(matrixIndex)));
        }
        return mixed;
    }

    /**
     * Fingerprints the producer's numeric transform lane without materializing an immutable
     * model publication. Diagnostics must remain an observer of renderer facts, never a second
     * owner of the captured model object graph.
     */
    private static long mixTransform(
            long fingerprint,
            DynamicRenderScene.DynamicModelObservation observation
    ) {
        long mixed = fingerprint;
        for (int component = 0; component < 12; component++) {
            mixed = mix64(mixed ^ Float.floatToRawIntBits(observation.transformValue(component)));
        }
        return mixed;
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xFF51_AFD7_ED55_8CCDL;
        value ^= value >>> 33;
        value *= 0xC4CE_B9FE_1A85_EC53L;
        return value ^ value >>> 33;
    }

    enum Stage {
        MATERIAL_RESOLVE,
        DEDUP,
        CUBE_CAPTURE,
        PRIMITIVE_BUILD,
        SESSION_CLOSE,
        ID_VALIDATION,
        SINK
    }

    private record OwnerIdentity(VanillaCaptureSession.OwnerKind kind, long stableId) {
    }

    private record OwnerTopology(
            VanillaCaptureSession.Owner owner,
            boolean modelGeometry,
            int primitiveCount,
            long topologyFingerprint,
            long transformFingerprint
    ) {
        private OwnerTopology {
            owner = java.util.Objects.requireNonNull(owner, "owner");
        }

        private boolean sameTopology(OwnerTopology other) {
            return modelGeometry == other.modelGeometry
                    && primitiveCount == other.primitiveCount
                    && topologyFingerprint == other.topologyFingerprint;
        }
    }
}
