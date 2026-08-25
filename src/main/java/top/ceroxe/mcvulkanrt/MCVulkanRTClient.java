package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.pipeline.SemanticPackageIngress;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticCommandFanout;

public final class MCVulkanRTClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Client");

    @Override
    public void onInitializeClient() {
        SemanticSubmissionAdapter capture = new SemanticSubmissionAdapter();
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        coordinator.attachAssets(capture.assets());
        SemanticFramePackage.Builder packageBuilder = new SemanticFramePackage.Builder();
        packageBuilder.attachSourceAssets(capture.assets());
        boolean replayEnabled = Boolean.getBoolean("mcvulkanrt.semantic.audit")
                || Boolean.getBoolean("mcvulkanrt.semantic.replay");
        // The worker reducer has one coordinator branch and one metrics/replay branch. High
        // observation audits the immutable package after publication; it is deliberately not a
        // second per-event recorder in the production seal path.
        // Do not place the coordinator in both branches: that would publish every reduced
        // command twice, inflating the ledger and letting the package seal observe duplicates.
        // There is one production reducer in every mode. High observation replays the sealed
        // package after publication; it must not become a second full worker-side reducer.
        top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink metricsAndAudit = capture.workerMetricsSink();
        top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink workerObservers =
                new SemanticCommandFanout(coordinator, metricsAndAudit);
        SemanticPackageIngress packageIngress = new SemanticPackageIngress(packageBuilder, capture.assets(),
                Integer.getInteger("mcvulkanrt.semantic.ingress.chunks", 64),
                Integer.getInteger("mcvulkanrt.semantic.ingress.slots", 4096),
                coordinator::semanticIngressOverflow, coordinator::semanticIngressFrameBegan,
                () -> {
                    capture.reportWorkerSubmission();
                    coordinator.semanticIngressSubmitted();
                }, workerObservers);
        packageIngress.attachSourceAssets(capture.assets());
        // The coordinator is attached before the stream acquires its render-thread owner.  It
        // remains a no-op until the provider handshake succeeds, so startup cannot alter vanilla
        // rendering merely because the API jar is present.
        capture.attachSink(packageIngress);
        coordinator.attachPackageBuilder(packageBuilder);
        coordinator.attachPackageIngress(packageIngress);
        if (replayEnabled) {
            coordinator.attachPackageAuditConsumer(frame -> {
                frame.replayTo(capture.workerReplayOracleSink());
                capture.sealWorkerReplayTrace();
            });
        }
        coordinator.attachPackageReadyConsumer(frame ->
                RendererApiRuntime.current().acceptSemanticFramePackage(frame));
        boolean semanticCaptureRequested = Boolean.getBoolean("mcvulkanrt.semantic.capture");
        if (semanticCaptureRequested || (!RendererApiRuntime.g3Isolated()
                && Boolean.getBoolean("mcvulkanrt.rt.captureProbe"))) {
            // G2 capture is independent from G3 takeover. A deliberately isolated G3 must still
            // build and seal the one SemanticFramePackage for real terminal-submission auditing.
            coordinator.enable();
            LOGGER.info("semantic capture enabled; RendererAPI takeover remains {}",
                    RendererApiRuntime.g3Isolated() ? "isolated" : "disabled until explicitly requested");
        }
        RendererApiRuntime runtime = RendererApiRuntime.start(capture, coordinator);
        LOGGER.info("world semantic capture coordinator={} rendererApiRuntime={}",
                coordinator.enabled() ? "enabled" : "dormant", runtime.active() ? "active" : "dormant");
        BorrowedCaptureRuntime.get().setObserver(capture);
        BorrowedCaptureRuntime.install();
    }
}
