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
    long transactionsBuilt;
    long transactionsAdmitted;
    long transactionsAccepted;
    long admissionBackpressure;
    long retryDeferredTicks;
    long currentRetryBackoffNanos;
    long maximumRetryBackoffNanos;
    long applyFailures;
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
    long applyP95Nanos;
    long applyMaximumNanos;
    long applySecondMaximumNanos;
    long applyQueueMaximumNanos;
    long applyObservationMaximumNanos;
    long applyWallMaximumNanos;
    String lastFailureCode;
    String lastFailureType;
    boolean inFlight;
    boolean gateFailed;

    static void emit(String phase, RtSceneGateSnapshot scene) {
        if (!ENABLED) return;
        RtScenePipelineJfrEvent event = new RtScenePipelineJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.acceptedRevision = scene.acceptedSceneRevision();
        event.transactionsBuilt = scene.transactionsBuilt();
        event.transactionsAdmitted = scene.transactionsAdmitted();
        event.transactionsAccepted = scene.transactionsAccepted();
        event.admissionBackpressure = scene.admissionBackpressure();
        event.retryDeferredTicks = scene.retryDeferredTicks();
        event.currentRetryBackoffNanos = scene.currentRetryBackoffNanos();
        event.maximumRetryBackoffNanos = scene.maximumRetryBackoffNanos();
        event.applyFailures = scene.applyFailures();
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
        event.applyP95Nanos = scene.applyP95Nanos();
        event.applyMaximumNanos = scene.applyMaximumNanos();
        event.applySecondMaximumNanos = scene.applySecondMaximumNanos();
        event.applyQueueMaximumNanos = scene.applyQueueMaximumNanos();
        event.applyObservationMaximumNanos = scene.applyObservationMaximumNanos();
        event.applyWallMaximumNanos = scene.applyWallMaximumNanos();
        event.lastFailureCode = scene.lastFailureCode().name();
        event.lastFailureType = scene.lastFailureType();
        event.inFlight = scene.inFlight();
        event.gateFailed = scene.gateFailed();
        event.commit();
    }
}
