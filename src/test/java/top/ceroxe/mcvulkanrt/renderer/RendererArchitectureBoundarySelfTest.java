package top.ceroxe.mcvulkanrt.renderer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger;

/** Static dependency-direction checks for the renderer architecture. */
public final class RendererArchitectureBoundarySelfTest {
    private RendererArchitectureBoundarySelfTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = repositoryRoot();
        assertAbsent(root, "RendererObservationPort");
        assertAbsent(root, "MCVulkanRT.observation()");
        assertAbsent(root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt"),
                "RtFrameTraceContext");
        assertAbsent(root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover"),
                "public final class RtTakeoverTimeline");
        assertAbsent(root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover"),
                "public final class RtSceneCausalityRecorder");
        assertAbsent(root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover"),
                "public final class RtFirstFrontCausalityRecorder");
        assertNoPublicationThreadLocal(root);
        assertNoRtTakeoverImports(root);
        assertNoRtDiagnosticsImplementationImports(root);
        assertNativeOwnershipBoundary(root);
        assertTextureTelemetryCompositionBoundary(root);
        assertSuccessorLedgerBoundary(root);
        assertSuccessorWriteOwnershipBoundary(root);
        assertCommittedFrontWriteOwnershipBoundary(root);
        assertForegroundWorkContractBoundary(root);
        System.out.println("RendererArchitectureBoundarySelfTest passed");
    }

    private static void assertAbsent(Path root, String forbidden) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(RendererArchitectureBoundarySelfTest::isScannableSource).toList()) {
                if (file.getFileName().toString().equals("RendererArchitectureBoundarySelfTest.java")) {
                    continue;
                }
                if (isBuildArtifact(file)) {
                    continue;
                }
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains(forbidden)) {
                    throw new AssertionError("forbidden architecture symbol '" + forbidden + "' in " + file);
                }
            }
        }
    }

    private static void assertNoPublicationThreadLocal(Path root) throws IOException {
        Path publication = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtScenePublication.java"
        );
        String text = Files.readString(publication, StandardCharsets.UTF_8);
        if (text.contains("RtFrameTraceContext") || text.contains("ThreadLocal")) {
            throw new AssertionError("scene publication must not recover causality from thread-local state");
        }
    }

    private static void assertNoRtTakeoverImports(Path root) throws IOException {
        Path rtRoot = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt");
        try (Stream<Path> files = Files.walk(rtRoot)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line.startsWith("import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.")) {
                        throw new AssertionError("RT layer imports orchestration diagnostics: " + file);
                    }
                }
            }
        }
    }

    private static void assertNoRtDiagnosticsImplementationImports(Path root) throws IOException {
        Path rtRoot = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt");
        List<String> forbidden = List.of(
                "import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;",
                "import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;",
                "import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;",
                "import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;"
        );
        try (Stream<Path> files = Files.walk(rtRoot)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                for (String implementationImport : forbidden) {
                    if (text.contains(implementationImport)) {
                        throw new AssertionError(
                                "RT layer imports diagnostics implementation '"
                                        + implementationImport + "' in " + file
                        );
                    }
                }
            }
        }
    }

    private static void assertNativeOwnershipBoundary(Path root) throws IOException {
        assertSourceOmits(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/runtime/RtCore.java"),
                "final class NativeTerrainOwnership"
        );
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/NativeTerrainOwnership.java"),
                "public final class NativeTerrainOwnership"
        );
    }

    private static void assertTextureTelemetryCompositionBoundary(Path root) throws IOException {
        assertSourceOmits(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererCore.java"),
                "installMaterialTelemetry"
        );
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/MCVulkanRT.java"),
                "RtTextureCatalog.installMaterialTelemetry"
        );
    }

    private static void assertSuccessorLedgerBoundary(Path root) throws Exception {
        if (RendererQueryPort.class.getDeclaredMethod("successorWorkLedger").getReturnType()
                != RtSuccessorWorkLedger.class) {
            throw new AssertionError("renderer query port must expose the typed successor work ledger");
        }
        if (!RtSuccessorWorkLedger.class.isRecord()) {
            throw new AssertionError("successor work ledger must remain an immutable record");
        }
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtForegroundSectionEpoch.java"),
                "public synchronized RtSuccessorWorkLedger successorWorkLedger()"
        );
    }

    private static void assertSuccessorWriteOwnershipBoundary(Path root) throws IOException {
        Path epoch = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtForegroundSectionEpoch.java"
        );
        Path owner = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtSuccessorWorkState.java"
        );
        for (String forbiddenField : List.of(
                "private PackedSectionMembership successorGenerationSectionKeys",
                "private PackedSectionMembership successorPresentationSectionKeys",
                "private PackedSectionMembership resolvedEmptySuccessorSectionKeys",
                "private boolean successorTopologyResolved",
                "private long settledSuccessorAuthorityViewRevision"
        )) {
            assertSourceOmits(epoch, forbiddenField);
        }
        for (String ownedTransition : List.of(
                "CaptureResult capture(",
                "boolean refreshTopology(",
                "void observeTopologyChanges(",
                "void removeExplicitSections(",
                "void commitEligibleSuccessor()",
                "void reset()"
        )) {
            assertSourceContains(owner, ownedTransition);
        }
    }

    private static void assertCommittedFrontWriteOwnershipBoundary(Path root) throws IOException {
        Path epoch = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtForegroundSectionEpoch.java"
        );
        Path owner = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtCommittedFrontState.java"
        );
        for (String forbiddenField : List.of(
                "private PackedSectionMembership committedFrontSectionKeys",
                "private Map<SectionKey, Long> committedFrontSectionContentRevisions",
                "private long committedFrontViewRevision",
                "private Set<SectionKey> invalidatedSectionKeys",
                "private RtCommittedFrontValidation validation"
        )) {
            assertSourceOmits(epoch, forbiddenField);
        }
        for (String ownedTransition : List.of(
                "void publishInvalidatedSections(",
                "void publishValidation(",
                "void replace(",
                "void publishPresented(",
                "void reset()"
        )) {
            assertSourceContains(owner, ownedTransition);
        }
    }

    private static void assertForegroundWorkContractBoundary(Path root) throws Exception {
        if (Class.forName("top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore")
                .getDeclaredMethod("acceptForegroundWork", RendererForegroundWork.class)
                .getReturnType() != void.class) {
            throw new AssertionError("RT core foreground work boundary must consume the typed contract");
        }
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererCore.java"),
                "rtCore.acceptForegroundWork(new RendererForegroundWork("
        );
        Path blas = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasCache.java"
        );
        assertSourceContains(blas, "private RendererForegroundWork foregroundWork");
        assertSourceContains(blas, "requiredSections != authoritativeForegroundSectionKeys");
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

    private static boolean isBuildArtifact(Path path) {
        String normalized = path.toString().replace('\\', '/');
        return normalized.contains("/build/") || normalized.contains("/.gradle/");
    }

    private static boolean isScannableSource(Path path) {
        if (!Files.isRegularFile(path) || isBuildArtifact(path)) {
            return false;
        }
        String name = path.getFileName().toString();
        return name.endsWith(".java") || name.endsWith(".gradle") || name.endsWith(".gradle.kts");
    }

    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        if (Files.exists(current.resolve("settings.gradle")) || Files.exists(current.resolve("settings.gradle.kts"))) {
            return current;
        }
        throw new IllegalStateException("repository root is not the current working directory: " + current);
    }
}
