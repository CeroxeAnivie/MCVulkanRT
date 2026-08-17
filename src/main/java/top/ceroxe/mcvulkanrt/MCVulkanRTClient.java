package top.ceroxe.mcvulkanrt;

import net.fabricmc.api.ClientModInitializer;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

public final class MCVulkanRTClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        BorrowedCaptureRuntime.get().setObserver(new SemanticSubmissionAdapter());
        BorrowedCaptureRuntime.install();
    }
}
