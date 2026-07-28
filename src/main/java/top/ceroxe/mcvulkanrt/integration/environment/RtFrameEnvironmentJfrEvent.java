package top.ceroxe.mcvulkanrt.integration.environment;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Cold-path aggregate only; the per-frame writer never constructs a JFR event. */
@Name("top.ceroxe.mcvulkanrt.G11FrameEnvironment")
@Label("MCVulkanRT G11 Frame Environment")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtFrameEnvironmentJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    long captureAttempts;
    long framesPublished;
    long transitionPendingSkips;
    long inactiveLevelSkips;
    long staleCommitSkips;
    long invalidCaptures;
    long incompleteCaptures;
    long duplicateComponents;
    long wrongThreadCaptures;
    long reentrantCaptures;
    long abortedCaptures;
    long snapshotRetries;
    long observedTransitionToken;
    long appliedTransitionToken;
    long levelEpoch;
    long publishedRevision;
    int latestComponentMask;
    String firstFailureCode;
    String firstFailureType;
    boolean levelActive;
    boolean captureOpen;
    boolean closed;
    boolean gateFailed;

    static void emit(String phase, RtFrameEnvironmentGateSnapshot snapshot) {
        if (!ENABLED) return;
        RtFrameEnvironmentJfrEvent event = new RtFrameEnvironmentJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.captureAttempts = snapshot.captureAttempts();
        event.framesPublished = snapshot.framesPublished();
        event.transitionPendingSkips = snapshot.transitionPendingSkips();
        event.inactiveLevelSkips = snapshot.inactiveLevelSkips();
        event.staleCommitSkips = snapshot.staleCommitSkips();
        event.invalidCaptures = snapshot.invalidCaptures();
        event.incompleteCaptures = snapshot.incompleteCaptures();
        event.duplicateComponents = snapshot.duplicateComponents();
        event.wrongThreadCaptures = snapshot.wrongThreadCaptures();
        event.reentrantCaptures = snapshot.reentrantCaptures();
        event.abortedCaptures = snapshot.abortedCaptures();
        event.snapshotRetries = snapshot.snapshotRetries();
        event.observedTransitionToken = snapshot.observedTransitionToken();
        event.appliedTransitionToken = snapshot.appliedTransitionToken();
        event.levelEpoch = snapshot.levelEpoch();
        event.publishedRevision = snapshot.publishedRevision();
        event.latestComponentMask = snapshot.latestComponentMask();
        event.firstFailureCode = snapshot.firstFailureCode().name();
        event.firstFailureType = snapshot.firstFailureType();
        event.levelActive = snapshot.levelActive();
        event.captureOpen = snapshot.captureOpen();
        event.closed = snapshot.closed();
        event.gateFailed = snapshot.gateFailed();
        event.commit();
    }
}
