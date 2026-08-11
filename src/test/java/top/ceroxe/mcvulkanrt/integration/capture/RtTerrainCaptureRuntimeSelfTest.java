package top.ceroxe.mcvulkanrt.integration.capture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Stable identity/revision and bounded ownership checks for the Minecraft capture registry. */
public final class RtTerrainCaptureRuntimeSelfTest {
    private RtTerrainCaptureRuntimeSelfTest() {
    }

    public static void main(String[] args) {
        sequentialQuadTopologySelfTest();
        cameraFrameContractSelfTest();
        sectionTransactionSelfTest();
        replacementByteAccountingSelfTest();
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureRuntime.beginFrame();
        ByteBuffer vertices = ByteBuffer.wrap(new byte[]{1, 2, 3, 4});
        ByteBuffer indices = ByteBuffer.allocate(0);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.SOLID_LAYER,
                4, 1, 0, 0, vertices, indices);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.SOLID_LAYER,
                4, 1, 0, 0, vertices, indices);
        RtTerrainCaptureRuntime.Snapshot reused = RtTerrainCaptureRuntime.snapshot();
        check(reused.captures() == 1L && reused.reuses() == 1L
                        && reused.replacements() == 0L && reused.sections().size() == 1,
                "identical geometry did not reuse the stable resource");
        vertices.put(0, (byte) 9);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.SOLID_LAYER,
                4, 1, 0, 0, vertices, indices);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.CUTOUT_LAYER,
                4, 1, 0, 0, vertices, indices);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.TRANSLUCENT_LAYER,
                4, 1, 0, 0, vertices, indices);
        RtTerrainCaptureRuntime.captureCamera(
                new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1},
                0, 0, 0
        );
        RtTerrainCaptureRuntime.Snapshot changed = RtTerrainCaptureRuntime.snapshot();
        check(changed.replacements() == 1L && changed.captures() == 3L
                        && changed.sections().size() == 3 && changed.readyForReplay()
                        && changed.imageHasTranslucent(),
                "geometry revision or layer identity did not converge: " + changed);
        check(RtTerrainCaptureRuntime.diagnostics().firstLayer() == RtTerrainCaptureRuntime.SOLID_LAYER
                        && RtTerrainCaptureRuntime.diagnostics().firstVertexByteOrder() == 0,
                "first live layout evidence did not preserve the producer byte order");
        check(changed.sections().stream().anyMatch(section -> section.geometryRevision() == 2L),
                "changed bytes did not advance geometry revision");
        RtTerrainCaptureRuntime.beginFrame();
        captureIdentityCamera();
        RtRenderIr runtimeClosure = RtTerrainCaptureRuntime.latestRuntimeRenderIr();
        check(runtimeClosure != null && runtimeClosure.sections().size() == 3,
                "live runtime closure waited for the stationary image oracle");
        check(RtTerrainCaptureRuntime.latestRuntimeRenderIr() == runtimeClosure,
                "unchanged runtime scene rebuilt its immutable closure");
        RtRenderIr stableImage = null;
        for (int i = 0; i < 8; i++) {
            RtTerrainCaptureRuntime.beginFrame();
            captureIdentityCamera();
            RtRenderIr candidate = RtTerrainCaptureRuntime.latestImageRenderIr();
            check(i < 7 ? candidate == null : candidate != null,
                    "image gate exported before its stable-frame boundary: sample=" + i);
            stableImage = candidate == null ? stableImage : candidate;
        }
        check(stableImage != null && stableImage.sections().size() == 3,
                "image gate did not retain solid, cutout, and translucent sections");
        RtRenderIr sameFrameImage = RtTerrainCaptureRuntime.latestImageRenderIr();
        check(sameFrameImage == stableImage,
                "same extraction frame rebuilt the stable immutable image handoff");
        RtTerrainCaptureRuntime.Snapshot repeatedSnapshot = RtTerrainCaptureRuntime.snapshot();
        check(repeatedSnapshot.sections() == stableImage.sections()
                        && repeatedSnapshot.sections().get(0) == stableImage.sections().get(0),
                "stable image handoff rebuilt immutable sections instead of reusing them");
        RtTerrainCaptureRuntime.Diagnostics imageDiagnostics = RtTerrainCaptureRuntime.diagnostics();
        check(imageDiagnostics.imageStableFrames() == imageDiagnostics.imageRequiredStableFrames()
                        && imageDiagnostics.imageHasSolid() && imageDiagnostics.imageHasCutout()
                        && imageDiagnostics.imageHasTranslucent()
                        && imageDiagnostics.imageReady(),
                "image gate diagnostics did not expose a complete stable prefix: " + imageDiagnostics);
        RtRenderIr latest = RtTerrainCaptureRuntime.latestRenderIr();
        check(latest != null
                        && new RtOpenGlReplayOracle().compare(latest, stableImage).status()
                        == RtOpenGlReplayOracle.Result.Status.PASS,
                "packed residency did not round-trip through the explicit IR handoff");
        byte[] encodedLatest = RtTerrainCaptureRuntime.latestEncodedRenderIr();
        check(encodedLatest != null
                        && new RtOpenGlReplayOracle().compare(latest,
                                RtRenderIrCodec.decode(encodedLatest)).status()
                        == RtOpenGlReplayOracle.Result.Status.PASS,
                "encoded IR handoff did not preserve the latest replay frame");
        RtTerrainCaptureRuntime.beginFrame();
        captureIdentityCamera();
        RtRenderIr nextFrameImage = RtTerrainCaptureRuntime.latestImageRenderIr();
        check(nextFrameImage == stableImage,
                "stationary image handoff was rebuilt after the gate opened");
        RtTerrainCaptureRuntime.captureSection(
                71L, RtTerrainCaptureRuntime.SOLID_LAYER,
                new RtVertexLayout(12, 0, -1, -1, -1, -1), 1, 0, 0,
                new RtMaterialBinding(-7L, 9L, 0, 0.0F),
                RtRenderIrTransform.identity(), ByteBuffer.wrap(new byte[12]),
                ByteBuffer.allocate(0)
        );
        check(RtTerrainCaptureRuntime.diagnostics().rejectedIrConstruction() == 0L,
                "negative material identity incorrectly became a negative IR revision");
        long metadataBeforeFormatRejection = RtTerrainCaptureRuntime.diagnostics().rejectedMetadata();
        RtTerrainCaptureRuntime.rejectExternalMetadata();
        check(RtTerrainCaptureRuntime.diagnostics().rejectedMetadata()
                        == metadataBeforeFormatRejection + 1L,
                "unsupported producer format was not observable as metadata rejection");
        check(changed.toRenderIr().totalBytes() == 12L,
                "IR byte accounting diverged from captured resources");
        RtTerrainCaptureRuntime.captureCamera(
                new float[]{Float.NaN, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1},
                0, 0, 0
        );
        check(RtTerrainCaptureRuntime.diagnostics().cameraRejected() == 1L
                        && RtTerrainCaptureRuntime.diagnostics().cameraRejectedMatrix() == 1L
                        && !RtTerrainCaptureRuntime.diagnostics().cameraCaptured()
                        && !RtTerrainCaptureRuntime.imageCaptureReady()
                        && RtTerrainCaptureRuntime.latestImageRenderIr() == null,
                "invalid camera did not invalidate the current frame and image gate");
        RtTerrainCaptureRuntime.removeSection(17L);
        RtTerrainCaptureRuntime.removeSection(71L);
        RtTerrainCaptureRuntime.Diagnostics removed = RtTerrainCaptureRuntime.diagnostics();
        check(removed.residentGeometries() == 0 && removed.residentBytes() == 0L
                        && removed.removals() == 2L,
                "section reset did not remove all layer resources: " + removed);
        RtTerrainCaptureRuntime.captureSection(17L, RtTerrainCaptureRuntime.SOLID_LAYER,
                4, 1, 2, 1, ByteBuffer.allocate(4), ByteBuffer.allocate(0));
        RtTerrainCaptureRuntime.Diagnostics rejected = RtTerrainCaptureRuntime.diagnostics();
        check(rejected.rejected() == 2L && rejected.rejectedMetadata() == 1L
                        && rejected.rejectedBufferShape() == 1L
                        && rejected.residentGeometries() == 0,
                "invalid indexed payload was not rejected without residency: " + rejected);
        RtTerrainCaptureRuntime.reset();
        System.out.println("CAPTURE_RUNTIME_PASS captures=3 reuses=1 replacements=1 layers=3");
    }

    private static void sequentialQuadTopologySelfTest() {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureTransaction transaction = RtTerrainCaptureRuntime.beginSectionTransaction(901L);
        ByteBuffer vertices = ByteBuffer.allocateDirect(4 * 12);
        check(RtTerrainCaptureRuntime.stageSequentialQuads(
                        transaction, RtTerrainCaptureRuntime.SOLID_LAYER,
                        new RtVertexLayout(12, 0, -1, -1, -1, -1), 4, 6,
                        RtTerrainCaptureRuntime.materialBinding(RtTerrainCaptureRuntime.SOLID_LAYER),
                        RtRenderIrTransform.identity(), vertices),
                "implicit vanilla QUADS topology was not staged");
        check(RtTerrainCaptureRuntime.commitSectionTransaction(transaction, 1),
                "implicit vanilla QUADS topology was not committed");
        RtRenderIrSection section = RtTerrainCaptureRuntime.snapshot().sections().get(0);
        check(section.indexElementBytes() == Short.BYTES && section.indexCount() == 6,
                "implicit QUADS were not normalized to six indexed triangle vertices");
        ByteBuffer indices = section.indexBytes().order(ByteOrder.nativeOrder());
        int[] expected = {0, 1, 2, 2, 3, 0};
        for (int value : expected) check(Short.toUnsignedInt(indices.getShort()) == value,
                "sequential QUADS index order diverged from vanilla: " + value);

        RtTerrainCaptureTransaction malformed = RtTerrainCaptureRuntime.beginSectionTransaction(902L);
        check(!RtTerrainCaptureRuntime.stageSequentialQuads(
                        malformed, RtTerrainCaptureRuntime.SOLID_LAYER,
                        new RtVertexLayout(12, 0, -1, -1, -1, -1), 5, 6,
                        RtTerrainCaptureRuntime.materialBinding(RtTerrainCaptureRuntime.SOLID_LAYER),
                        RtRenderIrTransform.identity(), ByteBuffer.allocateDirect(5 * 12)),
                "non-quad-aligned implicit topology escaped validation");
        check(!RtTerrainCaptureRuntime.commitSectionTransaction(malformed, 1),
                "malformed implicit topology was committed");
    }

    private static void sectionTransactionSelfTest() {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureTransaction discarded = RtTerrainCaptureRuntime.beginSectionTransaction(91L);
        check(stage(discarded, RtTerrainCaptureRuntime.SOLID_LAYER, (byte) 1),
                "valid solid candidate was not staged");
        check(RtTerrainCaptureRuntime.diagnostics().residentGeometries() == 0
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 0L
                        && RtTerrainCaptureRuntime.diagnostics().pendingBytes() == 12L,
                "uncommitted candidate entered residency or escaped the pending budget");
        RtTerrainCaptureRuntime.discardSectionTransaction(discarded);
        check(RtTerrainCaptureRuntime.diagnostics().residentGeometries() == 0
                        && RtTerrainCaptureRuntime.diagnostics().pendingBytes() == 0L,
                "discarded candidate retained direct bytes");

        RtTerrainCaptureTransaction all = RtTerrainCaptureRuntime.beginSectionTransaction(91L);
        check(stage(all, RtTerrainCaptureRuntime.SOLID_LAYER, (byte) 1)
                        && stage(all, RtTerrainCaptureRuntime.CUTOUT_LAYER, (byte) 2)
                        && stage(all, RtTerrainCaptureRuntime.TRANSLUCENT_LAYER, (byte) 3)
                        && RtTerrainCaptureRuntime.commitSectionTransaction(all, 7),
                "three-layer candidate did not commit atomically");
        check(RtTerrainCaptureRuntime.diagnostics().residentGeometries() == 3
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 36L
                        && RtTerrainCaptureRuntime.diagnostics().pendingBytes() == 0L,
                "committed transaction residency accounting diverged");

        RtTerrainCaptureTransaction invalid = RtTerrainCaptureRuntime.beginSectionTransaction(91L);
        check(stage(invalid, RtTerrainCaptureRuntime.SOLID_LAYER, (byte) 9),
                "replacement candidate was not staged");
        check(!RtTerrainCaptureRuntime.commitSectionTransaction(invalid, 7)
                        && RtTerrainCaptureRuntime.diagnostics().residentGeometries() == 3
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 36L
                        && RtTerrainCaptureRuntime.diagnostics().pendingBytes() == 0L,
                "incomplete three-layer transaction partially mutated residency");

        RtTerrainCaptureTransaction solidOnly = RtTerrainCaptureRuntime.beginSectionTransaction(91L);
        check(stage(solidOnly, RtTerrainCaptureRuntime.SOLID_LAYER, (byte) 1)
                        && RtTerrainCaptureRuntime.commitSectionTransaction(solidOnly, 1),
                "solid-only recompile was rejected");
        RtTerrainCaptureRuntime.Snapshot afterCutoutRetirement = RtTerrainCaptureRuntime.snapshot();
        check(afterCutoutRetirement.sections().size() == 1
                        && afterCutoutRetirement.sections().get(0).layerId()
                        == RtTerrainCaptureRuntime.SOLID_LAYER
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 12L,
                "absent cutout layer was not retired from a committed recompile");

        check(RtTerrainCaptureRuntime.commitEmptySection(91L)
                        && RtTerrainCaptureRuntime.diagnostics().residentGeometries() == 0
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 0L,
                "empty section commit did not retire its remaining layer");
        RtTerrainCaptureTransaction pendingAtReset =
                RtTerrainCaptureRuntime.beginSectionTransaction(92L);
        check(stage(pendingAtReset, RtTerrainCaptureRuntime.SOLID_LAYER, (byte) 3),
                "reset candidate was not staged");
        RtTerrainCaptureRuntime.reset();
        check(RtTerrainCaptureRuntime.diagnostics().pendingBytes() == 0L
                        && RtTerrainCaptureRuntime.diagnostics().residentBytes() == 0L,
                "runtime reset retained pending or resident bytes");
    }

    private static void replacementByteAccountingSelfTest() {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureRuntime.captureSection(
                301L, RtTerrainCaptureRuntime.SOLID_LAYER,
                12, 1, 0, 0, ByteBuffer.allocate(12), ByteBuffer.allocate(0));
        RtTerrainCaptureRuntime.captureSection(
                301L, RtTerrainCaptureRuntime.SOLID_LAYER,
                12, 2, 0, 0, ByteBuffer.allocate(24), ByteBuffer.allocate(0));
        RtTerrainCaptureRuntime.Diagnostics diagnostics = RtTerrainCaptureRuntime.diagnostics();
        check(diagnostics.residentGeometries() == 1 && diagnostics.residentBytes() == 24L
                        && diagnostics.replacements() == 1L,
                "direct replacement retained the overwritten slot size: " + diagnostics);
    }

    private static boolean stage(
            RtTerrainCaptureTransaction transaction,
            int layerId,
            byte firstByte
    ) {
        byte[] vertices = new byte[12];
        vertices[0] = firstByte;
        return RtTerrainCaptureRuntime.stageSection(
                transaction, layerId, new RtVertexLayout(12, 0, -1, -1, -1, -1),
                1, 0, 0, RtTerrainCaptureRuntime.materialBinding(layerId),
                RtRenderIrTransform.identity(), ByteBuffer.wrap(vertices), ByteBuffer.allocate(0));
    }

    private static void cameraFrameContractSelfTest() {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureRuntime.beginFrame();
        RtTerrainCaptureRuntime.captureCamera(
                new float[]{Float.NaN, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1},
                0, 0, 0
        );
        RtTerrainCaptureRuntime.Diagnostics deferred = RtTerrainCaptureRuntime.diagnostics();
        check(deferred.cameraDeferredNonFiniteMatrix() == 1L
                        && deferred.cameraRejected() == 0L
                        && !deferred.cameraCaptured()
                        && "deferred:matrixNonFinite[index=0]@frame=1"
                        .equals(deferred.firstCameraIssueDetail()),
                "initial incomplete projection was not observable as a fail-closed defer: " + deferred);

        captureIdentityCamera();
        check(RtTerrainCaptureRuntime.diagnostics().cameraCaptured(),
                "finite camera did not recover in the current frame");
        RtTerrainCaptureRuntime.beginFrame();
        check(RtTerrainCaptureRuntime.snapshot().camera() == null,
                "camera from the prior frame leaked into a new extraction frame");
        RtTerrainCaptureRuntime.deferCameraNotInitialized();
        check(RtTerrainCaptureRuntime.diagnostics().cameraDeferredNotInitialized() == 1L,
                "uninitialized camera was not tracked separately from invalid input");

        RtTerrainCaptureRuntime.captureCamera(null, 0, 0, 0);
        RtTerrainCaptureRuntime.beginFrame();
        captureIdentityCamera();
        RtTerrainCaptureRuntime.captureCamera(identityCamera(), Double.NaN, 0, 0);
        RtTerrainCaptureRuntime.beginFrame();
        captureIdentityCamera();
        float[] invalidMatrix = identityCamera();
        invalidMatrix[7] = Float.POSITIVE_INFINITY;
        RtTerrainCaptureRuntime.captureCamera(invalidMatrix, 0, 0, 0);

        RtTerrainCaptureRuntime.Diagnostics rejected = RtTerrainCaptureRuntime.diagnostics();
        check(rejected.cameraRejected() == 3L
                        && rejected.cameraRejectedShape() == 1L
                        && rejected.cameraRejectedPosition() == 1L
                        && rejected.cameraRejectedMatrix() == 1L
                        && rejected.cameraRejectedConstruction() == 0L
                        && !rejected.cameraCaptured(),
                "camera rejection reasons or current-frame invalidation diverged: " + rejected);
    }

    private static void captureIdentityCamera() {
        RtTerrainCaptureRuntime.captureCamera(identityCamera(), 0, 0, 0);
    }

    private static float[] identityCamera() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
