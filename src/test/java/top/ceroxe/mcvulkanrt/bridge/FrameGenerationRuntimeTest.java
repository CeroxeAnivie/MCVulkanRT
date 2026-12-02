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

    @Test void defaultsToInstanceRuntimeAndHonorsIndependentOverrides() throws IOException {
        Path local = game.resolve("mcvulkanrt/frame-generation");
        Path sdk = local.resolve("streamline");
        installSdk(sdk);
        Path bridge = Files.createFile(local.resolve("FrameDeliveryProbe.dll"));
        var runtime = FrameGenerationRuntime.resolve(props, () -> game);
        assertTrue(runtime.requested());
        assertTrue(runtime.available());
        assertEquals(bridge, runtime.bridge());
        assertEquals(sdk, runtime.sdk());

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

    @Test void missingRuntimeFallsBackWithoutChangingRequest() {
        var missing = FrameGenerationRuntime.resolve(props, () -> game);
        assertTrue(missing.requested());
        assertFalse(missing.available());
        assertTrue(missing.status().contains("FrameDeliveryProbe.dll"));
    }

    @Test void offAndUnsupportedPlatformsSkipRuntimeDiscovery() {
        props.setProperty("mcvulkanrt.frameGeneration", "false");
        var off = FrameGenerationRuntime.resolve(props, () -> fail("FG disabled"));
        assertFalse(off.requested());
        assertFalse(off.available());
        props.remove("mcvulkanrt.frameGeneration");
        props.setProperty("os.arch", "aarch64");
        assertFalse(FrameGenerationRuntime.resolve(props, () -> fail("unsupported CPU")).available());
        props.setProperty("os.arch", "amd64");
        props.setProperty("os.name", "Linux");
        assertFalse(FrameGenerationRuntime.resolve(props, () -> fail("unsupported OS")).available());
    }
}
