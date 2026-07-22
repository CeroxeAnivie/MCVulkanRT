package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Mechanical contract checks for the renderer's asynchronous causality chain.
 *
 * <p>This test is intentionally structural.  A smoke test can prove that one
 * workload eventually rendered, but it cannot prove that a future async
 * product still carries the identity of the submission which created it.
 * Reflection makes that missing edge fail at build time while keeping native
 * owners private and avoiding a second runtime diagnostics registry.</p>
 */
public final class RendererCausalityChainArchitectureSelfTest {
    private static final String FRAME_CAUSALITY =
            "top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality";

    private RendererCausalityChainArchitectureSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        assertSubmissionBoundaries();
        assertUnifiedChainIdentity();
        assertCausalityRecordComponents();
        assertPublicationMethodsCarryCausality();
        assertMembershipIdentityContracts();
        assertDebugQueryAndJfrIdentity();
        System.out.println("RendererCausalityChainArchitectureSelfTest passed");
    }

    private static void assertUnifiedChainIdentity() throws Exception {
        assertRecordHas(
                RendererChainIdentity.class.getName(),
                "traceId", "source", "frameSequence", "authorityRevision",
                "nativeOwnershipGeneration", "successorGeneration", "publicationGeneration",
                "descriptorGeneration", "worldTlasRevision", "materialRevision"
        );
        assertRecordHas(RendererFrameSubmission.class.getName(), "chainIdentity", "update");
        assertRecordHas(RendererFrameCausality.class.getName(), "chainIdentity");
        require(
                RendererFrameSubmission.class.getDeclaredMethod("chainIdentity").getReturnType()
                        == RendererChainIdentity.class,
                "renderer submission must expose the unified chain identity"
        );
        require(
                RendererFrameCausality.class.getDeclaredMethod("chainIdentity").getReturnType()
                        == RendererChainIdentity.class,
                "every downstream causality value must retain the unified chain identity"
        );
        require(
                Class.forName("top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership")
                        .getDeclaredMethod("ownershipGeneration").getReturnType() == long.class,
                "native terrain ownership must expose a scalar monotonic generation"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger",
                "successorGeneration"
        );
    }

    private static void assertSubmissionBoundaries() throws Exception {
        Class<?> submission = RendererFrameSubmission.class;
        Method causality = submission.getDeclaredMethod("causality");
        require(causality.getReturnType() == RendererFrameCausality.class,
                "RendererFrameSubmission.causality must return RendererFrameCausality");

        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore",
                "acceptFrameSubmission",
                RendererFrameSubmission.class
        );
        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.GuardedRtCore$NativeBackend",
                "acceptFrameSubmission",
                RendererFrameSubmission.class
        );
        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanRtDeviceContext",
                "acceptFrameSubmission",
                RendererFrameSubmission.class
        );
    }

    private static void assertCausalityRecordComponents() throws Exception {
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionTlasBuildInput",
                "sectionMembership", "sectionContentRevisions", "sectionCausalities"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtPendingFrameSubmission",
                "causality"
        );
        assertAnyMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtRayTracingPipeline",
                "dispatchFrameIfDue",
                RendererFrameCausality.class
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore$SharedFrameState",
                "causality"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore$SharedFrameImage",
                "causality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasBuildInput",
                "sectionMembership", "sectionContentRevisions", "sectionCausalities"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache$WorldTlasUpdate",
                "sectionKeys", "sectionContentRevisions", "sectionCausalities", "causality"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicTlasCache$Pending",
                "snapshot", "causality"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicTlasCache$Update",
                "instanceSnapshot", "causality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.device.RtScenePublication",
                "worldSectionKeys", "worldSectionContentRevisions", "worldSectionCausalities", "causality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache$QueuedAssetBuild",
                "causality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtPendingDynamicAssetBlasBuild",
                "causality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtDynamicBlasCache$AssetBlasEntry",
                "causality"
        );
    }

    private static void assertPublicationMethodsCarryCausality() throws Exception {
        Class<?> publication = Class.forName(
                "top.ceroxe.mcvulkanrt.renderer.rt.device.RtScenePublication"
        );
        for (Method method : publication.getDeclaredMethods()) {
            if (method.getReturnType() != publication
                    || method.getName().equals("bootstrap")) {
                continue;
            }
            boolean carriesCausality = Arrays.stream(method.getParameterTypes())
                    .anyMatch(type -> type == RendererFrameCausality.class);
            require(carriesCausality,
                    "publication API " + method.getName()
                            + " must carry RendererFrameCausality explicitly");
        }
    }

    private static void assertMembershipIdentityContracts() throws Exception {
        assertRecordIdentity(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtSectionTlasBuildInput",
                "sectionMembership", "sectionContentRevisions", "sectionCausalities"
        );
        assertFieldIdentity(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasBuildInput",
                "sectionMembership", "sectionContentRevisions", "sectionCausalities"
        );
        assertRecordIdentity(
                "top.ceroxe.mcvulkanrt.renderer.rt.acceleration.RtWorldTlasCache$WorldTlasUpdate",
                "sectionKeys", "sectionContentRevisions", "sectionCausalities"
        );
        assertSourceContains(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/device/RtScenePublication.java",
                "worldSectionCausalities.membership() != worldSectionKeys"
        );
        assertSourceContains(
                "src/main/java/top/ceroxe/mcvulkanrt/renderer/rt/acceleration/RtWorldTlasCache.java",
                "sectionCausalities.membership() != sectionKeys"
        );
    }

    private static void assertDebugQueryAndJfrIdentity() throws Exception {
        assertAnyMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder",
                "recordFrameCausality",
                RendererCausalityEvidence.class
        );
        assertAnyMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.RtCausalitySink",
                "frameCausality",
                RendererCausalityEvidence.class
        );
        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.RendererDiagnosticsPort",
                "sectionDebugState",
                Class.forName("top.ceroxe.mcvulkanrt.renderer.scene.SectionKey")
        );
        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.RendererDiagnosticsPort",
                "entityDebugState",
                long.class
        );
        assertMethodParameter(
                "top.ceroxe.mcvulkanrt.renderer.RendererDiagnosticsPort",
                "causalityTrace",
                long.class
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore$SectionGenerationState",
                "sectionKey", "desiredContentRevision", "activeContentRevision", "publishedContentRevision",
                "buildSequence", "queued", "recording", "gpuInFlight", "active", "bound", "published",
                "worldTlasRevision", "publicationGeneration", "frameProgress", "causality",
                "publishedCausality"
        );
        assertRecordHas(
                "top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore$DynamicEntityGenerationState",
                "entityId", "observedSceneRevision", "primitiveCount", "assetCount", "queuedAssetCount",
                "pendingAssetCount", "residentAssetCount", "newestAssetRevision", "dynamicBlasRevision",
                "boundDynamicTlasRevision", "published", "publishedPrimitiveCount",
                "publishedNewestAssetRevision", "publicationGeneration",
                "publishedDynamicTlasRevision", "publishedSceneRevision", "frameProgress", "causality",
                "publishedCausality"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder$RtCausalityEvent",
                "traceId", "submissionSource", "frameSequence", "sectionRevision", "geometryRevision",
                "materialRevision", "buildSequence", "blasGeneration", "tlasRevision",
                "publicationGeneration", "discardReason", "entityId", "assetRevision",
                "dynamicSceneRevision", "dynamicBlasRevision", "dynamicTlasRevision"
        );
        assertFields(
                "top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameTransactionExecutor$RendererFrameTransactionEvent",
                "authorityRevision", "nativeOwnershipGeneration", "successorGeneration",
                "admissionPublicationGeneration", "admissionDescriptorGeneration",
                "admissionWorldTlasRevision", "admissionMaterialRevision"
        );
    }

    private static void assertMethodParameter(String className, String methodName, Class<?> parameter)
            throws Exception {
        Class<?> type = Class.forName(className);
        type.getDeclaredMethod(methodName, parameter);
    }

    private static void assertAnyMethodParameter(String className, String methodName, Class<?> parameter)
            throws Exception {
        Class<?> type = Class.forName(className);
        boolean present = Arrays.stream(type.getDeclaredMethods())
                .filter(method -> method.getName().equals(methodName))
                .flatMap(method -> Arrays.stream(method.getParameterTypes()))
                .anyMatch(parameter::equals);
        require(present, className + '.' + methodName + " must carry " + parameter.getName());
    }

    private static void assertRecordHas(String className, String... names) throws Exception {
        Class<?> type = Class.forName(className);
        RecordComponent[] components = type.getRecordComponents();
        require(components != null, className + " must remain a record");
        List<String> actual = Arrays.stream(components).map(RecordComponent::getName).toList();
        for (String name : names) {
            require(actual.contains(name), className + " is missing record component " + name);
        }
    }

    private static void assertFields(String className, String... names) throws Exception {
        Class<?> type = Class.forName(className);
        for (String name : names) {
            require(Arrays.stream(type.getDeclaredFields()).anyMatch(field -> field.getName().equals(name)),
                    className + " is missing field " + name);
        }
    }

    private static void assertRecordIdentity(String className, String membership, String revisions, String causalities)
            throws Exception {
        Class<?> type = Class.forName(className);
        RecordComponent[] components = Objects.requireNonNull(type.getRecordComponents(), className);
        Class<?> membershipType = componentType(components, membership);
        Class<?> revisionsType = componentType(components, revisions);
        Class<?> causalitiesType = componentType(components, causalities);
        require(membershipType.getName().endsWith("PackedSectionMembership"),
                className + " membership must be PackedSectionMembership");
        require(revisionsType.getName().endsWith("SectionRevisionSnapshot"),
                className + " revisions must be SectionRevisionSnapshot");
        require(causalitiesType.getName().endsWith("SectionCausalitySnapshot"),
                className + " causalities must be SectionCausalitySnapshot");
    }

    private static void assertFieldIdentity(String className, String membership, String revisions, String causalities)
            throws Exception {
        Class<?> type = Class.forName(className);
        require(type.getDeclaredField(membership).getType().getName().endsWith("PackedSectionMembership"),
                className + " membership must be PackedSectionMembership");
        require(type.getDeclaredField(revisions).getType().getName().endsWith("SectionRevisionSnapshot"),
                className + " revisions must be SectionRevisionSnapshot");
        require(type.getDeclaredField(causalities).getType().getName().endsWith("SectionCausalitySnapshot"),
                className + " causalities must be SectionCausalitySnapshot");
    }

    private static Class<?> componentType(RecordComponent[] components, String name) {
        return Arrays.stream(components)
                .filter(component -> component.getName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing record component " + name))
                .getType();
    }

    private static void assertSourceContains(String relativePath, String requiredText) throws Exception {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path file = root.resolve(relativePath);
        if (!Files.exists(file)) {
            file = root.resolve("renderer-core").resolve(relativePath);
        }
        String source = Files.readString(file, StandardCharsets.UTF_8);
        require(source.contains(requiredText), "missing membership identity guard in " + relativePath);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
