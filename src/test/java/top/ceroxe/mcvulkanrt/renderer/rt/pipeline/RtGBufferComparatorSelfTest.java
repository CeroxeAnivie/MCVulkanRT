package top.ceroxe.mcvulkanrt.renderer.rt.pipeline;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.lwjgl.util.shaderc.Shaderc;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtGBufferCaptureRequests;
import top.ceroxe.mcvulkanrt.renderer.oracle.RtGBufferArtifactWriter;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorComparator;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshot;
import top.ceroxe.mcvulkanrt.renderer.oracle.ForwardColorSnapshotCodec;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

/** Dependency-free semantic G-buffer diff contracts. */
public final class RtGBufferComparatorSelfTest {
    private RtGBufferComparatorSelfTest() {
    }

    public static void main(String[] args) {
        acceptsDepthWithinTolerance();
        reportsFirstSemanticPixelDifference();
        deeplyOwnsAttachments();
        roundTripsDiagnosticArtifact();
        decodesGpuDiagnosticLayout();
        compilesDiagnosticShaderVariant();
        boundsFailureCaptureRequests();
        writesJoinableFailureArtifact();
        rejectsCrossFrameFailureArtifact();
        supportsGeometryOnlyComparison();
    }

    private static void acceptsDepthWithinTolerance() {
        RtGBufferSnapshot expected = snapshot(1.0F, 7, 8, 9, 10, 11);
        RtGBufferSnapshot actual = snapshot(1.0005F, 7, 8, 9, 10, 11);
        require(RtGBufferComparator.compare(expected, actual, 0.001F).matches(), "depth tolerance must be honored");
    }

    private static void reportsFirstSemanticPixelDifference() {
        RtGBufferComparator.Result result = RtGBufferComparator.compare(
                snapshot(1.0F, 7, 8, 9, 10, 11),
                snapshot(1.0F, 12, 8, 9, 10, 11),
                0.0F
        );
        require(!result.matches(), "material change must fail comparison");
        require("materialId".equals(result.firstDifference().field()) && result.firstDifference().pixelIndex() == 0,
                "first material mismatch must retain pixel identity");
    }

    private static void deeplyOwnsAttachments() {
        float[] depth = new float[]{1.0F};
        RtGBufferSnapshot snapshot = new RtGBufferSnapshot(1L, 1, 1, depth, new int[]{0}, new int[]{0}, new int[]{0}, new int[]{0}, new byte[]{0});
        depth[0] = 5.0F;
        require(snapshot.depth()[0] == 1.0F, "G-buffer must deeply own attachment arrays");
    }

    private static void roundTripsDiagnosticArtifact() {
        RtGBufferSnapshot snapshot = snapshot(1.0F, 7, 8, 9, 10, 11);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            RtGBufferSnapshotCodec.write(snapshot, output);
            RtGBufferSnapshot decoded = RtGBufferSnapshotCodec.read(new ByteArrayInputStream(output.toByteArray()));
            require(RtGBufferComparator.compare(snapshot, decoded, 0.0F).matches(),
                    "G-buffer codec must preserve all semantic attachments");
        } catch (IOException failure) {
            throw new AssertionError("G-buffer artifact codec failed", failure);
        }
    }

    private static void decodesGpuDiagnosticLayout() {
        ByteBuffer bytes = ByteBuffer.allocate(8 * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(Float.floatToRawIntBits(3.5F));
        bytes.putInt(0x10203040);
        bytes.putInt(0x88776655);
        bytes.putInt(42);
        bytes.putInt(0x44332211);
        bytes.putInt(2);
        bytes.putInt(0);
        bytes.putInt(0);
        RtGBufferSnapshot snapshot = RtGBufferSnapshot.capture(bytes.array(), 1, 1, 9L);
        require(snapshot.depth()[0] == 3.5F, "diagnostic depth must decode as little-endian float bits");
        require(snapshot.normalOct16()[0] == 0x10203040, "diagnostic normal must decode");
        require(snapshot.materialIds()[0] == 42, "diagnostic material must decode");
        require(snapshot.cameraMediumIds()[0] == 2, "diagnostic camera medium must decode");
    }

    private static void compilesDiagnosticShaderVariant() {
        require(RtRayTracingPipeline.compileDiagnosticShaderForVerification(
                "assets/mcvulkanrt/shaders/bootstrap.rgen", Shaderc.shaderc_raygen_shader).length > 0,
                "diagnostic raygen shader must compile");
        require(RtRayTracingPipeline.compileDiagnosticShaderForVerification(
                "assets/mcvulkanrt/shaders/bootstrap.rmiss", Shaderc.shaderc_miss_shader).length > 0,
                "diagnostic miss shader must compile");
        require(RtRayTracingPipeline.compileDiagnosticShaderForVerification(
                "assets/mcvulkanrt/shaders/bootstrap.rchit", Shaderc.shaderc_closesthit_shader).length > 0,
                "diagnostic closest-hit shader must compile");
        require(RtRayTracingPipeline.compileDiagnosticShaderForVerification(
                "assets/mcvulkanrt/shaders/bootstrap.rahit", Shaderc.shaderc_anyhit_shader).length > 0,
                "diagnostic any-hit shader must compile");
    }

    private static void boundsFailureCaptureRequests() {
        String property = RtGBufferCaptureRequests.ENABLED_PROPERTY;
        String previous = System.getProperty(property);
        try {
            RtGBufferCaptureRequests.claim();
            System.clearProperty(property);
            require(!RtGBufferCaptureRequests.request("disabled"), "disabled diagnostics must not queue a readback");
            System.setProperty(property, "true");
            require(RtGBufferCaptureRequests.request("first"), "first failure must claim the empty mailbox");
            require(!RtGBufferCaptureRequests.request("second"), "duplicate failures must not create a queue");
            String request = RtGBufferCaptureRequests.claim();
            require("first".equals(request), "mailbox must retain the first causal reason");
            RtGBufferCaptureRequests.restore(request);
            require("first".equals(RtGBufferCaptureRequests.claim()), "failed submission must restore its diagnostic request");
        } finally {
            RtGBufferCaptureRequests.claim();
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void writesJoinableFailureArtifact() {
        try {
            Path directory = Files.createTempDirectory("mcvulkanrt-gbuffer-");
            try {
                RtGBufferSnapshot expected = snapshot(1.0F, 7, 8, 9, 10, 11);
                RtFrameSnapshot frame = RtFrameSnapshot.capture(
                        new byte[]{1, 2, 3, 4}, 1, 1, expected.frameStateSequence());
                RtGBufferArtifactWriter.Artifact artifact = RtGBufferArtifactWriter.write(
                        directory,
                        "sectionTrace:positions\nignored",
                        expected,
                        frame,
                        12L,
                        11L,
                        Map.of(new SectionKey(3, -2, 1), 19L)
                );
                try (var input = Files.newInputStream(artifact.gBuffer())) {
                    require(RtGBufferComparator.compare(expected, RtGBufferSnapshotCodec.read(input), 0.0F).matches(),
                            "published G-buffer must remain decodable");
                }
                try (var input = Files.newInputStream(artifact.forwardColor())) {
                    require(ForwardColorComparator.compare(
                                    ForwardColorSnapshot.fromRtFrame(frame),
                                    ForwardColorSnapshotCodec.read(input),
                                    0).matches(),
                            "published final color must remain decodable");
                }
                String manifest = Files.readString(artifact.manifest());
                require(manifest.contains("reason=sectionTrace:positions ignored"), "manifest reason must be single-line");
                require(manifest.contains("section=3,-2,1@19"), "manifest must join pixels to section revisions");
            } finally {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException failure) {
                            throw new AssertionError("failed to clean G-buffer artifact", failure);
                        }
                    });
                }
            }
        } catch (IOException failure) {
            throw new AssertionError("G-buffer artifact test failed", failure);
        }
    }

    private static void supportsGeometryOnlyComparison() {
        RtGBufferSnapshot expected = snapshot(1.0F, 7, 8, 9, 10, 11);
        RtGBufferSnapshot differentShading = snapshot(1.0F, 7, 8, 99, 100, 12);
        require(RtGBufferComparator.compare(expected, differentShading, 0.0F,
                        RtGBufferComparator.Fields.geometry()).matches(),
                "geometry mode must isolate depth/material/normal from shading fields");
        require(!RtGBufferComparator.compare(expected, differentShading, 0.0F,
                        RtGBufferComparator.Fields.all()).matches(),
                "full mode must retain shading and medium comparison");
    }

    private static void rejectsCrossFrameFailureArtifact() {
        try {
            Path directory = Files.createTempDirectory("mcvulkanrt-cross-frame-gbuffer-");
            try {
                RtGBufferSnapshot gBuffer = snapshot(1.0F, 7, 8, 9, 10, 11);
                RtFrameSnapshot wrongFrame = RtFrameSnapshot.capture(new byte[]{1, 2, 3, 4}, 1, 1, 2L);
                try {
                    RtGBufferArtifactWriter.write(
                            directory, "cross-frame", gBuffer, wrongFrame, 1L, 1L, Map.of());
                    throw new AssertionError("cross-frame diagnostic bundle must be rejected");
                } catch (IllegalArgumentException expected) {
                    require(expected.getMessage().contains("same frame"),
                            "cross-frame rejection must identify its violated invariant");
                }
            } finally {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException failure) {
                            throw new AssertionError("failed to clean cross-frame artifact", failure);
                        }
                    });
                }
            }
        } catch (IOException failure) {
            throw new AssertionError("cross-frame artifact test failed", failure);
        }
    }

    private static RtGBufferSnapshot snapshot(float depth, int material, int normal, int albedo, int emissive, int medium) {
        return new RtGBufferSnapshot(1L, 1, 1, new float[]{depth}, new int[]{normal}, new int[]{albedo},
                new int[]{material}, new int[]{emissive}, new byte[]{(byte) medium});
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
