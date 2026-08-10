package top.ceroxe.mcvulkanrt.integration.capture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
    }
}
