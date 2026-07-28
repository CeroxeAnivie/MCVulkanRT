package top.ceroxe.mcvulkanrt.integration.asset;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Cold reload aggregate; no model or texture payload is retained by the event. */
@Name("top.ceroxe.mcvulkanrt.G11ResourceReload")
@Label("MCVulkanRT G11 Resource Reload")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtAssetResourceReloadJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    String phase;
    long activeGeneration;
    long pendingReloadToken;
    long pendingGeneration;
    long reloadsStarted;
    long reloadsPrepared;
    long reloadsSealed;
    long reloadsActivated;
    long reloadsAborted;
    long reloadFailures;
    boolean reloadPending;
    boolean candidatePrepared;
    boolean successSealed;
    boolean gateFailed;

    static void emit(String phase, RtAssetResourceCatalogSnapshot snapshot) {
        if (!ENABLED) return;
        RtAssetResourceReloadJfrEvent event = new RtAssetResourceReloadJfrEvent();
        if (!event.shouldCommit()) return;
        event.phase = phase;
        event.activeGeneration = snapshot.activeGeneration();
        event.pendingReloadToken = snapshot.pendingReloadToken();
        event.pendingGeneration = snapshot.pendingGeneration();
        event.reloadsStarted = snapshot.reloadsStarted();
        event.reloadsPrepared = snapshot.reloadsPrepared();
        event.reloadsSealed = snapshot.reloadsSealed();
        event.reloadsActivated = snapshot.reloadsActivated();
        event.reloadsAborted = snapshot.reloadsAborted();
        event.reloadFailures = snapshot.reloadFailures();
        event.reloadPending = snapshot.reloadPending();
        event.candidatePrepared = snapshot.candidatePrepared();
        event.successSealed = snapshot.successSealed();
        event.gateFailed = snapshot.gateFailed();
        event.commit();
    }
}
