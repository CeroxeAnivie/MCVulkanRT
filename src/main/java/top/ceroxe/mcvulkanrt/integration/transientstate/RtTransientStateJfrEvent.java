package top.ceroxe.mcvulkanrt.integration.transientstate;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Cold aggregate only; transient extraction and submit hooks never create JFR events. */
@Name("top.ceroxe.mcvulkanrt.G11TransientState")
@Label("MCVulkanRT G11 Transient State")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtTransientStateJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    String firstFailureCode;
    String firstFailureSite;
    long framesStarted;
    long framesPublished;
    long framesAborted;
    long transitionPendingSkips;
    long inactiveLevelSkips;
    long wrongThreadAccesses;
    long frameSequence;
    long levelEpoch;
    long totalRecorded;
    long totalOverflow;
    long observedKindMask;
    boolean levelActive;
    boolean frameOpen;
    boolean closed;
    boolean gateFailed;

    static void emit(String phase, RtTransientGateSnapshot snapshot) {
        if (!ENABLED) return;
        RtTransientStateJfrEvent event = new RtTransientStateJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.firstFailureCode = snapshot.firstFailureCode().name();
        event.firstFailureSite = snapshot.firstFailureSite().name();
        event.framesStarted = snapshot.framesStarted();
        event.framesPublished = snapshot.framesPublished();
        event.framesAborted = snapshot.framesAborted();
        event.transitionPendingSkips = snapshot.transitionPendingSkips();
        event.inactiveLevelSkips = snapshot.inactiveLevelSkips();
        event.wrongThreadAccesses = snapshot.wrongThreadAccesses();
        event.frameSequence = snapshot.frameSequence();
        event.levelEpoch = snapshot.levelEpoch();
        event.totalRecorded = snapshot.totalRecorded();
        event.totalOverflow = snapshot.totalOverflow();
        event.observedKindMask = snapshot.observedKindMask();
        event.levelActive = snapshot.levelActive();
        event.frameOpen = snapshot.frameOpen();
        event.closed = snapshot.closed();
        event.gateFailed = snapshot.gateFailed();
        event.commit();
    }
}
