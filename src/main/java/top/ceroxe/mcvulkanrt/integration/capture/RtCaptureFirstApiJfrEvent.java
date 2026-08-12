package top.ceroxe.mcvulkanrt.integration.capture;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;

/** Aggregate direct-chain evidence; emitted only at the existing low-frequency report cadence. */
@Name("top.ceroxe.mcvulkanrt.CaptureFirstApi")
@Label("MCVulkanRT Capture-First API")
@Category("MCVulkanRT")
@StackTrace(false)
final class RtCaptureFirstApiJfrEvent extends Event {
    private static final boolean ENABLED =
            Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");

    long fullTranslations;
    long preparedOnlyTranslations;
    long fullTerrainMeshUpserts;
    long fullTerrainInstanceUpserts;
    long preparedAccepted;
    long preparedUnchanged;
    long preparedBlocked;
    long preparedCaptureRejected;
    long providerCompletionSamples;
    long providerCompletionP50Nanos;
    long providerCompletionP95Nanos;
    long providerCompletionMaxNanos;
    long unknownUnassociated;
    long unknownUnsupported;

    static void emit(RtRendererApiSceneRuntime.Diagnostics api,
                     RtPreparedGeometryRuntime.Diagnostics prepared,
                     RtMinecraftContentSourceLedger.Snapshot sources) {
        if (!ENABLED || api == null || prepared == null || sources == null) return;
        RtCaptureFirstApiJfrEvent event = new RtCaptureFirstApiJfrEvent();
        if (!event.shouldCommit()) return;
        event.fullTranslations = api.fullTranslations();
        event.preparedOnlyTranslations = api.preparedOnlyTranslations();
        event.fullTerrainMeshUpserts = api.fullTerrainMeshUpserts();
        event.fullTerrainInstanceUpserts = api.fullTerrainInstanceUpserts();
        event.preparedAccepted = prepared.accepted();
        event.preparedUnchanged = prepared.unchanged();
        event.preparedBlocked = prepared.blocked();
        event.preparedCaptureRejected = prepared.captureRejected();
        event.providerCompletionSamples = api.providerCompletionSamples();
        event.providerCompletionP50Nanos = api.providerCompletionP50Nanos();
        event.providerCompletionP95Nanos = api.providerCompletionP95Nanos();
        event.providerCompletionMaxNanos = api.providerCompletionMaxNanos();
        RtMinecraftContentSourceLedger.CountsView unknown =
                sources.source(RtMinecraftContentSource.UNKNOWN);
        event.unknownUnassociated = unknown.unassociated();
        event.unknownUnsupported = unknown.unsupported();
        event.commit();
    }
}
