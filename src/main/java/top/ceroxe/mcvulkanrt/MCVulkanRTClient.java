package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

/** Installs the synchronous terminal relay before Minecraft creates its first GPU device. */
public final class MCVulkanRTClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/Client");

    @Override
    public void onInitializeClient() {
        BorrowedCaptureRuntime.install();
        LOGGER.info("G1 terminal capture initialized; mode={}",
                BorrowedCaptureRuntime.highObservationEnabled() ? "high-observation" : "ordinary");
    }
}
