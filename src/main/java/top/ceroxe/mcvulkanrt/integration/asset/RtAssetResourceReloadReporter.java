package top.ceroxe.mcvulkanrt.integration.asset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Lock-free reporting boundary for G11 two-phase resource reload state. */
public final class RtAssetResourceReloadReporter {
    /** Production-only label retained for the G11 resource-owner contract. */
    public static final String RUNTIME_MARKER = "MCVulkanRT G11 resource reload audit";
    /** Isolated G5-G7 resource input label; it must not masquerade as a downstream G11 owner. */
    public static final String ISOLATED_RUNTIME_MARKER = "MCVulkanRT asset resource reload audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/AssetResource");
    private static volatile String activeMarker = ISOLATED_RUNTIME_MARKER;
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static long lastActivationCount;
    private static long lastFailureCount;

    private RtAssetResourceReloadReporter() {
    }

    /** Selects the diagnostic label for the one runtime topology installed in this JVM. */
    public static void configure(boolean downstreamOwnersInstalled) {
        activeMarker = downstreamOwnersInstalled ? RUNTIME_MARKER : ISOLATED_RUNTIME_MARKER;
    }

    public static void reportInstalled(RtAssetResourceCatalogSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        lastActivationCount = snapshot.reloadsActivated();
        lastFailureCount = snapshot.reloadFailures();
        report("installed", snapshot);
    }

    static void reportAfterChange(RtAssetResourceCatalogSnapshot snapshot) {
        long now = System.nanoTime();
        if (snapshot.reloadFailures() != lastFailureCount) {
            lastFailureCount = snapshot.reloadFailures();
            report("failure", snapshot);
        } else if (snapshot.reloadsActivated() != lastActivationCount) {
            lastActivationCount = snapshot.reloadsActivated();
            report("activated", snapshot);
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", snapshot);
        }
    }

    public static void reportFinal(RtAssetResourceCatalogSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtAssetResourceCatalogSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        RtAssetResourceReloadJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, activeGeneration={}, pending={}/{}, lifecycle=start:{}/prepare:{}/seal:{}/activate:{}/abort:{}, failures={}, candidatePrepared={}, successSealed={}",
                activeMarker, phase, snapshot.gateFailed() ? "FAIL" : "PASS",
                snapshot.activeGeneration(), snapshot.pendingReloadToken(),
                snapshot.pendingGeneration(), snapshot.reloadsStarted(),
                snapshot.reloadsPrepared(), snapshot.reloadsSealed(),
                snapshot.reloadsActivated(), snapshot.reloadsAborted(),
                snapshot.reloadFailures(), snapshot.candidatePrepared(), snapshot.successSealed()
        );
    }
}
