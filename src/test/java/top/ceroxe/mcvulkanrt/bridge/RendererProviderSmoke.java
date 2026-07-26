package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.rt.renderer.api.RayTracingGpuDevice;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RendererBootstrap;

import java.util.List;

/**
 * Hardware smoke gate for the public renderer bootstrap contract.
 *
 * <p>This intentionally runs in its own Gradle process instead of during ordinary unit tests.
 * Opening the production provider owns Vulkan device resources and therefore must remain an
 * explicit acceptance action on a compatible Windows RTX host.</p>
 */
public final class RendererProviderSmoke {
    private RendererProviderSmoke() {
    }

    public static void main(String[] ignoredArguments) {
        List<RayTracingGpuDevice> devices = RendererBootstrap.availableGpuDevices();
        require(!devices.isEmpty(), "RTAPI did not report a compatible GPU");

        RayTracingRenderer renderer = RendererBootstrap.open();
        try {
            require(renderer.status() == RayTracingRenderer.Status.READY,
                    "new renderer did not enter READY state: " + renderer.status());
        } finally {
            renderer.close();
        }
        require(renderer.status() == RayTracingRenderer.Status.CLOSED,
                "closed renderer retained state: " + renderer.status());

        System.out.printf(
                "RTAPI provider smoke passed: compatibleDevices=%d, lifecycle=READY->CLOSED%n",
                devices.size()
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
