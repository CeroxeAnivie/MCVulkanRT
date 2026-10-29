package top.ceroxe.mcvulkanrt.bridge;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.WinBase;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererGpuDevice;

/** Selects the RT adapter explicitly and asks Windows for a matching GL adapter before window creation. */
public final class GraphicsPreference {
    private static RendererGpuDevice preferred;

    private GraphicsPreference() {}

    public static void initialize() {
        if (preferred != null) return;
        var devices = Renderer.devices();
        preferred = devices.stream().filter(device -> device.type() == RendererGpuDevice.Type.DISCRETE)
                .findFirst().orElse(null);
        if (preferred == null) {
            MCVulkanRTClient.LOG.info("No discrete GPU reported; retaining the renderer default adapter");
            return;
        }
        if (Platform.get() == Platform.WINDOWS) requestHighPerformanceWindows(preferred.vendorId());
        MCVulkanRTClient.LOG.info("Automatic GPU selection: {} ({})", preferred.name(), preferred.type());
    }

    public static RendererGpuDevice preferred() { return preferred; }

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
            MCVulkanRTClient.LOG.info("OS high-performance GPU hint unavailable; explicit RT selection remains active");
        }
    }
}
