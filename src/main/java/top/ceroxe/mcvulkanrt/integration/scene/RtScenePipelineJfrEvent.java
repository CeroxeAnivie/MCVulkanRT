package top.ceroxe.mcvulkanrt.integration.scene;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Cold-path G8 aggregate separating host convergence from Provider apply amplification. */
@Name("top.ceroxe.mcvulkanrt.G8ScenePipeline")
@Label("MCVulkanRT G8 Scene Pipeline")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtScenePipelineJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    long acceptedRevision;
    long acceptedSectionResourceClosureGeneration;
    long acceptedDynamicEnvironmentRevision;
    long actorSatisfiedEnvironmentRevision;
    long transientSatisfiedEnvironmentRevision;
    long transientBlockerKindMask;
    String actorBlockerStatus;
    long actorMeshUpserts;
    long actorInstanceUpserts;
    long actorTransformOnlyUpdates;
    long actorLightOnlyUpdates;
    long actorPoseUpdates;
    long transactionsBuilt;
    long transactionsAdmitted;
    long transactionsAccepted;
    long admissionBackpressure;
    long retryDeferredTicks;
    long currentRetryBackoffNanos;
    long maximumRetryBackoffNanos;
    long applyFailures;
    long pendingTextureUpdates;
    long maximumPendingTextureUpdates;
    long coalescedTextureUpdates;
    long textureUpdateBackpressure;
    long staleTextureGenerations;
    long textureUpdatesDiscardedOnClose;
    long openResultLeases;
    long pendingResults;
    long pendingRetirements;
    long resultsAccepted;
    long resultsReleased;
    long upsertedTextures;
    long upsertedMaterials;
    long upsertedMeshes;
    long upsertedInstances;
    long removedMeshes;
    long removedInstances;
    int residentSectionMeshes;
    int maximumResidentSectionMeshes;
    long retainedSectionMeshBytes;
    long maximumRetainedSectionMeshBytes;
    long residentMeshUpserts;
    long residentMeshReplacements;
    long residentMeshRemovals;
    long residentMeshRemovalMisses;
    long residentMeshResets;
    long applyP95Nanos;
    long applyMaximumNanos;
    long applySecondMaximumNanos;
    long applyQueueMaximumNanos;
    long applyObservationMaximumNanos;
    long applyWallMaximumNanos;
    String lastFailureCode;
    String lastFailureType;
    String lastFailureDetail;
    boolean inFlight;
    boolean gateFailed;

    static void emit(String phase, RtSceneGateSnapshot scene) {
        if (!ENABLED) return;
        RtScenePipelineJfrEvent event = new RtScenePipelineJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.acceptedRevision = scene.acceptedSceneRevision();
        event.acceptedSectionResourceClosureGeneration = scene.acceptedSectionResourceClosureGeneration();
        event.acceptedDynamicEnvironmentRevision = scene.acceptedDynamicEnvironmentRevision();
        event.actorSatisfiedEnvironmentRevision = scene.actorSatisfiedEnvironmentRevision();
        event.transientSatisfiedEnvironmentRevision = scene.transientSatisfiedEnvironmentRevision();
        event.transientBlockerKindMask = scene.transientBlockerKindMask();
        event.actorBlockerStatus = scene.actorBlockerStatus();
        if (scene.actorCompiler() != null) {
            event.actorMeshUpserts = scene.actorCompiler().meshUpserts();
            event.actorInstanceUpserts = scene.actorCompiler().instanceUpserts();
            event.actorTransformOnlyUpdates = scene.actorCompiler().transformOnlyUpdates();
            event.actorLightOnlyUpdates = scene.actorCompiler().lightOnlyUpdates();
            event.actorPoseUpdates = scene.actorCompiler().poseUpdates();
        }
        event.transactionsBuilt = scene.transactionsBuilt();
        event.transactionsAdmitted = scene.transactionsAdmitted();
        event.transactionsAccepted = scene.transactionsAccepted();
        event.admissionBackpressure = scene.admissionBackpressure();
        event.retryDeferredTicks = scene.retryDeferredTicks();
        event.currentRetryBackoffNanos = scene.currentRetryBackoffNanos();
        event.maximumRetryBackoffNanos = scene.maximumRetryBackoffNanos();
        event.applyFailures = scene.applyFailures();
        event.pendingTextureUpdates = scene.pendingTextureUpdates();
        event.maximumPendingTextureUpdates = scene.maximumPendingTextureUpdates();
        event.coalescedTextureUpdates = scene.coalescedTextureUpdates();
        event.textureUpdateBackpressure = scene.textureUpdateBackpressure();
        event.staleTextureGenerations = scene.staleTextureGenerations();
        event.textureUpdatesDiscardedOnClose = scene.textureUpdatesDiscardedOnClose();
        event.openResultLeases = scene.openResultLeases();
        event.pendingResults = scene.pendingResults();
        event.pendingRetirements = scene.pendingRetirements();
        event.resultsAccepted = scene.resultsAccepted();
        event.resultsReleased = scene.resultsReleased();
        event.upsertedTextures = scene.upsertedTextures();
        event.upsertedMaterials = scene.upsertedMaterials();
        event.upsertedMeshes = scene.upsertedMeshes();
        event.upsertedInstances = scene.upsertedInstances();
        event.removedMeshes = scene.removedMeshes();
        event.removedInstances = scene.removedInstances();
        event.residentSectionMeshes = scene.residentSectionMeshes();
        event.maximumResidentSectionMeshes = scene.maximumResidentSectionMeshes();
        event.retainedSectionMeshBytes = scene.retainedSectionMeshBytes();
        event.maximumRetainedSectionMeshBytes = scene.maximumRetainedSectionMeshBytes();
        event.residentMeshUpserts = scene.residentMeshUpserts();
        event.residentMeshReplacements = scene.residentMeshReplacements();
        event.residentMeshRemovals = scene.residentMeshRemovals();
        event.residentMeshRemovalMisses = scene.residentMeshRemovalMisses();
        event.residentMeshResets = scene.residentMeshResets();
        event.applyP95Nanos = scene.applyP95Nanos();
        event.applyMaximumNanos = scene.applyMaximumNanos();
        event.applySecondMaximumNanos = scene.applySecondMaximumNanos();
        event.applyQueueMaximumNanos = scene.applyQueueMaximumNanos();
        event.applyObservationMaximumNanos = scene.applyObservationMaximumNanos();
        event.applyWallMaximumNanos = scene.applyWallMaximumNanos();
        event.lastFailureCode = scene.lastFailureCode().name();
        event.lastFailureType = scene.lastFailureType();
        event.lastFailureDetail = scene.lastFailureDetail();
        event.inFlight = scene.inFlight();
        event.gateFailed = scene.gateFailed();
        event.commit();
    }
}
