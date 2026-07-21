package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Static architecture gate for the extracted renderer-core module.
 *
 * <p>The former test asserted individual files under the Fabric source tree. That made the test
 * protect the old coupling rather than the actual module boundary. This gate instead verifies the
 * invariant that matters: a host may depend on the core, while core cannot depend on the host.</p>
 */
public final class RendererArchitectureBoundarySelfTest {
    private static final List<String> FORBIDDEN_CORE_IMPORTS = List.of(
            "import net.minecraft.",
            "import com.mojang.",
            "import net.fabricmc.",
            "import top.ceroxe.mcvulkanrt.MCVulkanRT;",
            "import top.ceroxe.mcvulkanrt.bridge.",
            "import top.ceroxe.mcvulkanrt.mixin."
    );

    private RendererArchitectureBoundarySelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = repositoryRoot();
        Path core = root.resolve("renderer-core");
        assertExists(core.resolve("build.gradle"));
        assertExists(core.resolve("src/main/java"));
        assertCoreHasNoHostImports(core);
        assertCoreHasNoHostPackages(core);
        assertPublicRendererContract(root);
        assertInternalVulkanRuntimeOwner(core);
        assertIndependentDeviceOwnership(core);
        assertNoDirectHostPresentation(core);
        assertHostEmbedsCore(root);
        assertHostPresentationIsAnOuterBridge(root);
        assertRemovedGlobalMinecraftMesherSwitch(root);
        System.out.println("RendererArchitectureBoundarySelfTest passed");
    }

    private static void assertCoreHasNoHostImports(Path core) throws IOException {
        forEachJavaSource(core.resolve("src"), file -> {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                for (String forbidden : FORBIDDEN_CORE_IMPORTS) {
                    if (line.contains(forbidden)) {
                        throw new AssertionError("renderer-core imports host API '" + forbidden + "' in " + file);
                    }
                }
            }
        });
    }

    private static void assertCoreHasNoHostPackages(Path core) throws IOException {
        try (Stream<Path> files = Files.walk(core.resolve("src"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String normalized = core.relativize(file).toString().replace('\\', '/');
                if (normalized.contains("/bridge/")
                        || normalized.contains("/mixin/")
                        || normalized.contains("/oracle/")) {
                    throw new AssertionError("renderer-core contains a host package: " + file);
                }
            }
        }
    }

    private static void assertPublicRendererContract(Path root) throws IOException {
        Path contract = root.resolve(
                "renderer-api/src/main/java/top/ceroxe/mcvulkanrt/renderer/api/RayTracingRenderer.java"
        );
        assertSourceContains(contract, "public interface RayTracingRenderer extends AutoCloseable");
        assertSourceContains(contract, "FrameSubmissionResult submit(RenderFrameRequest request)");
        assertSourceContains(contract, "GpuFrameLease acquireLatestFrame()");
        assertSourceOmits(contract, "RenderTarget");
        assertSourceOmits(contract, "CommandEncoder");
        assertSourceOmits(contract, "Minecraft");
    }

    private static void assertInternalVulkanRuntimeOwner(Path core) throws IOException {
        Path runtime = core.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/backend/vulkan/VulkanRendererRuntime.java"
        );
        assertSourceContains(runtime, "final class VulkanRendererRuntime implements AutoCloseable");
        assertSourceOmits(runtime, "public final class VulkanRendererRuntime");
        assertSourceContains(runtime, "static VulkanRendererRuntime open()");
        assertSourceContains(runtime, "public GpuFrame exportLatestGpuFrame()");

        Path host = core.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/backend/vulkan/VulkanRendererHost.java"
        );
        assertSourceContains(host, "final class VulkanRendererHost implements RayTracingRenderer");
        assertSourceOmits(host, "public final class VulkanRendererHost");
    }

    private static void assertIndependentDeviceOwnership(Path core) throws IOException {
        Path device = core.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/VulkanRtDeviceContext.java"
        );
        assertSourceContains(device, "Opens a renderer-owned Vulkan instance, logical device, queues, allocator");
        assertSourceContains(device, "return openIndependentUnsafe(capability, parentScope, diagnostics);");
        assertSourceOmits(device, "MinecraftVulkanDeviceRegistry");
    }

    private static void assertNoDirectHostPresentation(Path core) throws IOException {
        Path rtCore = core.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/runtime/RtCore.java"
        );
        Path pipeline = core.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtRayTracingPipeline.java"
        );
        for (String forbidden : List.of(
                "presentToMinecraftVulkanTarget",
                "deferMinecraftVulkanPresentation",
                "discardDeferredMinecraftVulkanPresentation",
                "DirectCopySource"
        )) {
            assertSourceOmits(rtCore, forbidden);
            assertSourceOmits(pipeline, forbidden);
        }
    }

    private static void assertHostEmbedsCore(Path root) throws IOException {
        Path build = root.resolve("build.gradle");
        assertSourceContains(build, "implementation project(':renderer-core')");
        assertSourceContains(build, "include project(':renderer-core')");
    }

    private static void assertHostPresentationIsAnOuterBridge(Path root) throws IOException {
        Path controller = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererPresentationController.java"
        );
        assertSourceContains(controller, "presentationBridge.present(");
        assertSourceOmits(controller, "rtCore.presentToMinecraftVulkanTarget");
        assertSourceOmits(controller, "rtCore.deferMinecraftVulkanPresentation");
        assertSourceOmits(controller, "rtCore.discardDeferredMinecraftVulkanPresentation");
    }

    private static void assertRemovedGlobalMinecraftMesherSwitch(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root.resolve("src"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("RendererArchitectureBoundarySelfTest.java")) {
                    continue;
                }
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("enableMinecraftFluidOcclusionShapes")) {
                    throw new AssertionError("host-specific mesher switch survived extraction: " + file);
                }
            }
        }
    }

    private static void forEachJavaSource(Path root, CheckedPathConsumer consumer) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                consumer.accept(file);
            }
        }
    }

    private static void assertExists(Path path) {
        if (!Files.exists(path)) {
            throw new AssertionError("required architecture path is missing: " + path);
        }
    }

    private static void assertSourceContains(Path file, String required) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (!text.contains(required)) {
            throw new AssertionError("required architecture symbol '" + required + "' is missing from " + file);
        }
    }

    private static void assertSourceOmits(Path file, String forbidden) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.contains(forbidden)) {
            throw new AssertionError("forbidden architecture symbol '" + forbidden + "' in " + file);
        }
    }

    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (Files.exists(current.resolve("settings.gradle")) || Files.exists(current.resolve("settings.gradle.kts"))) {
            return current;
        }
        throw new IllegalStateException("repository root is not the current working directory: " + current);
    }

    @FunctionalInterface
    private interface CheckedPathConsumer {
        void accept(Path path) throws IOException;
    }
}
