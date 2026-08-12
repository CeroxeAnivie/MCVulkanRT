package top.ceroxe.mcvulkanrt.integration.capture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;

/** Low-frequency capture evidence; no per-vertex or per-frame INFO logging. */
public final class RtTerrainCaptureReporter {
    private static final long REPORT_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Capture");
    private static long lastReportedFrame = -1L;
    private static long lastReportedNanos;

    private RtTerrainCaptureReporter() {
    }

    public static synchronized void reset() {
        lastReportedFrame = -1L;
        lastReportedNanos = 0L;
    }

    public static synchronized void reportIfDue() {
        long frameSequence = RtTerrainCaptureRuntime.frameSequence();
        if (frameSequence == 0L) return;
        long now = System.nanoTime();
        // Emit one first-sample line even when vanilla has not initialized its projection yet.
        // That distinguishes an empty/early extraction from a missing hook; later samples remain
        // wall-clock bounded so a high-FPS client cannot amplify diagnostic overhead.
        boolean firstEvidence = lastReportedFrame < 0L;
        if (!firstEvidence && (frameSequence == lastReportedFrame
                || now - lastReportedNanos < REPORT_INTERVAL_NANOS)) {
            return;
        }
        RtTerrainCaptureRuntime.Diagnostics diagnostics = RtTerrainCaptureRuntime.diagnostics();
        RtPreparedGeometryRuntime.Diagnostics prepared = RtPreparedGeometryRuntime.diagnostics();
        RtMinecraftContentSourceLedger.Snapshot sources = RtMinecraftContentSourceLedger.snapshot();
        RtRendererApiSceneRuntime.Diagnostics api = RtRendererApiSceneRuntime.diagnostics();
        lastReportedFrame = diagnostics.frameSequence();
        lastReportedNanos = now;
        LOGGER.info(
                "MCVulkanRT capture-first frame={} sceneRevision={} resident={} residentBytes={} pendingBytes={} attempts={} captures={} reuses={} replacements={} removals={} rejected={} rejectReasons=layer:{}/metadata:{}/overflow:{}/bufferShape:{}/sectionLimit:{}/registryCapacity:{}/residentCapacity:{}/fingerprint:{}/irConstruction:{}/commit:{} firstIrRejection={} cameraAttempts={} cameraAccepted={} cameraDeferred=notInitialized:{}/matrixNonFinite:{} cameraRejected={} cameraRejectReasons=shape:{}/position:{}/matrix:{}/construction:{} firstCameraIssue={} cameraCurrent={} firstLayoutFingerprint={} firstLayer={} vertexByteOrder={} imageGate=stable:{}/required:{}/sections:{}/solid:{}/cutout:{}/ready:{}",
                diagnostics.frameSequence(), diagnostics.sceneRevision(), diagnostics.residentGeometries(),
                diagnostics.residentBytes(), diagnostics.pendingBytes(),
                diagnostics.captureAttempts(), diagnostics.captures(), diagnostics.reuses(),
                diagnostics.replacements(), diagnostics.removals(), diagnostics.rejected(),
                diagnostics.rejectedLayer(), diagnostics.rejectedMetadata(), diagnostics.rejectedOverflow(),
                diagnostics.rejectedBufferShape(), diagnostics.rejectedSectionLimit(),
                diagnostics.rejectedRegistryCapacity(), diagnostics.rejectedResidentCapacity(),
                diagnostics.rejectedFingerprint(), diagnostics.rejectedIrConstruction(),
                diagnostics.rejectedCommit(),
                diagnostics.firstIrRejectionDetail(),
                diagnostics.cameraAttempts(), diagnostics.cameraAccepted(),
                diagnostics.cameraDeferredNotInitialized(),
                diagnostics.cameraDeferredNonFiniteMatrix(),
                diagnostics.cameraRejected(),
                diagnostics.cameraRejectedShape(), diagnostics.cameraRejectedPosition(),
                diagnostics.cameraRejectedMatrix(), diagnostics.cameraRejectedConstruction(),
                diagnostics.firstCameraIssueDetail(),
                diagnostics.cameraCaptured(),
                diagnostics.firstLayoutFingerprint(), diagnostics.firstLayer(),
                diagnostics.firstVertexByteOrder() == 1 ? "LITTLE_ENDIAN" : "BIG_ENDIAN",
                diagnostics.imageStableFrames(), diagnostics.imageRequiredStableFrames(),
                diagnostics.imageResidentSections(), diagnostics.imageHasSolid(),
                diagnostics.imageHasCutout(), diagnostics.imageReady()
        );
        LOGGER.info("MCVulkanRT capture-first content uploaded={} captured={} unassociated={} unsupported={} "
                        + "preparedAccepted={} preparedUnchanged={} preparedBlocked={} apiFull={} apiPreparedOnly={} "
                        + "providerP95Ns={} providerMaxNs={}",
                summarize(sources, CountKind.UPLOADED), summarize(sources, CountKind.CAPTURED),
                summarize(sources, CountKind.UNASSOCIATED), summarize(sources, CountKind.UNSUPPORTED),
                prepared.accepted(), prepared.unchanged(), prepared.blocked(),
                api.fullTranslations(), api.preparedOnlyTranslations(),
                api.providerCompletionP95Nanos(), api.providerCompletionMaxNanos());
        RtCaptureFirstApiJfrEvent.emit(api, prepared, sources);
    }

    private enum CountKind { UPLOADED, CAPTURED, UNASSOCIATED, UNSUPPORTED }

    private static String summarize(RtMinecraftContentSourceLedger.Snapshot snapshot, CountKind kind) {
        StringBuilder result = new StringBuilder(96);
        for (RtMinecraftContentSource source : RtMinecraftContentSource.values()) {
            RtMinecraftContentSourceLedger.CountsView value = snapshot.source(source);
            long count = switch (kind) {
                case UPLOADED -> value.uploaded();
                case CAPTURED -> value.captured();
                case UNASSOCIATED -> value.unassociated();
                case UNSUPPORTED -> value.unsupported();
            };
            if (count == 0L) continue;
            if (result.length() != 0) result.append(',');
            result.append(source.name()).append(':').append(count);
        }
        return result.length() == 0 ? "none" : result.toString();
    }
}
