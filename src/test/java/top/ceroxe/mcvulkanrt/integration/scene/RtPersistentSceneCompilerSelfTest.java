package top.ceroxe.mcvulkanrt.integration.scene;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;

/** Host contract and failure-injection test for the backend-neutral G2 scene compiler. */
public final class RtPersistentSceneCompilerSelfTest {
    private static final RtVertexLayout LAYOUT = new RtVertexLayout(12, 0, -1, -1, -1, -1);
    private static final RtMaterialBinding MATERIAL = new RtMaterialBinding(1L, 7L, 0, 0.0F);

    private RtPersistentSceneCompilerSelfTest() {
    }

    public static void main(String[] args) {
        RtPersistentSceneCompiler compiler = new RtPersistentSceneCompiler();

        RtSceneCompileResult first = compiler.compile(frame(1L, 1L, 1, 1L, false));
        check(first.passed(), "first scene compile did not pass: " + first);
        check(first.snapshot().meshes().size() == 1
                        && first.snapshot().instances().size() == 1
                        && first.snapshot().materials().size() == 1
                        && first.snapshot().textures().contains(7L)
                        && first.snapshot().residentBytes() == 12L,
                "first scene snapshot lost persistent ownership: " + first.snapshot());
        check(compiler.diagnostics().createdMeshes() == 1L
                        && compiler.diagnostics().sceneRevision() == 1L,
                "first mesh lifecycle counters diverged: " + compiler.diagnostics());

        RtSceneCompileResult moved = compiler.compile(frame(2L, 1L, 1, 1L, true));
        check(moved.passed() && moved.snapshot().sceneRevision() == 2L,
                "instance-only transform update did not publish a new scene revision: " + moved);
        check(compiler.diagnostics().createdMeshes() == 1L
                        && compiler.diagnostics().reusedMeshes() == 1L
                        && compiler.diagnostics().replacedMeshes() == 0L,
                "unchanged mesh was uploaded again: " + compiler.diagnostics());

        long stableRevision = moved.snapshot().sceneRevision();
        RtSceneCompileResult same = compiler.compile(frame(3L, 1L, 1, 1L, true));
        check(same.passed() && same.snapshot().sceneRevision() == stableRevision,
                "unchanged scene advanced its persistent revision: " + same);

        RtSceneCompileResult replacement = compiler.compile(frame(4L, 2L, 9, 1L, true));
        check(replacement.passed() && replacement.snapshot().sceneRevision() == stableRevision + 1L,
                "higher geometry revision did not replace the mesh: " + replacement);
        check(compiler.diagnostics().createdMeshes() == 1L
                        && compiler.diagnostics().replacedMeshes() == 1L
                        && replacement.snapshot().residentBytes() == 12L,
                "mesh replacement changed bounded residency unexpectedly: " + compiler.diagnostics());

        long acceptedFingerprint = replacement.snapshot().fingerprint();
        RtSceneCompileResult stale = compiler.compile(frame(3L, 2L, 9, 1L, true));
        check(stale.status() == RtSceneCompileResult.Status.BLOCKED
                        && stale.failureCode() == RtSceneFailureCode.STALE_FRAME
                        && compiler.snapshot().fingerprint() == acceptedFingerprint,
                "stale frame mutated the accepted scene: " + stale);

        RtSceneCompileResult sameRevisionConflict = compiler.compile(conflictFrame());
        check(sameRevisionConflict.status() == RtSceneCompileResult.Status.BLOCKED
                        && sameRevisionConflict.failureCode()
                        == RtSceneFailureCode.GEOMETRY_REVISION_CONFLICT
                        && compiler.snapshot().fingerprint() == acceptedFingerprint,
                "same revision with different bytes was accepted: " + sameRevisionConflict);

        RtPersistentSceneCompiler sameSceneConflictCompiler = new RtPersistentSceneCompiler();
        RtSceneCompileResult sameSceneBase = sameSceneConflictCompiler.compile(
                frameAtScene(1L, 1L, 1L, 1, 1L, false));
        RtRenderIrSection sameSceneConflictSection = new RtRenderIrSection(
                1L, 1L, 0, 1L, LAYOUT.stride(), 1, 0, 0,
                ByteBuffer.wrap(new byte[]{9, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}),
                ByteBuffer.allocate(0), LAYOUT, MATERIAL, RtRasterSemantic.OPAQUE,
                transform(false));
        RtSceneCompileResult sameSceneConflict = sameSceneConflictCompiler.compile(new RtRenderIr(
                2L, 1L, camera(), java.util.List.of(sameSceneConflictSection)));
        check(sameSceneBase.passed()
                        && sameSceneConflict.failureCode()
                        == RtSceneFailureCode.GEOMETRY_REVISION_CONFLICT
                        && sameSceneConflictCompiler.diagnostics().exactContentComparisons() == 1L
                        && sameSceneConflictCompiler.diagnostics().exactContentComparisonBytes() == 12L,
                "same scene revision bypassed exact content validation: " + sameSceneConflict);

        RtSceneCompileResult duplicate = compiler.compile(duplicateFrame(6L));
        check(duplicate.status() == RtSceneCompileResult.Status.BLOCKED
                        && duplicate.failureCode() == RtSceneFailureCode.DUPLICATE_INSTANCE_ID
                        && compiler.snapshot().fingerprint() == acceptedFingerprint,
                "duplicate instance identity partially published: " + duplicate);

        RtSceneCompileResult empty = compiler.compile(new RtRenderIr(
                7L, 3L, camera(), java.util.List.of()));
        check(empty.passed() && empty.snapshot().meshes().size() == 1
                        && empty.snapshot().instances().isEmpty(),
                "empty current instance stream did not retain persistent meshes: " + empty);

        try {
            empty.snapshot().meshes().clear();
            throw new AssertionError("scene mesh map was mutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: publication must not expose mutable ownership.
        }
        try {
            empty.snapshot().meshes().values().iterator().next().vertexBytes().put(0, (byte) 4);
            throw new AssertionError("persistent mesh bytes were mutable");
        } catch (java.nio.ReadOnlyBufferException expected) {
            // Expected: mesh bytes are immutable after capture.
        }

        RtSceneCompileResult destroyed = compiler.destroyGeometry(1L, 2L);
        check(destroyed.passed() && destroyed.snapshot().meshes().isEmpty()
                        && destroyed.snapshot().instances().isEmpty()
                        && destroyed.snapshot().materials().isEmpty()
                        && destroyed.snapshot().textures().isEmpty()
                        && destroyed.snapshot().residentBytes() == 0L
                        && compiler.diagnostics().destroyedMeshes() == 1L,
                "explicit geometry destruction did not retire the owned mesh: " + destroyed);
        RtSceneCompileResult wrongDestroy = compiler.destroyGeometry(1L, 2L);
        check(wrongDestroy.status() == RtSceneCompileResult.Status.BLOCKED
                        && wrongDestroy.failureCode() == RtSceneFailureCode.UNKNOWN_GEOMETRY_IDENTITY,
                "unknown geometry destruction was not fail-closed: " + wrongDestroy);

        atomicBatchDestroySelfTest();

        RtSceneCompileResult missing = compiler.compile(null);
        check(missing.status() == RtSceneCompileResult.Status.BLOCKED
                        && missing.failureCode() == RtSceneFailureCode.MISSING_FRAME,
                "missing frame was not fail-closed: " + missing);
        check(compiler.diagnostics().rejectedFrames() == 5L,
                "failure diagnostics lost rejected-frame count: " + compiler.diagnostics());

        long start = System.nanoTime();
        for (int i = 8; i < 1008; i++) {
            RtSceneCompileResult result = compiler.compile(
                    frameAtScene(i, 3L, 2L, 9, 1L, true));
            check(result.passed(), "steady-state scene compile failed at frame=" + i + ": " + result);
        }
        long elapsedNanos = System.nanoTime() - start;

        RtPersistentSceneCompiler cameraCompiler = new RtPersistentSceneCompiler();
        RtRenderIr cameraBase = frameAtScene(1L, 1L, 1L, 1, 1L, false);
        RtSceneCompileResult cameraBaseResult = cameraCompiler.compile(cameraBase);
        long createdBeforeCameraOnly = cameraCompiler.diagnostics().createdMeshes();
        long replacedBeforeCameraOnly = cameraCompiler.diagnostics().replacedMeshes();
        RtSceneCompileResult cameraOnly = cameraCompiler.compile(new RtRenderIr(
                2L, 1L, camera(3.0D, 64.0D, 0.0D), cameraBase.sections()));
        check(cameraBaseResult.passed() && cameraOnly.passed()
                        && cameraOnly.detail().contains("camera-only")
                        && cameraCompiler.diagnostics().createdMeshes() == createdBeforeCameraOnly
                        && cameraCompiler.diagnostics().replacedMeshes() == replacedBeforeCameraOnly,
                "camera-only frame rebuilt persistent geometry: " + cameraOnly);

        RtPersistentSceneCompiler incrementalCompiler = new RtPersistentSceneCompiler();
        RtRenderIr incrementalBase = frameAtScene(1L, 1L, 1L, 1, 1L, false);
        check(incrementalCompiler.compile(incrementalBase).passed(),
                "incremental base scene was rejected");
        long exactBeforeIncrement = incrementalCompiler.diagnostics().exactContentComparisons();
        RtRenderIrSection appended = frameAtScene(2L, 2L, 1L, 4, 2L, false)
                .sections().get(0);
        RtSceneCompileResult incremental = incrementalCompiler.compile(new RtRenderIr(
                2L, 2L, camera(), java.util.List.of(incrementalBase.sections().get(0), appended)));
        check(incremental.passed()
                        && incrementalCompiler.diagnostics().meshCount() == 2
                        && incrementalCompiler.diagnostics().trustedSectionReuses() == 1L
                        && incrementalCompiler.diagnostics().exactContentComparisons()
                        == exactBeforeIncrement,
                "incremental scene revision rescanned an unchanged immutable section: " + incremental);

        System.out.printf(
                "PERSISTENT_SCENE_COMPILER_PASS meshes=%d instances=%d created=%d reused=%d replaced=%d "
                        + "residentBytes=%d trustedReuses=%d exactComparisons=%d "
                        + "steadyFrames=1000 elapsedMicros=%d%n",
                compiler.diagnostics().meshCount(), compiler.diagnostics().instanceCount(),
                compiler.diagnostics().createdMeshes(), compiler.diagnostics().reusedMeshes(),
                compiler.diagnostics().replacedMeshes(), compiler.diagnostics().residentBytes(),
                incrementalCompiler.diagnostics().trustedSectionReuses(),
                incrementalCompiler.diagnostics().exactContentComparisons(),
                elapsedNanos / 1_000L);
    }

    private static void atomicBatchDestroySelfTest() {
        RtPersistentSceneCompiler compiler = new RtPersistentSceneCompiler();
        RtRenderIrSection first = frameAtScene(1L, 1L, 1L, 1, 1L, false).sections().get(0);
        RtRenderIrSection second = frameAtScene(1L, 1L, 1L, 2, 2L, false).sections().get(0);
        RtSceneCompileResult accepted = compiler.compile(new RtRenderIr(
                1L, 1L, camera(), java.util.List.of(first, second)));
        check(accepted.passed() && accepted.snapshot().meshes().size() == 2,
                "batch destroy fixture was not accepted");
        long acceptedSceneRevision = accepted.snapshot().sceneRevision();
        Map<Long, Long> conflict = new LinkedHashMap<>();
        conflict.put(1L, 1L);
        conflict.put(2L, 2L);
        RtSceneCompileResult rejected = compiler.destroyGeometries(conflict);
        check(!rejected.passed()
                        && rejected.failureCode() == RtSceneFailureCode.DESTROY_REVISION_CONFLICT
                        && compiler.snapshot().meshes().size() == 2
                        && compiler.snapshot().residentBytes() == 24L
                        && compiler.snapshot().sceneRevision() == acceptedSceneRevision
                        && compiler.diagnostics().destroyedMeshes() == 0L,
                "batch revision conflict partially retired a valid sibling: " + rejected);

        RtSceneCompileResult retired = compiler.destroyGeometries(Map.of(1L, 1L, 2L, 1L));
        check(retired.passed()
                        && retired.snapshot().meshes().isEmpty()
                        && retired.snapshot().instances().isEmpty()
                        && retired.snapshot().materials().isEmpty()
                        && retired.snapshot().textures().isEmpty()
                        && retired.snapshot().residentBytes() == 0L
                        && retired.snapshot().sceneRevision() == acceptedSceneRevision + 1L
                        && compiler.diagnostics().destroyedMeshes() == 2L,
                "valid batch retirement was not published exactly once: " + retired);
    }

    private static RtRenderIr frame(
            long frameSequence,
            long geometryRevision,
            int firstByte,
            long sectionKey,
            boolean moved
    ) {
        return frameAtScene(frameSequence, geometryRevision, geometryRevision, firstByte, sectionKey, moved);
    }

    private static RtRenderIr frameAtScene(
            long frameSequence,
            long sceneRevision,
            long geometryRevision,
            int firstByte,
            long sectionKey,
            boolean moved
    ) {
        return new RtRenderIr(
                frameSequence,
                sceneRevision,
                camera(),
                java.util.List.of(new RtRenderIrSection(
                        sectionKey, geometryRevision, 0, geometryRevision, LAYOUT.stride(), 1, 0, 0,
                        ByteBuffer.wrap(new byte[]{(byte) firstByte, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}),
                        ByteBuffer.allocate(0), LAYOUT, MATERIAL, RtRasterSemantic.OPAQUE,
                        transform(moved)
                ))
        );
    }

    private static RtRenderIr duplicateFrame(long frameSequence) {
        RtRenderIrSection section = frame(frameSequence, 2L, 9, 1L, true).sections().get(0);
        return new RtRenderIr(frameSequence, 3L, camera(), java.util.List.of(section, section));
    }

    private static RtRenderIr conflictFrame() {
        RtRenderIrSection section = new RtRenderIrSection(
                1L, 2L, 0, 2L, LAYOUT.stride(), 1, 0, 0,
                ByteBuffer.wrap(new byte[]{3, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}),
                ByteBuffer.allocate(0), LAYOUT, MATERIAL, RtRasterSemantic.OPAQUE,
                transform(true)
        );
        return new RtRenderIr(5L, 3L, camera(), java.util.List.of(section));
    }

    private static RtRenderIrCamera camera() {
        return camera(0.0D, 64.0D, 0.0D);
    }

    private static RtRenderIrCamera camera(double x, double y, double z) {
        return new RtRenderIrCamera(new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        }, x, y, z);
    }

    private static RtRenderIrTransform transform(boolean moved) {
        float[] matrix = RtRenderIrTransform.identity().matrix();
        if (moved) matrix[12] = 2.0F;
        return new RtRenderIrTransform(matrix);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
