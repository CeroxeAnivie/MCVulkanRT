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
        assertRendererCoreOwnershipBoundaries(root);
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
        assertActiveViewAssemblyBoundary(root);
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
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererForegroundCoordinator.java"),
                "rtCore.acceptForegroundWork(new RendererForegroundWork("
        );
        Path blas = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasCache.java"
        );
        Path foregroundState = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionForegroundState.java"
        );
        Path foregroundLedger = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionForegroundBuildLedger.java"
        );
        assertSourceContains(blas, "private final RtSectionForegroundState foregroundState");
        assertSourceContains(blas, "private final RtSectionForegroundBuildLedger foregroundBuildLedger");
        assertSourceOmits(blas, "private RendererForegroundWork foregroundWork");
        assertSourceOmits(blas, "private RendererViewState viewState");
        assertSourceOmits(blas, "private Set<SectionKey> retainedPresentationSectionKeys");
        assertSourceOmits(blas, "private PackedSectionMembership authoritativeForegroundSectionKeys");
        assertSourceContains(foregroundState, "final class RtSectionForegroundState");
        assertSourceContains(foregroundState, "Transition accept(RendererForegroundWork candidate)");
        assertSourceContains(foregroundState, "long authorityRevision()");
        assertSourceOmits(foregroundState, "RtSectionBlasCache.this");
        assertSourceOmits(foregroundState, "VkDevice");
        assertSourceOmits(foregroundState, "RtPendingBlasBuildQueue");
        assertSourceContains(foregroundLedger, "private final Set<SectionKey> required");
        assertSourceContains(foregroundLedger, "private final ArrayDeque<SectionKey> recovery");
        assertSourceContains(foregroundLedger, "void reconcile(PackedSectionMembership authoritative");
        assertSourceOmits(foregroundLedger, "RtSectionBlasCache.this");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionForegroundState"
        );
    }

    private static void assertPublicationStateBoundary(Path root) throws IOException {
        Path renderer = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererCore.java");
        Path owner = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/RendererPublicationState.java");
        assertSourceOmits(renderer, "new AtomicLong()");
        assertSourceContains(owner, "AtomicReference<RendererViewState>");
        assertSourceContains(owner, "nextRendererViewRevision()");
        assertSourceContains(owner, "publishRasterSectionObservation(");
    }

    private static void assertRendererCoreOwnershipBoundaries(Path root) throws IOException {
        Path rendererRoot = root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer");
        Path core = rendererRoot.resolve("RendererCore.java");
        Path capability = rendererRoot.resolve("RendererCapabilityLifecycle.java");
        Path foreground = rendererRoot.resolve("RendererForegroundCoordinator.java");
        Path presentation = rendererRoot.resolve("RendererPresentationController.java");
        Path presentationOwnership = rendererRoot.resolve("RendererPresentationOwnership.java");
        Path diagnostics = rendererRoot.resolve("RendererRuntimeDiagnostics.java");
        Path observations = rendererRoot.resolve("RendererObservationController.java");

        assertSourceOmits(core, "new AtomicLong(");
        assertSourceOmits(core, "new AtomicBoolean(");
        assertSourceOmits(core, "rtMeshBackfillSubmitted");
        assertSourceOmits(core, "currentWorldRenderReplacementFrames");
        assertSourceOmits(core, "probeThread");
        assertSourceContains(core, "private final RendererCapabilityLifecycle capabilityLifecycle");
        assertSourceContains(core, "private final RendererForegroundCoordinator foregroundCoordinator");
        assertSourceContains(core, "private final RendererPresentationController presentationController");
        assertSourceContains(core, "private final RendererRuntimeDiagnostics runtimeDiagnostics");
        assertSourceContains(core, "private final RendererObservationController observationController");

        for (Path owner : List.of(capability, foreground, presentation, presentationOwnership, diagnostics, observations)) {
            assertSourceOmits(owner, "RendererCore");
        }
        assertSourceContains(presentationOwnership, "void recordAcceptedFrame()");
        assertSourceContains(presentationOwnership, "boolean hasCommittedFrame()");
        assertSourceContains(presentation, "ownership.recordAcceptedFrame()");
        assertSourceOmits(presentation, "currentWorldAcceptedFrames = new AtomicLong");
        assertSourceContains(foreground, "private final Set<SectionKey> submittedBackfillSections");
        assertSourceContains(diagnostics, "implements RendererDiagnosticsPort");
        assertSourceContains(diagnostics, "return publisher.publish(this::capture)");
        assertSourceOmits(diagnostics, "publisher.snapshot(this::capture)");
        assertSourceOmits(diagnostics, "void publish()");
        assertSourceContains(observations, "final class RendererObservationController");
        assertSourceContains(
                root.resolve("src/main/java/top/ceroxe/mcvulkanrt/renderer/orchestration/takeover/MinecraftRenderFrameTiming.java"),
                "MCVulkanRT.rendererQueries().hasCommittedRenderReplacementFrame()"
        );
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

    private static void assertSectionBlasOwnershipBoundaries(Path root) throws Exception {
        Path cache = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasCache.java"
        );
        Path retirement = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasRetirementQueue.java"
        );
        Path admission = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasAdmissionPlanner.java"
        );
        Path lifecycleRecorder = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionBlasLifecycleFlightRecorder.java"
        );
        Path configuration = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasConfiguration.java"
        );
        Path adaptiveBudget = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtAdaptiveBuildBudget.java"
        );
        Path revisionState = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionSceneRevisionState.java"
        );
        assertSourceContains(cache, "private final RtSectionBlasConfiguration configuration");
        assertSourceContains(cache, "private final RtAdaptiveBuildBudget adaptiveBuildBudget");
        assertSourceContains(configuration, "record RtSectionBlasConfiguration(");
        assertSourceContains(configuration, "static RtSectionBlasConfiguration fromSystemProperties()");
        assertSourceContains(configuration, "RtAdaptiveBuildBudget adaptiveBuildBudget()");
        assertSourceOmits(configuration, "RtSectionBlasCache.AdaptiveBuildBudget");
        assertSourceOmits(cache, "positiveIntProperty(");
        assertSourceOmits(cache, "mcvulkanrt.rt.sectionBlas.maxBuildsPerFrame");
        assertSourceContains(adaptiveBudget, "public class RtAdaptiveBuildBudget");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasConfiguration"
        );
        assertSourceContains(cache, "private final RtSectionSceneRevisionState revisions");
        assertSourceOmits(cache, "private long geometryRevision");
        assertSourceOmits(cache, "private long sceneRevision");
        assertSourceContains(revisionState, "final class RtSectionSceneRevisionState");
        assertSourceContains(revisionState, "long nextGeometry()");
        assertSourceContains(revisionState, "void commitGeometry(long expectedNext)");
        assertSourceContains(revisionState, "Math.incrementExact");
        assertSourceOmits(revisionState, "RtSectionBlasCache.this");
        assertSourceOmits(revisionState, "VkDevice");
        assertSourceOmits(revisionState, "RtPendingBlasBuildQueue");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionSceneRevisionState"
        );
        assertSourceContains(cache, "private final RtSectionBlasRetirementQueue retirementQueue");
        Path residentStore = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasResidentStore.java"
        );
        assertSourceContains(cache, "private final RtSectionBlasResidentStore residentStore");
        assertSourceOmits(cache, "Map<SectionKey, RtAccelerationStructure> sections");
        assertSourceOmits(cache, "Map<SectionKey, Integer> sectionTriangleCounts");
        assertSourceOmits(cache, "Map<SectionKey, Long> sectionBlasStorageBytes");
        assertSourceContains(residentStore, "final class RtSectionBlasResidentStore");
        assertSourceContains(residentStore, "Install prepareInstall(");
        assertSourceContains(residentStore, "void publish(Install install)");
        assertSourceContains(residentStore, "MaterialUpdate prepareMaterialUpdate(");
        assertSourceContains(residentStore, "void publishMaterialUpdate(MaterialUpdate update)");
        assertSourceContains(residentStore, "Removal remove(SectionKey key)");
        assertSourceContains(residentStore, "void clearAfterExternalRelease()");
        assertSourceOmits(residentStore, "RtSectionBlasCache.this");
        assertSourceOmits(residentStore, "RtCommandContext");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasResidentStore"
        );
        Path deferredEmptyState = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtDeferredEmptySectionState.java"
        );
        assertSourceContains(cache, "private final RtDeferredEmptySectionState deferredEmptySections");
        assertSourceOmits(cache, "Set<SectionKey> deferredEmptySectionRemovals");
        assertSourceContains(deferredEmptyState, "final class RtDeferredEmptySectionState");
        assertSourceContains(deferredEmptyState, "List<SectionKey> releaseUnretained(");
        assertSourceContains(deferredEmptyState, "static boolean shouldDefer(");
        assertSourceOmits(deferredEmptyState, "RtSectionBlasCache.this");
        assertSourceOmits(deferredEmptyState, "VkDevice");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDeferredEmptySectionState"
        );
        assertSourceOmits(cache, "private final List<RetiredSectionBlas>");
        assertSourceContains(retirement, "RuntimeException closeAllCollecting(");
        assertSourceContains(retirement, "void releaseThrough(");
        assertSourceContains(admission, "static int effectiveSubmissionWindow(");
        assertSourceContains(cache, "return RtSectionBlasAdmissionPlanner.backgroundCapacity(capacity)");
        assertSourceContains(cache, "class MaterialReuseCache extends RtSectionMaterialReuseCache");
        assertSourceContains(cache, "class NativeTerrainOwnershipCache extends RtNativeTerrainOwnershipCache");
        assertSourceContains(cache, "class PendingBuildOwnership extends RtPendingBlasBuildOwnership");
        assertSourceContains(cache, "private final RtSectionBlasTelemetry telemetry");
        assertSourceContains(cache, "private final RtSectionBlasStatistics statistics");
        assertSourceContains(lifecycleRecorder, "void recordPending(");
        assertSourceOmits(cache, "private void recordPendingBlasLifecycle(");
        assertSourceOmits(cache, "private void recordAppliedBlasLifecycle(");
        assertSourceOmits(cache, "private void recordRetiredBlasLifecycle(");
        assertSourceOmits(cache, "private final class EnqueueTiming");
        assertSourceOmits(cache, "private final class FrameBudgetTiming");
        assertSourceOmits(cache, "class PendingSectionBlasBuild");
        assertSourceOmits(cache, "List<RtPendingSectionBlasBuild> pendingAsyncBuilds");
        Path pendingBuild = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtPendingSectionBlasBuild.java"
        );
        assertSourceContains(pendingBuild, "final class RtPendingSectionBlasBuild implements AutoCloseable");
        assertSourceContains(pendingBuild, "private final RtAccelerationStructure.SectionBlasBuildSubmission");
        assertSourceContains(pendingBuild, "public void close()");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtPendingSectionBlasBuild"
        );
        assertSourceOmits(cache, "class PendingSectionBlasRecording");
        assertSourceOmits(cache, "List<RtPendingSectionBlasRecording> pendingAsyncRecordings");
        Path pendingRecording = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtPendingSectionBlasRecording.java"
        );
        Path buildBatch = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasBuildBatch.java"
        );
        Path buildMetadata = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasBuildMetadata.java"
        );
        assertSourceContains(
                pendingRecording,
                "final class RtPendingSectionBlasRecording implements AutoCloseable"
        );
        assertSourceContains(pendingRecording, "private Future<SubmittedBuild> future");
        assertSourceContains(pendingRecording, "private final RtSectionBlasBuildBatch batch");
        assertSourceOmits(pendingRecording, "private final Map<SectionKey, Long> contentRevisions");
        assertSourceOmits(pendingRecording, "private final Map<SectionKey, Integer> sourceFlags");
        assertSourceContains(pendingRecording, "public void close()");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtPendingSectionBlasRecording"
        );
        assertSourceContains(cache, "RtSectionBlasBuildBatch.capture(workItems, claimedMeshes)");
        assertSourceOmits(cache, "capturedContentRevisions(");
        assertSourceOmits(cache, "capturedCausalities(");
        assertSourceOmits(cache, "capturedSourceFlags(");
        assertSourceOmits(cache, "capturedSourceMaterials(");
        assertSourceContains(buildBatch, "final class RtSectionBlasBuildBatch");
        assertSourceContains(buildBatch, "record Section(");
        assertSourceContains(buildBatch, "IdentityHashMap<SectionTriangleMesh");
        assertSourceOmits(buildBatch, "RtSectionBlasCache.this");
        assertSourceOmits(buildBatch, "VkDevice");
        assertSourceOmits(buildBatch, "RtAccelerationStructure");
        assertSourceContains(buildMetadata, "record RtSectionBlasBuildMetadata(");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasBuildBatch"
        );
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasBuildMetadata"
        );
        assertSourceOmits(cache, "private final RtAccelerationStructure.SectionBlasBuildSubmission");
        assertSourceOmits(cache, "private List<RtAccelerationStructure.SectionBlasBuildResult>");
        assertSourceOmits(cache, "class FirstFrontBlasFlightRecorder");
        assertSourceOmits(cache, "private final RtFirstFrontBlasFlightRecorder firstFrontFlightRecorder");
        assertSourceContains(cache, "private final RtFirstFrontBlasProgressTracker firstFrontProgress");
        Path firstFrontProgress = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtFirstFrontBlasProgressTracker.java"
        );
        assertSourceContains(firstFrontProgress, "final class RtFirstFrontBlasProgressTracker");
        assertSourceContains(firstFrontProgress, "private final RtFirstFrontBlasFlightRecorder flightRecorder");
        assertSourceContains(firstFrontProgress, "private final RtSectionCoverageProof activeCoverage");
        assertSourceOmits(firstFrontProgress, "RtSectionBlasCache.this");
        assertSourceOmits(firstFrontProgress, "VkDevice");
        assertSourceOmits(firstFrontProgress, "RtAccelerationStructure");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtFirstFrontBlasProgressTracker"
        );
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
        Path statistics = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasStatistics.java"
        );
        assertSourceContains(statistics, "final class RtSectionBlasStatistics");
        assertSourceContains(statistics, "void frameBudgetPass(");
        assertSourceContains(statistics, "String summary()");
        assertSourceOmits(statistics, "RtSectionBlasCache.this");
        assertSourceOmits(statistics, "VkDevice");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBlasStatistics"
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
        Path sourceStore = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionSourceStore.java"
        );
        Path terrainOwnershipPublisher = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionTerrainOwnershipPublisher.java"
        );
        assertSourceContains(cache, "private final RtSectionSourceStore sourceStore");
        assertSourceOmits(cache, "Map<SectionKey, RtSectionSourcePublication> sectionSourcePublications");
        assertSourceOmits(cache, "private long cachedSourceMeshBytes");
        assertSourceOmits(cache, "private int sourcePayloadCount");
        assertSourceContains(sourceStore, "final class RtSectionSourceStore");
        assertSourceContains(sourceStore, "private final Map<SectionKey, RtSectionSourcePublication> publications");
        assertSourceContains(sourceStore, "Collections.unmodifiableMap(publications)");
        assertSourceContains(sourceStore, "record Mutation(");
        assertSourceContains(sourceStore, "record TrimResult(");
        assertSourceContains(sourceStore, "RtSectionSourcePublication candidate =");
        assertSourceOmits(sourceStore, "RtSectionBlasCache.this");
        assertSourceOmits(sourceStore, "RtAccelerationStructure");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionSourceStore"
        );
        assertSourceContains(cache, "private final RtSectionTerrainOwnershipPublisher terrainOwnershipPublisher");
        assertSourceOmits(cache, "private final NativeTerrainOwnershipCache terrainOwnershipCache");
        assertSourceOmits(cache, "terrainOwnershipCache.freezeActive(");
        assertSourceContains(terrainOwnershipPublisher, "final class RtSectionTerrainOwnershipPublisher");
        assertSourceContains(terrainOwnershipPublisher, "private record RevisionVector(");
        assertSourceContains(terrainOwnershipPublisher, "lifecycleMemberships.active()");
        assertSourceOmits(terrainOwnershipPublisher, "RtSectionBlasCache.this");
        assertSourceOmits(terrainOwnershipPublisher, "VkDevice");
        assertSourceOmits(terrainOwnershipPublisher, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionTerrainOwnershipPublisher"
        );
    }

    private static void assertActiveViewAssemblyBoundary(Path root) throws Exception {
        Path cache = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBlasCache.java"
        );
        Path assembler = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionActiveViewAssembler.java"
        );
        assertSourceContains(cache, "private final RtSectionActiveViewAssembler activeViewAssembler");
        assertSourceOmits(cache, "private static final class ActiveViewSnapshot");
        assertSourceOmits(cache, "private record ActiveInstanceIdentity");
        assertSourceContains(assembler, "final class RtSectionActiveViewAssembler");
        assertSourceContains(assembler, "static final class Snapshot");
        assertSourceContains(assembler, "Assembly assemble(");
        assertSourceOmits(assembler, "RtSectionBlasCache.this");
        assertSourceOmits(assembler, "private final VkDevice");
        assertSourceOmits(assembler, "public List<");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionActiveViewAssembler"
        );
        Path materialPublication = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionMaterialPublicationState.java"
        );
        assertSourceContains(cache, "private final RtSectionMaterialPublicationState materials");
        assertSourceOmits(cache, "RtMaterialState<SectionKey> materialState");
        assertSourceOmits(cache, "RtMaterialState.Composer materialComposer");
        assertSourceOmits(cache, "private long materialRevision");
        assertSourceContains(materialPublication, "final class RtSectionMaterialPublicationState");
        assertSourceContains(materialPublication, "void submit(");
        assertSourceContains(materialPublication, "void clearAndAdvance()");
        assertSourceContains(materialPublication, "Composition compose(");
        assertSourceContains(assembler, "RtSectionMaterialPublicationState materialState");
        assertSourceOmits(materialPublication, "RtSectionBlasCache.this");
        assertSourceOmits(materialPublication, "VkDevice");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionMaterialPublicationState"
        );
        Path activeViewTelemetry = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionActiveViewTelemetry.java"
        );
        assertSourceContains(cache, "private final RtSectionActiveViewTelemetry activeViewTelemetry");
        assertSourceContains(activeViewTelemetry, "final class RtSectionActiveViewTelemetry");
        assertSourceContains(activeViewTelemetry, "boolean sampleDue()");
        assertSourceContains(activeViewTelemetry, "void publish(Sample sample)");
        assertSourceOmits(activeViewTelemetry, "RtSectionBlasCache.this");
        assertSourceOmits(activeViewTelemetry, "VkDevice");
        assertSourceOmits(activeViewTelemetry, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionActiveViewTelemetry"
        );
        Path activeViewCache = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionActiveViewCache.java"
        );
        assertSourceContains(cache, "private final RtSectionActiveViewCache activeViewCache");
        assertSourceOmits(cache, "private RtSectionActiveViewAssembler.Snapshot cachedActiveView");
        assertSourceOmits(cache, "private long cachedActiveViewGeometryRevision");
        assertSourceContains(activeViewCache, "final class RtSectionActiveViewCache");
        assertSourceContains(activeViewCache, "Refresh refresh(");
        assertSourceContains(activeViewCache, "void publishTopology(");
        assertSourceOmits(activeViewCache, "RtSectionBlasCache.this");
        assertSourceOmits(activeViewCache, "VkDevice");
        assertSourceOmits(activeViewCache, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionActiveViewCache"
        );
        Path lifecycleMemberships = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionLifecycleMembershipState.java"
        );
        assertSourceContains(
                cache,
                "private final RtSectionLifecycleMembershipState lifecycleMemberships"
        );
        assertSourceContains(lifecycleMemberships, "final class RtSectionLifecycleMembershipState");
        assertSourceContains(lifecycleMemberships, "void addActive(SectionKey key)");
        assertSourceOmits(lifecycleMemberships, "RtPendingSectionBlasRecording");
        assertSourceOmits(lifecycleMemberships, "RtPendingSectionBlasBuild");
        assertSourceOmits(lifecycleMemberships, "RtSectionBlasCache.this");
        assertSourceOmits(lifecycleMemberships, "VkDevice");
        assertSourceOmits(lifecycleMemberships, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionLifecycleMembershipState"
        );
        Path asyncBuildInventory = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionAsyncBuildInventory.java"
        );
        assertSourceContains(cache, "private final RtSectionAsyncBuildInventory asyncBuildInventory");
        assertSourceOmits(cache, "List<RtPendingSectionBlasBuild> pendingAsyncBuilds");
        assertSourceOmits(cache, "List<RtPendingSectionBlasRecording> pendingAsyncRecordings");
        assertSourceOmits(cache, "ThreadPoolExecutor asyncBuildSubmissionExecutor");
        assertSourceOmits(cache, "AtomicLong nextBuildSubmissionSequence");
        assertSourceContains(asyncBuildInventory, "final class RtSectionAsyncBuildInventory");
        assertSourceContains(asyncBuildInventory, "long allocateSequence()");
        assertSourceContains(asyncBuildInventory, "void promoteRecording(");
        assertSourceContains(asyncBuildInventory, "PackedSectionMembership recordingMembership()");
        assertSourceContains(asyncBuildInventory, "PackedSectionMembership gpuMembership()");
        assertSourceContains(asyncBuildInventory, "record Metrics(");
        assertSourceOmits(asyncBuildInventory, "RtSectionBlasCache.this");
        assertSourceOmits(asyncBuildInventory, "VkDevice");
        assertSourceOmits(asyncBuildInventory, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionAsyncBuildInventory"
        );
        Path buildPriorityState = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionBuildPriorityState.java"
        );
        assertSourceContains(cache, "private final RtSectionBuildPriorityState buildPriorityState");
        assertSourceOmits(cache, "Set<SectionKey> buildPrioritySectionKeys");
        assertSourceOmits(cache, "Set<SectionKey> interactiveBuildPrioritySectionKeys");
        assertSourceContains(buildPriorityState, "final class RtSectionBuildPriorityState");
        assertSourceContains(buildPriorityState, "void publishAuthority(");
        assertSourceContains(buildPriorityState, "void admitProvisional(");
        assertSourceOmits(buildPriorityState, "RtSectionBlasCache.this");
        assertSourceOmits(buildPriorityState, "RtPendingBlasBuildQueue");
        assertSourceOmits(buildPriorityState, "VkDevice");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBuildPriorityState"
        );
        Path buildIntents = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionBuildIntentState.java"
        );
        assertSourceContains(cache, "private final RtSectionBuildIntentState buildIntents");
        assertSourceOmits(cache, "Map<SectionKey, Long> desiredSectionContentRevisions");
        assertSourceOmits(cache, "Map<SectionKey, RendererFrameCausality> desiredSectionCausalities");
        assertSourceOmits(cache, "Map<SectionKey, Integer> desiredSectionSourceFlags");
        assertSourceContains(buildIntents, "final class RtSectionBuildIntentState");
        assertSourceContains(buildIntents, "record Intent(");
        assertSourceContains(buildIntents, "Intent publish(");
        assertSourceOmits(buildIntents, "RtSectionBlasCache.this");
        assertSourceOmits(buildIntents, "VkDevice");
        assertSourceOmits(buildIntents, "RtAccelerationStructure");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionBuildIntentState"
        );
        Path foregroundLedger = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/"
                        + "RtSectionForegroundBuildLedger.java"
        );
        assertSourceContains(cache, "private final RtSectionForegroundBuildLedger foregroundBuildLedger");
        assertSourceOmits(cache, "Set<SectionKey> requiredForegroundWork");
        assertSourceOmits(cache, "ArrayDeque<SectionKey> requiredForegroundRecoveryQueue");
        assertSourceContains(foregroundLedger, "final class RtSectionForegroundBuildLedger");
        assertSourceContains(foregroundLedger, "void reconcile(");
        assertSourceContains(foregroundLedger, "SectionKey pollRecoveryCandidate()");
        assertSourceOmits(foregroundLedger, "RtSectionBlasCache.this");
        assertSourceOmits(foregroundLedger, "RtPendingBlasBuildQueue");
        assertSourceOmits(foregroundLedger, "RtAccelerationStructure");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionForegroundBuildLedger"
        );
        Path activeContent = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtActiveSectionContentState.java"
        );
        assertSourceContains(cache, "private final RtActiveSectionContentState activeContentState");
        assertSourceOmits(cache, "Map<SectionKey, Long> activeSectionContentRevisions");
        assertSourceOmits(cache, "Map<SectionKey, RendererFrameCausality> activeSectionCausalities");
        assertSourceContains(activeContent, "final class RtActiveSectionContentState");
        assertSourceContains(activeContent, "record Publication(");
        assertSourceContains(activeContent, "void remove(SectionKey key)");
        assertSourceOmits(activeContent, "RtSectionBlasCache.this");
        assertSourceOmits(activeContent, "RtAccelerationStructure");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtActiveSectionContentState"
        );
        Path tlasInputCache = root.resolve(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtSectionTlasBuildInputCache.java"
        );
        assertSourceContains(cache, "private final RtSectionTlasBuildInputCache tlasBuildInputCache");
        assertSourceOmits(cache, "private TlasBuildInput cachedTlasBuildInput");
        assertSourceOmits(cache, "private long tlasBuildInputCacheHits");
        assertSourceContains(tlasInputCache, "final class RtSectionTlasBuildInputCache");
        assertSourceContains(tlasInputCache, "Lookup probe(Key key)");
        assertSourceContains(tlasInputCache, "void publish(Lookup lookup,");
        assertSourceContains(tlasInputCache, "static int compatibilityMissMask(");
        assertSourceOmits(tlasInputCache, "RtSectionBlasCache.this");
        assertSourceOmits(tlasInputCache, "VkDevice");
        assertSourceOmits(tlasInputCache, "RtFarFieldBlasCache");
        assertPackagePrivateOwner(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionTlasBuildInputCache"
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

    private static void assertPackagePrivateOwner(String className) throws ClassNotFoundException {
        Class<?> owner = Class.forName(className);
        int modifiers = owner.getModifiers();
        if (java.lang.reflect.Modifier.isPublic(modifiers)
                || java.lang.reflect.Modifier.isProtected(modifiers)
                || java.lang.reflect.Modifier.isPrivate(modifiers)) {
            throw new AssertionError("architecture owner must remain package-private: " + className);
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
