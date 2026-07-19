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
        assertPublicationStateBoundary(root);
        assertPendingSceneWorkBoundary(root);
        assertSourcePreparationBoundary(root);
        assertPipelineFrameSlotBoundary(root);
        assertMaterialUploadPlannerBoundary(root);
        assertDynamicDispatchPolicyBoundary(root);
        assertSectionBlasOwnershipBoundaries(root);
        assertDeviceContextOwnershipBoundaries(root);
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

    private static void assertPublicationStateBoundary(Path root) throws IOException {
        Path renderer = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererCore.java");
        Path owner = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererPublicationState.java");
        assertSourceOmits(renderer, "new AtomicLong()");
        assertSourceContains(owner, "AtomicReference<RendererViewState>");
        assertSourceContains(owner, "nextRendererViewRevision()");
        assertSourceContains(owner, "publishRasterSectionObservation(");
    }

    private static void assertPendingSceneWorkBoundary(Path root) throws IOException {
        Path loop = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererUpdateLoop.java");
        Path owner = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererPendingSceneWork.java");
        assertSourceContains(loop, "private final RendererPendingSceneWork pendingSceneWork");
        assertSourceContains(owner, "private final LinkedHashMap<SectionKey, PendingSnapshot> pendingSnapshots");
        assertSourceContains(owner, "private List<SectionKey> selectPendingSnapshotKeys(");
        assertSourceOmits(loop, "private final LinkedHashMap<SectionKey, PendingSnapshot>");
    }

    private static void assertSourcePreparationBoundary(Path root) throws IOException {
        Path epoch = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtForegroundSectionEpoch.java"
        );
        Path frontier = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/RtSourcePreparationFrontier.java"
        );
        assertSourceOmits(epoch, "class SourcePreparationFrontier");
        assertSourceContains(epoch, "private final RtSourcePreparationFrontier sourcePreparationFrontier");
        assertSourceContains(frontier, "List<SectionKey> select(");
        assertSourceContains(frontier, "private final ArrayList<SectionKey> ringCandidates");
    }

    private static void assertPipelineFrameSlotBoundary(Path root) throws IOException {
        Path pipeline = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtRayTracingPipeline.java"
        );
        Path owner = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtPipelineFrameSlot.java"
        );
        assertSourceOmits(pipeline, "private static final class FrameSlot implements AutoCloseable");
        assertSourceContains(pipeline, "class FrameSlot extends RtPipelineFrameSlot");
        assertSourceContains(owner, "class RtPipelineFrameSlot implements AutoCloseable");
        assertSourceContains(owner, "void commitDynamicSceneUpload()");
        assertSourceContains(pipeline, "return RtParticleTilePlanner.build(scene, frameState, particleCount)");
        assertSourceOmits(pipeline, "class ParticleTileScratch");
        assertSourceOmits(pipeline, "record ParticleTileUploadIndex");
        assertSourceOmits(pipeline, "interface ParticleTileMetrics");
        Path tilePlanner = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtParticleTilePlanner.java"
        );
        assertSourceContains(tilePlanner, "final class RtParticleTilePlanner");
        assertSourceContains(tilePlanner, "static final class Scratch");
        assertSourceContains(tilePlanner, "record UploadIndex(");
        assertSourceOmits(pipeline, "particleTileWindowSamples");
        Path tileTelemetry = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtParticleTileTelemetry.java"
        );
        assertSourceContains(tileTelemetry, "final class RtParticleTileTelemetry");
        assertSourceContains(tileTelemetry, "private final RtBuildTelemetrySink telemetry");
        assertSourceOmits(pipeline, "class DynamicSceneRangeDiffLedger");
        assertSourceOmits(pipeline, "record DynamicSceneRange(");
        Path uploadTelemetry = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/pipeline/RtDynamicSceneUploadTelemetry.java"
        );
        assertSourceContains(uploadTelemetry, "final class RtDynamicSceneUploadTelemetry");
        assertSourceContains(uploadTelemetry, "private final RtBuildTelemetrySink telemetry");
        assertSourceContains(uploadTelemetry, "record Range(");
    }

    private static void assertMaterialUploadPlannerBoundary(Path root) throws IOException {
        Path table = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/material/RtSceneMaterialTable.java"
        );
        Path planner = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/material/RtMaterialDirtyUploadPlan.java"
        );
        assertSourceOmits(table, "private static final class DirtyUploadPlan");
        assertSourceContains(planner, "final class RtMaterialDirtyUploadPlan");
        assertSourceContains(planner, "record CopyRange(");
    }

    private static void assertDynamicDispatchPolicyBoundary(Path root) throws IOException {
        Path device = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/VulkanRtDeviceContext.java"
        );
        Path policy = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtDynamicSceneDispatchPolicy.java"
        );
        assertSourceContains(device, "return RtDynamicSceneDispatchPolicy.blockReason(");
        assertSourceContains(policy, "static String blockReason(");
        assertSourceContains(policy, "if (!hasBoundDynamicLane)");
    }

    private static void assertSectionBlasOwnershipBoundaries(Path root) throws IOException {
        Path cache = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasCache.java"
        );
        Path retirement = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasRetirementQueue.java"
        );
        Path admission = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasAdmissionPlanner.java"
        );
        assertSourceContains(cache, "private final RtSectionBlasRetirementQueue retirementQueue");
        assertSourceOmits(cache, "private final List<RetiredSectionBlas>");
        assertSourceContains(retirement, "RuntimeException closeAllCollecting(");
        assertSourceContains(retirement, "void releaseThrough(");
        assertSourceContains(admission, "static int effectiveSubmissionWindow(");
        assertSourceContains(cache, "return RtSectionBlasAdmissionPlanner.backgroundCapacity(capacity)");
        assertSourceContains(cache, "class MaterialReuseCache extends RtSectionMaterialReuseCache");
        assertSourceContains(cache, "class NativeTerrainOwnershipCache extends RtNativeTerrainOwnershipCache");
        assertSourceContains(cache, "class PendingBuildOwnership extends RtPendingBlasBuildOwnership");
        assertSourceContains(cache, "private final RtSectionBlasTelemetry telemetry");
        assertSourceOmits(cache, "private final class EnqueueTiming");
        assertSourceOmits(cache, "private final class FrameBudgetTiming");
        assertSourceOmits(cache, "class FirstFrontBlasFlightRecorder");
        assertSourceContains(cache, "private final RtFirstFrontBlasFlightRecorder firstFrontFlightRecorder");
        assertSourceContains(
                root.resolve(
                        "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                                + "RtFirstFrontBlasFlightRecorder.java"
                ),
                "final class RtFirstFrontBlasFlightRecorder"
        );
        assertSourceContains(
                root.resolve(
                        "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasTelemetry.java"
                ),
                "final class RtSectionBlasTelemetry"
        );
        assertSourceContains(
                root.resolve(
                        "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionMaterialReuseCache.java"
                ),
                "private final Long2ObjectOpenHashMap"
        );
        assertSourceContains(
                root.resolve(
                        "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtNativeTerrainOwnershipCache.java"
                ),
                "private NativeTerrainOwnership snapshot"
        );
    }

    private static void assertDeviceContextOwnershipBoundaries(Path root) throws IOException {
        Path device = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/VulkanRtDeviceContext.java"
        );
        Path interop = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtExternalInteropProbeOrchestrator.java"
        );
        assertSourceOmits(device, "private record PendingWorldSceneBind(");
        assertSourceOmits(device, "private record PendingMaterialOnlyBind(");
        assertSourceOmits(device, "private record PendingDynamicTlasBind(");
        assertSourceOmits(device, "private record DeferredWorldSceneBind(");
        assertSourceContains(device, "private final RtSceneBindState sceneBindState");
        assertSourceOmits(device, "private PendingWorldSceneBind pendingWorldSceneBind");
        assertSourceOmits(device, "private PendingMaterialOnlyBind pendingMaterialOnlyBind");
        assertSourceOmits(device, "private PendingDynamicTlasBind pendingDynamicTlasBind");
        assertSourceOmits(device, "private DeferredWorldSceneBind deferredWorldSceneBind");
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtSceneBindState.java"),
                "PendingWorldSceneBind replacePendingWorld("
        );
        assertSourceContains(device, "return RtExternalInteropProbeOrchestrator.probeMemory(");
        assertSourceContains(device, "return RtExternalInteropProbeOrchestrator.probeSemaphore(");
        assertSourceContains(interop, "finally {");
        assertSourceContains(interop, "exportedImage.close()");
        assertSourceContains(interop, "exportedSemaphore.close()");
        assertSourceOmits(device, "private static List<String> requiredDeviceExtensions(");
        assertSourceOmits(device, "private static boolean hardwareRtReady(");
        assertSourceOmits(device, "private record FeatureFlags(");
        Path capabilities = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtVulkanDeviceCapabilities.java"
        );
        assertSourceContains(capabilities, "final class RtVulkanDeviceCapabilities");
        assertSourceContains(capabilities, "static List<String> requiredDeviceExtensions(");
        assertSourceContains(capabilities, "static boolean hardwareRtReady(");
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
