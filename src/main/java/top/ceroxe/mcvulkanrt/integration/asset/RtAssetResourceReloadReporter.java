package top.ceroxe.mcvulkanrt.integration.asset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Lock-free reporting boundary for G11 two-phase resource reload state. */
public final class RtAssetResourceReloadReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G11 resource reload audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G11");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static long lastActivationCount;
    private static long lastFailureCount;

    private RtAssetResourceReloadReporter() {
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
                RUNTIME_MARKER, phase, snapshot.gateFailed() ? "FAIL" : "PASS",
                snapshot.activeGeneration(), snapshot.pendingReloadToken(),
                snapshot.pendingGeneration(), snapshot.reloadsStarted(),
                snapshot.reloadsPrepared(), snapshot.reloadsSealed(),
                snapshot.reloadsActivated(), snapshot.reloadsAborted(),
                snapshot.reloadFailures(), snapshot.candidatePrepared(), snapshot.successSealed()
        );
    }
}
