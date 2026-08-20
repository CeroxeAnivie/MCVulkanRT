package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;

public final class MCVulkanRTClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Client");

    @Override
    public void onInitializeClient() {
        SemanticSubmissionAdapter capture = new SemanticSubmissionAdapter();
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        coordinator.attachAssets(capture.assets());
        // The coordinator is attached before the stream acquires its render-thread owner.  It
        // remains a no-op until the provider handshake succeeds, so startup cannot alter vanilla
        // rendering merely because the API jar is present.
        capture.attachSink(coordinator);
        if (Boolean.getBoolean("mcvulkanrt.rt.captureProbe")) {
            // The probe consumes only frame-local metadata and leaves RendererAPI dormant. It
            // exists to derive an explicit shader-pack mapping from actual host submissions.
            coordinator.enable();
            LOGGER.info("capture probe enabled; RendererAPI takeover remains disabled until explicitly requested");
        }
        RendererApiRuntime runtime = RendererApiRuntime.start(capture, coordinator);
        LOGGER.info("world semantic capture coordinator={} rendererApiRuntime={}",
                coordinator.enabled() ? "enabled" : "dormant", runtime.active() ? "active" : "dormant");
        BorrowedCaptureRuntime.get().setObserver(capture);
        BorrowedCaptureRuntime.install();
    }
}
