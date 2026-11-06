package top.ceroxe.mcvulkanrt.bridge;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.WinBase;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;

/** Best-effort Windows GPU hint. Actual GL/D3D12 adapter compatibility is checked by LUID. */
public final class GraphicsPreference {
    private static boolean initialized;

    private GraphicsPreference() {}

    public static void initialize() {
        if (initialized) return;
        initialized=true;
        if (Platform.get() == Platform.WINDOWS) requestHighPerformanceWindows(0x10de);
        MCVulkanRTClient.LOG.info("RTXPT native lighting; GL/D3D12 adapter LUID match checked at first delivery");
    }

    private static void requestHighPerformanceWindows(int vendorId) {
        String symbol = switch (vendorId) {
            case 0x10de -> "NvOptimusEnablement";
            case 0x1002, 0x1022 -> "AmdPowerXpressRequestHighPerformance";
            default -> null;
        };
        if (symbol == null) return;
        try (var stack = MemoryStack.stackPush()) {
            long module = WinBase.GetModuleHandle(null, (CharSequence) null);
            if (module == 0) return;
            long address = WinBase.GetProcAddress(null, module, symbol);
            if (address != 0) MemoryUtil.memPutInt(address, 1);
        } catch (RuntimeException | LinkageError unavailable) {
            MCVulkanRTClient.LOG.info("OS GPU hint unavailable; GL/D3D12 adapter compatibility will still be checked");
        }
    }
}
