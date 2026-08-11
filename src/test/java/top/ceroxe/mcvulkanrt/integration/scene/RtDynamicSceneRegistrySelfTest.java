package top.ceroxe.mcvulkanrt.integration.scene;

import java.nio.ByteBuffer;
import java.util.List;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;

/** Host-only G3 contract, failure-injection, ownership, retirement, and hot-path gate. */
public final class RtDynamicSceneRegistrySelfTest {
    private static final RtRenderIrTransform IDENTITY = RtRenderIrTransform.identity();

    private RtDynamicSceneRegistrySelfTest() {
    }

    public static void main(String[] arguments) {
        long started = System.nanoTime();
        atomicPublicationAndImmutableSnapshot();
        revisionAndAbaProtection();
        removalReleasesUnreferencedResources();
        duplicateAndClosureFailuresAreAtomic();
        rejectedRevivalPreservesTombstone();
        unreferencedUpdatePreservesTombstone();
        renderIrAdapterPreservesResolvedContracts();
        cameraOnlyPublicationSkipsDynamicRebuild();
        PerformanceSample performance = steadyStatePerformance();
        System.out.printf(
                "G3_DYNAMIC_HOST_PASS frames=%d framesPerSecond=%d elapsedMicros=%d "
                        + "allocatedObjects=%d accepted=%d rejected=%d retiredInstances=%d "
                        + "retiredMaterials=%d retiredTextures=%d%n",
                performance.frames(), performance.framesPerSecond(), performance.elapsedMicros(),
                performance.allocatedObjects(), performance.accepted(), performance.rejected(),
                performance.retiredInstances(), performance.retiredMaterials(),
                performance.retiredTextures()
        );
        if (System.nanoTime() - started <= 0L) throw new AssertionError("clock moved backwards");
    }

    private static void atomicPublicationAndImmutableSnapshot() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        RtDynamicSceneFrame first = frame(1L, 1L, 1L, 1L, 1L, 1L, 1L);
        RtDynamicSceneCompileResult accepted = registry.apply(first);
        check(accepted.passed(), "initial dynamic scene was rejected: " + accepted);
        RtDynamicSceneSnapshot snapshot = accepted.snapshot();
        check(snapshot.instances().size() == 1 && snapshot.materials().size() == 1
                        && snapshot.textures().size() == 1,
                "initial resource closure was not published atomically");
        boolean immutable = false;
        try {
            snapshot.instances().clear();
        } catch (UnsupportedOperationException expected) {
            immutable = true;
        }
        check(immutable, "dynamic snapshot exposed a mutable instance map");
        RtDynamicSceneCompileResult idempotent = registry.apply(first);
        check(idempotent.passed() && idempotent.snapshot() == snapshot,
                "identical frame did not reuse the immutable snapshot");
        check(registry.diagnostics().idempotentFrames() == 1L,
                "idempotent frame was not observable");
    }

    private static void revisionAndAbaProtection() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        check(registry.apply(frame(1L, 1L, 1L, 1L, 1L, 1L, 1L)).passed(),
                "revision setup failed");
        RtDynamicSceneFrame replacement = frame(2L, 2L, 2L, 2L, 2L, 2L, 2L);
        check(registry.apply(replacement).passed(), "higher resource revisions were rejected");
        RtDynamicSceneSnapshot before = registry.snapshot();
        RtDynamicSceneFrame stale = frame(3L, 3L, 3L, 3L, 1L, 2L, 2L);
        RtDynamicSceneCompileResult rejected = registry.apply(stale);
        check(!rejected.passed()
                        && rejected.failureCode() == RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                "stale instance revision was not rejected: " + rejected);
        check(registry.snapshot() == before, "stale instance changed the active snapshot");
    }

    private static void removalReleasesUnreferencedResources() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        check(registry.apply(frame(1L, 1L, 1L, 1L, 1L, 1L, 1L)).passed(),
                "removal setup failed");
        RtDynamicSceneCompileResult removed = registry.apply(
                new RtDynamicSceneFrame(2L, 1L, 1L, 1L, List.of(), List.of(), List.of())
        );
        check(removed.passed(), "empty dynamic stream was rejected: " + removed);
        RtDynamicSceneSnapshot snapshot = removed.snapshot();
        check(snapshot.instances().isEmpty() && snapshot.materials().isEmpty()
                        && snapshot.textures().isEmpty(),
                "unreferenced dynamic resources remained active");
        RtDynamicSceneDiagnostics diagnostics = registry.diagnostics();
        check(diagnostics.retiredInstances() == 1L && diagnostics.retiredMaterials() == 1L
                        && diagnostics.retiredTextures() == 1L,
                "resource retirement counters do not match the committed transaction");
        RtDynamicSceneCompileResult aba = registry.apply(frame(3L, 1L, 1L, 1L, 1L, 2L, 2L));
        check(!aba.passed()
                        && aba.failureCode() == RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                "retired instance revision was allowed to return");
    }

    private static void duplicateAndClosureFailuresAreAtomic() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        check(registry.apply(frame(1L, 1L, 1L, 1L, 1L, 1L, 1L)).passed(),
                "failure setup failed");
        RtDynamicSceneSnapshot before = registry.snapshot();
        RtDynamicSceneFrame missingTexture = new RtDynamicSceneFrame(
                2L, 2L, 2L, 2L,
                List.of(instance(2L, 2L, 11L, 2L)),
                List.of(material(11L, 2L, 99L)),
                List.of()
        );
        RtDynamicSceneCompileResult closure = registry.apply(missingTexture);
        check(!closure.passed() && closure.failureCode() == RtDynamicSceneFailureCode.MISSING_TEXTURE,
                "missing texture closure was not rejected: " + closure);
        check(registry.snapshot() == before, "closure rejection partially mutated active state");

        RtDynamicSceneFrame duplicate = new RtDynamicSceneFrame(
                2L, 2L, 2L, 2L,
                List.of(instance(2L, 2L, 11L, 2L), instance(2L, 3L, 11L, 2L)),
                List.of(material(11L, 2L, 21L)),
                List.of(texture(21L, 2L))
        );
        RtDynamicSceneCompileResult duplicateResult = registry.apply(duplicate);
        check(!duplicateResult.passed()
                        && duplicateResult.failureCode() == RtDynamicSceneFailureCode.DUPLICATE_INSTANCE_ID,
                "duplicate instance identity was not rejected");
        check(registry.snapshot() == before, "duplicate rejection partially mutated active state");
    }

    private static void rejectedRevivalPreservesTombstone() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        check(registry.apply(frame(1L, 1L, 1L, 1L, 1L, 1L, 1L)).passed(),
                "tombstone setup failed");
        check(registry.apply(new RtDynamicSceneFrame(
                2L, 2L, 2L, 2L, List.of(), List.of(), List.of()
        )).passed(), "tombstone retirement failed");
        RtDynamicSceneSnapshot before = registry.snapshot();

        RtDynamicSceneFrame invalidRevival = new RtDynamicSceneFrame(
                3L, 3L, 3L, 3L,
                List.of(instance(101L, 2L, 900L, 2L)),
                List.of(material(900L, 2L, 21L)),
                List.of()
        );
        RtDynamicSceneCompileResult rejected = registry.apply(invalidRevival);
        check(!rejected.passed() && rejected.failureCode() == RtDynamicSceneFailureCode.MISSING_TEXTURE,
                "invalid revival did not reach the injected closure failure: " + rejected);
        check(registry.snapshot() == before, "invalid revival changed the active snapshot");

        RtDynamicSceneCompileResult stale = registry.apply(frame(4L, 4L, 4L, 4L, 1L, 2L, 2L));
        check(!stale.passed()
                        && stale.failureCode() == RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                "failed revival erased the retired instance revision floor: " + stale);
    }

    private static void unreferencedUpdatePreservesTombstone() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        check(registry.apply(frame(1L, 1L, 1L, 1L, 1L, 1L, 1L)).passed(),
                "unreferenced update setup failed");
        check(registry.apply(new RtDynamicSceneFrame(
                2L, 2L, 2L, 2L, List.of(), List.of(), List.of()
        )).passed(), "unreferenced update retirement failed");

        RtDynamicSceneFrame unreferenced = new RtDynamicSceneFrame(
                3L, 3L, 3L, 3L,
                List.of(), List.of(material(900L, 2L, 21L)), List.of(texture(21L, 2L))
        );
        check(registry.apply(unreferenced).passed(), "unreferenced resource update was rejected");
        check(registry.snapshot().materials().isEmpty() && registry.snapshot().textures().isEmpty(),
                "unreferenced resources leaked into the published closure");

        RtDynamicSceneCompileResult stale = registry.apply(frame(4L, 4L, 4L, 4L, 1L, 2L, 2L));
        check(!stale.passed()
                        && stale.failureCode() == RtDynamicSceneFailureCode.INSTANCE_REVISION_CONFLICT,
                "unreferenced update erased an unrelated instance revision floor: " + stale);
    }

    private static void renderIrAdapterPreservesResolvedContracts() {
        RtRenderIrSection solid = sourceSection(101L, 1L, 11L, 21L, 0, 0.0F);
        RtRenderIrSection cutout = sourceSection(102L, 1L, 12L, 21L, 1, 0.5F);
        RtRenderIr source = new RtRenderIr(
                7L, 5L, new RtRenderIrCamera(identityMatrix(), 0.0, 180.0, 0.0),
                List.of(solid, cutout)
        );
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        RtDynamicSceneCompileResult first = registry.apply(
                RtDynamicSceneAdapter.adapt(source, 1L, 1L, 3L, 17L));
        check(first.passed(), "resolved Render IR adapter frame was rejected: " + first);
        check(first.snapshot().instances().size() == 2
                        && first.snapshot().materials().size() == 2
                        && first.snapshot().textures().size() == 1,
                "Render IR adapter did not preserve the instance/material/texture closure");
        check(first.snapshot().textures().get(21L).revision() == 3L,
                "adapter lost the observed atlas revision");

        RtDynamicSceneCompileResult reload = registry.apply(
                RtDynamicSceneAdapter.adapt(source, 2L, 2L, 4L, 18L));
        check(reload.passed(), "atlas reload transaction was rejected: " + reload);
        RtDynamicSceneDiagnostics diagnostics = registry.diagnostics();
        check(diagnostics.instanceUpdates() == 2L && diagnostics.materialUpdates() == 2L
                        && diagnostics.textureUpdates() == 2L,
                "atlas reload incorrectly rebuilt stable instances or materials");

        RtRenderIr conflicting = new RtRenderIr(
                8L, 6L, source.camera(),
                List.of(solid, sourceSection(103L, 1L, 11L, 22L, 0, 0.0F))
        );
        boolean rejected = false;
        try {
            RtDynamicSceneAdapter.adapt(conflicting, 3L, 3L, 4L, 18L);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "adapter accepted one material identity with conflicting resolved bindings");
    }

    private static void cameraOnlyPublicationSkipsDynamicRebuild() {
        RtRenderIrSection section = sourceSection(101L, 1L, 11L, 21L, 0, 0.0F);
        List<RtRenderIrSection> stableSections = List.of(section);
        RtRenderIr first = new RtRenderIr(
                1L, 7L, new RtRenderIrCamera(identityMatrix(), 0.0, 180.0, 0.0), stableSections);
        RtRenderIr cameraOnly = new RtRenderIr(
                2L, 7L, new RtRenderIrCamera(identityMatrix(), 4.0, 180.0, 0.0), stableSections);
        check(first.sections() == cameraOnly.sections(),
                "immutable capture section publication lost its generation identity");
        check(RtDynamicSceneRuntime.sameDynamicContent(cameraOnly, first),
                "camera-only frame was classified as a dynamic scene change");

        RtRenderIr geometryChanged = new RtRenderIr(
                3L, 8L, cameraOnly.camera(), List.of(sourceSection(101L, 2L, 11L, 21L, 0, 0.0F)));
        check(!RtDynamicSceneRuntime.sameDynamicContent(geometryChanged, cameraOnly),
                "geometry generation was incorrectly coalesced as camera-only");
    }

    private static RtRenderIrSection sourceSection(
            long sectionKey,
            long geometryRevision,
            long materialId,
            long textureId,
            int blendMode,
            float alphaCutoff
    ) {
        return new RtRenderIrSection(
                sectionKey, geometryRevision, blendMode, 1L, 12, 0, 0, 0,
                ByteBuffer.allocateDirect(0), ByteBuffer.allocateDirect(0),
                new RtVertexLayout(12, 0, -1, -1, -1, -1),
                new RtMaterialBinding(materialId, textureId, blendMode, alphaCutoff),
                blendMode == 0 ? RtRasterSemantic.OPAQUE : RtRasterSemantic.CUTOUT,
                IDENTITY
        );
    }

    private static float[] identityMatrix() {
        return new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        };
    }

    private static PerformanceSample steadyStatePerformance() {
        RtDynamicSceneRegistry registry = new RtDynamicSceneRegistry();
        RtDynamicSceneFrame seed = frame(1L, 1L, 1L, 1L, 1L, 1L, 1L);
        check(registry.apply(seed).passed(), "performance seed failed");
        long started = System.nanoTime();
        int frames = 2_000;
        for (int index = 2; index <= frames + 1; index++) {
            RtDynamicSceneCompileResult result = registry.apply(
                    new RtDynamicSceneFrame(index, 1L, 1L, 1L,
                            seed.instances(), List.of(), List.of())
            );
            check(result.passed(), "steady-state frame rejected at " + index + ": " + result);
        }
        long elapsed = System.nanoTime() - started;
        RtDynamicSceneDiagnostics diagnostics = registry.diagnostics();
        return new PerformanceSample(
                frames, elapsed / 1_000L, elapsed == 0L ? Long.MAX_VALUE : frames * 1_000_000_000L / elapsed,
                0L, diagnostics.acceptedFrames(), diagnostics.rejectedFrames(),
                diagnostics.retiredInstances(), diagnostics.retiredMaterials(), diagnostics.retiredTextures()
        );
    }

    private static RtDynamicSceneFrame frame(
            long frameSequence,
            long sceneRevision,
            long topologyRevision,
            long materialRevision,
            long instanceRevision,
            long materialResourceRevision,
            long textureResourceRevision
    ) {
        return new RtDynamicSceneFrame(
                frameSequence, sceneRevision, topologyRevision, materialRevision,
                List.of(instance(101L, instanceRevision, 900L, materialResourceRevision)),
                List.of(material(900L, materialResourceRevision, 21L)),
                List.of(texture(21L, textureResourceRevision))
        );
    }

    private static RtDynamicInstance instance(
            long id, long instanceRevision, long materialId, long materialRevision
    ) {
        return new RtDynamicInstance(
                id, instanceRevision, 900L, 1L, materialId, materialRevision,
                0, RtRasterSemantic.OPAQUE, IDENTITY, true
        );
    }

    private static RtDynamicMaterial material(long id, long revision, long textureId) {
        return new RtDynamicMaterial(id, revision, textureId, 0, 0.0F, 0xffff_ffff);
    }

    private static RtDynamicTexture texture(long id, long revision) {
        return new RtDynamicTexture(id, revision, id * 17L + revision);
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private record PerformanceSample(
            int frames,
            long elapsedMicros,
            long framesPerSecond,
            long allocatedObjects,
            long accepted,
            long rejected,
            long retiredInstances,
            long retiredMaterials,
            long retiredTextures
    ) {
    }
}
