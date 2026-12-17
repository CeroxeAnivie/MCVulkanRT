package top.ceroxe.mcvulkanrt.bridge;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import top.ceroxe.rt.renderer.rtxpt.RtxptRuntime;

/** Resolve on first use. Each explicit native path independently overrides the bundled default. */
record FrameGenerationRuntime(Path bridge, Path sdk, String status) {
    private static final String BRIDGE = "FrameDeliveryProbe.dll";
    private static final String[] SDK_LIBRARIES = {"sl.interposer.dll", "sl.common.dll", "sl.dlss_g.dll",
            "sl.reflex.dll", "sl.pcl.dll", "nvngx_dlssg.dll"};

    boolean available() { return bridge != null && sdk != null; }

    static FrameGenerationRuntime resolve(Properties props, Supplier<Path> gameDirectory) {
        String arch = props.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!props.getProperty("os.name", "").startsWith("Windows") || !(arch.equals("amd64") || arch.equals("x86_64")))
            return unavailable("仅支持 Windows x64");

        String bridgeOverride = props.getProperty("mcvulkanrt.frameDeliveryProbe", "");
        String sdkOverride = props.getProperty("mcvulkanrt.frameGenerationSdk", "");
        try {
            Path bridge = overridePath(bridgeOverride);
            Path sdk = overridePath(sdkOverride);
            if (bridge == null || sdk == null) {
                Path bundled = RtxptRuntime.binDirectory(top.ceroxe.mcvulkanrt.RuntimeCache.root(props, gameDirectory.get()));
                if (bridge == null) bridge = bundled.resolve(BRIDGE);
                if (sdk == null) sdk = bundled;
            }
            if (!Files.isRegularFile(bridge)) return unavailable("缺少 " + BRIDGE);
            for (String library : SDK_LIBRARIES) {
                if (!Files.isRegularFile(sdk.resolve(library))) return unavailable("缺少 " + library);
            }
            return new FrameGenerationRuntime(bridge, sdk, "等待交付");
        } catch (InvalidPathException e) {
            return unavailable("运行库路径无效");
        } catch (RuntimeException | LinkageError e) {
            LoggerFactory.getLogger(FrameGenerationRuntime.class).warn("Could not install bundled frame generation runtime; using OpenGL presentation", e);
            return unavailable("帧生成运行库安装失败，详见日志");
        }
    }

    private static Path overridePath(String value) {
        return value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
    }

    private static FrameGenerationRuntime unavailable(String reason) {
        return new FrameGenerationRuntime(null, null, reason);
    }
}
