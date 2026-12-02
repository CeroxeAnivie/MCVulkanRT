package top.ceroxe.mcvulkanrt.bridge;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Supplier;

/** Resolve once at startup. Each explicit native path overrides just its instance-local default. */
record FrameGenerationRuntime(boolean requested, Path bridge, Path sdk, String status) {
    private static final String[] SDK_LIBRARIES = {"sl.interposer.dll", "sl.common.dll", "sl.dlss_g.dll",
            "sl.reflex.dll", "sl.pcl.dll", "nvngx_dlssg.dll"};

    boolean available() { return bridge != null && sdk != null; }

    static FrameGenerationRuntime resolve(Properties props, Supplier<Path> gameDirectory) {
        if (!Boolean.parseBoolean(props.getProperty("mcvulkanrt.frameGeneration", "true")))
            return new FrameGenerationRuntime(false, null, null, "关");
        String arch = props.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!props.getProperty("os.name", "").startsWith("Windows") || !(arch.equals("amd64") || arch.equals("x86_64")))
            return unavailable("仅支持 Windows x64");

        String bridgeOverride = props.getProperty("mcvulkanrt.frameDeliveryProbe", "");
        String sdkOverride = props.getProperty("mcvulkanrt.frameGenerationSdk", "");
        try {
            Path local = null;
            if (bridgeOverride.isBlank() || sdkOverride.isBlank()) {
                try {
                    local = gameDirectory.get().resolve("mcvulkanrt/frame-generation");
                } catch (IllegalStateException noGameDirectory) {
                    return unavailable("游戏目录不可用");
                }
            }
            Path bridge = (bridgeOverride.isBlank() ? local.resolve("FrameDeliveryProbe.dll") : Path.of(bridgeOverride))
                    .toAbsolutePath().normalize();
            Path sdk = (sdkOverride.isBlank() ? local.resolve("streamline") : Path.of(sdkOverride))
                    .toAbsolutePath().normalize();
            if (!Files.isRegularFile(bridge)) return unavailable("缺少 FrameDeliveryProbe.dll");
            for (String library : SDK_LIBRARIES) {
                if (!Files.isRegularFile(sdk.resolve(library))) return unavailable("缺少 " + library);
            }
            return new FrameGenerationRuntime(true, bridge, sdk, "等待交付");
        } catch (InvalidPathException e) {
            return unavailable("运行库路径无效");
        }
    }

    private static FrameGenerationRuntime unavailable(String reason) {
        return new FrameGenerationRuntime(true, null, null, reason);
    }
}
