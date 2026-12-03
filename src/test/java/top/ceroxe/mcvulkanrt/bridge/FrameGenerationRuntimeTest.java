package top.ceroxe.mcvulkanrt.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FrameGenerationRuntimeTest {
    @TempDir Path game;
    private final Properties props = new Properties();

    @BeforeEach void windowsX64() {
        props.setProperty("os.name", "Windows 11");
        props.setProperty("os.arch", "amd64");
    }

    private static void installSdk(Path sdk) throws IOException {
        Files.createDirectories(sdk);
        for (String file : List.of("sl.interposer.dll", "sl.common.dll", "sl.dlss_g.dll", "sl.pcl.dll",
                "sl.reflex.dll", "nvngx_dlssg.dll")) Files.createFile(sdk.resolve(file));
    }

    @Test void installsIntoTheVerifiedRtxptCacheAndHonorsIndependentOverrides() throws IOException {
        var runtime = FrameGenerationRuntime.resolve(props, () -> game);
        assertTrue(runtime.available(), runtime.status());
        Path sdk = runtime.sdk();
        Path bridge = sdk.resolve("FrameDeliveryProbe.dll");
        assertEquals(bridge, runtime.bridge());
        assertEquals(game.resolve("mcvulkanrt"), sdk.getParent().getParent());
        assertTrue(Files.isRegularFile(sdk.getParent().resolve(".complete")));
        assertTrue(Files.isRegularFile(sdk.resolve("rtrenderer_rtxpt.dll")));
        assertEquals(runtime, FrameGenerationRuntime.resolve(props, () -> game));
        long bridgeSize = Files.size(bridge);
        Files.delete(sdk.getParent().resolve(".complete"));
        Files.writeString(bridge, "interrupted extraction");
        assertEquals(runtime, FrameGenerationRuntime.resolve(props, () -> game));
        assertEquals(bridgeSize, Files.size(bridge));

        Path override = Files.createFile(game.resolve("explicit.dll"));
        props.setProperty("mcvulkanrt.frameDeliveryProbe", override.toString());
        assertEquals(override, FrameGenerationRuntime.resolve(props, () -> game).bridge());
        Path external = game.resolve("SDK path with spaces");
        installSdk(external);
        props.setProperty("mcvulkanrt.frameGenerationSdk", external.toString());
        assertEquals(external, FrameGenerationRuntime.resolve(props, () -> fail("both paths explicit")).sdk());
        Files.delete(external.resolve("sl.reflex.dll"));
        var incomplete = FrameGenerationRuntime.resolve(props, () -> game);
        assertFalse(incomplete.available());
        assertTrue(incomplete.status().contains("sl.reflex.dll"));
        props.remove("mcvulkanrt.frameDeliveryProbe");
        Files.createFile(external.resolve("sl.reflex.dll"));
        assertEquals(bridge, FrameGenerationRuntime.resolve(props, () -> game).bridge());
    }

    @Test void missingExplicitBridgeReportsTheMissingBridge() {
        props.setProperty("mcvulkanrt.frameDeliveryProbe", game.resolve("missing.dll").toString());
        props.setProperty("mcvulkanrt.frameGenerationSdk", game.toString());
        var missing = FrameGenerationRuntime.resolve(props, () -> fail("both paths explicit"));
        assertFalse(missing.available());
        assertTrue(missing.status().contains("FrameDeliveryProbe.dll"));
    }

    @Test void invalidCacheLocationFallsBackToOpenGl() throws IOException {
        Files.createFile(game.resolve("mcvulkanrt"));
        var failed = FrameGenerationRuntime.resolve(props, () -> game);
        assertFalse(failed.available());
        assertTrue(failed.status().contains("详见日志"));
    }

    @Test void unsupportedPlatformsSkipRuntimeDiscovery() {
        props.setProperty("os.arch", "aarch64");
        assertFalse(FrameGenerationRuntime.resolve(props, () -> fail("unsupported CPU")).available());
        props.setProperty("os.arch", "amd64");
        props.setProperty("os.name", "Linux");
        assertFalse(FrameGenerationRuntime.resolve(props, () -> fail("unsupported OS")).available());
    }
}
