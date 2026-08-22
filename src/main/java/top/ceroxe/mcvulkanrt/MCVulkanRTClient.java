package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventSequenceRecorder;

public final class MCVulkanRTClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Client");

    @Override
    public void onInitializeClient() {
        SemanticSubmissionAdapter capture = new SemanticSubmissionAdapter();
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        coordinator.attachAssets(capture.assets());
        SemanticFramePackage.Builder packageBuilder = new SemanticFramePackage.Builder();
        SemanticEventSequenceRecorder independentAudit = Boolean.getBoolean("mcvulkanrt.semantic.audit")
                ? new SemanticEventSequenceRecorder() : null;
        if (independentAudit != null) packageBuilder.attachIndependentAudit(independentAudit);
        // The coordinator is attached before the stream acquires its render-thread owner.  It
        // remains a no-op until the provider handshake succeeds, so startup cannot alter vanilla
        // rendering merely because the API jar is present.
        capture.attachSink(packageBuilder);
        if (independentAudit != null) capture.attachSink(independentAudit);
        capture.attachSink(coordinator);
        coordinator.attachPackageBuilder(packageBuilder);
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
