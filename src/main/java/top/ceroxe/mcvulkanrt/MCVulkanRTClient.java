package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.bridge.SemanticCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.G3PackageRuntime;

/** Installs the synchronous terminal relay before Minecraft creates its first GPU device. */
public final class MCVulkanRTClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Client");

    @Override
    public void onInitializeClient() {
        // G2 must receive the first G1 event, so install its observer before
        // the relay reports itself or Minecraft creates a device.
        SemanticCaptureCoordinator.install();
        BorrowedCaptureRuntime.install();
        G3PackageRuntime.install();
        LOGGER.info("G1/G2 terminal capture initialized; mode={}",
                BorrowedCaptureRuntime.highObservationEnabled() ? "high-observation" : "ordinary");
    }
}
