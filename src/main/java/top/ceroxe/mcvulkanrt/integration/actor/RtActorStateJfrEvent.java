package top.ceroxe.mcvulkanrt.integration.actor;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Cold aggregate only; entity and BE updates never create JFR events. */
@Name("top.ceroxe.mcvulkanrt.G11ActorState")
@Label("MCVulkanRT G11 Actor State")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtActorStateJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    long framesStarted;
    long framesPublished;
    long entityTickUpdates;
    long entityVisibleUpdates;
    long blockEntityVisibleUpdates;
    long membershipActivations;
    long membershipRetirements;
    long membershipPendingSkips;
    long staleGenerationSkips;
    long invalidInputs;
    long wrongThreadAccesses;
    long reentrantFrames;
    long abortedFrames;
    long observedTransitionToken;
    long appliedTransitionToken;
    long levelEpoch;
    long frameSequence;
    long stateRevision;
    int activeEntityRecords;
    int activeBlockEntityRecords;
    int visibleEntitiesThisFrame;
    int visibleBlockEntitiesThisFrame;
    int modelSubmissionsThisFrame;
    int modelPartsThisFrame;
    long modelSubmissionsTotal;
    long modelPartsTotal;
    long modelAbortedSubmissions;
    long modelAbortedParts;
    long modelCapacityRejected;
    long modelFrameResourceGeneration;
    long modelResourceGeneration;
    int modelAssetCount;
    long modelAssetPrimitiveBytes;
    long modelMaterialResourceGeneration;
    int modelRenderTypeCount;
    int modelHostRenderTypeIdentityCount;
    int modelCanonicalRenderTypeCount;
    int modelSpriteCount;
    long modelMaterialRetainedBytes;
    long modelFramesOffered;
    long modelFrameBackpressure;
    long modelPayloadRetainedPrimitiveBytes;
    String firstFailureCode;
    String firstFailureType;
    boolean levelActive;
    boolean frameOpen;
    boolean closed;
    boolean gateFailed;

    static void emit(String phase, RtActorGateSnapshot snapshot) {
        if (!ENABLED) return;
        RtActorStateJfrEvent event = new RtActorStateJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.framesStarted = snapshot.framesStarted();
        event.framesPublished = snapshot.framesPublished();
        event.entityTickUpdates = snapshot.entityTickUpdates();
        event.entityVisibleUpdates = snapshot.entityVisibleUpdates();
        event.blockEntityVisibleUpdates = snapshot.blockEntityVisibleUpdates();
        event.membershipActivations = snapshot.membershipActivations();
        event.membershipRetirements = snapshot.membershipRetirements();
        event.membershipPendingSkips = snapshot.membershipPendingSkips();
        event.staleGenerationSkips = snapshot.staleGenerationSkips();
        event.invalidInputs = snapshot.invalidInputs();
        event.wrongThreadAccesses = snapshot.wrongThreadAccesses();
        event.reentrantFrames = snapshot.reentrantFrames();
        event.abortedFrames = snapshot.abortedFrames();
        event.observedTransitionToken = snapshot.observedTransitionToken();
        event.appliedTransitionToken = snapshot.appliedTransitionToken();
        event.levelEpoch = snapshot.levelEpoch();
        event.frameSequence = snapshot.frameSequence();
        event.stateRevision = snapshot.stateRevision();
        event.activeEntityRecords = snapshot.activeEntityRecords();
        event.activeBlockEntityRecords = snapshot.activeBlockEntityRecords();
        event.visibleEntitiesThisFrame = snapshot.visibleEntitiesThisFrame();
        event.visibleBlockEntitiesThisFrame = snapshot.visibleBlockEntitiesThisFrame();
        event.modelSubmissionsThisFrame = snapshot.modelSubmissionsThisFrame();
        event.modelPartsThisFrame = snapshot.modelPartsThisFrame();
        event.modelSubmissionsTotal = snapshot.modelSubmissionsTotal();
        event.modelPartsTotal = snapshot.modelPartsTotal();
        event.modelAbortedSubmissions = snapshot.modelAbortedSubmissions();
        event.modelAbortedParts = snapshot.modelAbortedParts();
        event.modelCapacityRejected = snapshot.modelCapacityRejected();
        event.modelFrameResourceGeneration = snapshot.modelFrameResourceGeneration();
        event.modelResourceGeneration = snapshot.modelResourceGeneration();
        event.modelAssetCount = snapshot.modelAssetCount();
        event.modelAssetPrimitiveBytes = snapshot.modelAssetPrimitiveBytes();
        event.modelMaterialResourceGeneration = snapshot.modelMaterialResourceGeneration();
        event.modelRenderTypeCount = snapshot.modelRenderTypeCount();
        event.modelHostRenderTypeIdentityCount = snapshot.modelHostRenderTypeIdentityCount();
        event.modelCanonicalRenderTypeCount = snapshot.modelCanonicalRenderTypeCount();
        event.modelSpriteCount = snapshot.modelSpriteCount();
        event.modelMaterialRetainedBytes = snapshot.modelMaterialRetainedBytes();
        event.modelFramesOffered = snapshot.modelFramesOffered();
        event.modelFrameBackpressure = snapshot.modelFrameBackpressure();
        event.modelPayloadRetainedPrimitiveBytes =
                snapshot.modelPayloadRetainedPrimitiveBytes();
        event.firstFailureCode = snapshot.firstFailureCode().name();
        event.firstFailureType = snapshot.firstFailureType();
        event.levelActive = snapshot.levelActive();
        event.frameOpen = snapshot.frameOpen();
        event.closed = snapshot.closed();
        event.gateFailed = snapshot.gateFailed();
        event.commit();
    }
}
