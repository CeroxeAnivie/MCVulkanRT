package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

public final class MCVulkanRTClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        BorrowedCaptureRuntime.install();
    }
}
