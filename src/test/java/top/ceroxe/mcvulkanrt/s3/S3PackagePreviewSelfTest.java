package top.ceroxe.mcvulkanrt.s3;

import top.ceroxe.mcvulkanrt.semantic.SemanticEventArena;
import top.ceroxe.mcvulkanrt.semantic.SemanticEventType;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.MatrixLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticRenderPassClearValues;
import top.ceroxe.mcvulkanrt.semantic.NativeReadLease;
import top.ceroxe.mcvulkanrt.semantic.SemanticAttachmentFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticBufferRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticColorTarget;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnedRange;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipBinding;
import top.ceroxe.mcvulkanrt.semantic.SemanticOwnershipSnapshot;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineBindingFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticPipelineFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticShaderInterface;
import top.ceroxe.mcvulkanrt.semantic.SemanticStageInterfaceFacts;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexAttribute;
import top.ceroxe.mcvulkanrt.semantic.SemanticVertexBinding;

import java.nio.ByteBuffer;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;

/** Host-side proof that S3 consumes a package and exposes a browser stream. */
public final class S3PackagePreviewSelfTest {
    private S3PackagePreviewSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        testDirectDrawPlan();
        final int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        System.setProperty("mcvulkanrt.s3.enabled", "true");
        System.setProperty("mcvulkanrt.s3.port", Integer.toString(port));
        try {
            S3PackagePreviewRuntime.acceptPublishedForTesting(
                    SemanticFramePackage.rejected(0L, "warm-up package is intentionally incomplete"));
            SemanticEventArena arena = new SemanticEventArena();
            float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
            arena.append(SemanticEventType.VIEW_MATRIX, 0L, 0L, 0L, 0L,
                    new SemanticViewState(MatrixLayout.COLUMN_MAJOR, identity, identity,
                            0.0, 0.0, 0.0, 0.0f, 0.0f, 100.0f), null);
            arena.append(SemanticEventType.RENDER_PASS_BEGIN, 1L, 0L, 0L, 0L,
                    new SemanticRenderPassFacts(0, 0, 640, 360, new long[0], 0L, new long[0], 0L,
                            true, true, false), new SemanticRenderPassClearValues(new float[0], 1.0, false));
            arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
            arena.append(SemanticEventType.PRESENT, 7L, 640L, 360L, 0L,
                    System.nanoTime(), 0L, 0L, null, null);
            arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
            SemanticFramePackage packageValue = SemanticFramePackage.seal(1L, arena.seal());
            S3PackageRenderPlan plan = S3PackageRenderPlan.translate(packageValue);
            require(plan.presentNanos() > 0L, "S3 plan lost the source present timestamp");
            require(plan.operations().size() == 2, "S3 plan changed the empty pass operation order");
            S3PackagePreviewRuntime.acceptPublishedForTesting(packageValue);

            String status = null;
            for (int attempt = 0; attempt < 50; attempt++) {
                Thread.sleep(20L);
                status = get("http://127.0.0.1:" + port + "/status");
                if (status.contains("\"packageId\":" + packageValue.packageId())) break;
            }
            require(status != null && status.contains("\"packageId\":" + packageValue.packageId()),
                    "S3 status did not publish package id: " + status);
            require(status.contains("\"incompletePackages\":1"),
                    "S3 did not account for the incomplete warm-up package: " + status);
            require(status.contains("\"source\":\"G2 SemanticFramePackage only\""),
                    "S3 status did not declare package-only source: " + status);

            HttpURLConnection stream = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/stream.mjpeg")
                    .toURL().openConnection();
            stream.setConnectTimeout(1000);
            stream.setReadTimeout(1000);
            require(stream.getResponseCode() == 200, "S3 stream status was " + stream.getResponseCode());
            byte[] header = stream.getInputStream().readNBytes(128);
            stream.disconnect();
            String headerText = new String(header, StandardCharsets.ISO_8859_1);
            require(headerText.contains("--frame") || headerText.contains("Content-Type: image/jpeg"),
                    "S3 stream did not emit an MJPEG frame");

            boolean rejected = false;
            try {
                S3PackageRenderPlan.translate(SemanticFramePackage.rejected(2L, "test rejection"));
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            require(rejected, "S3 plan accepted a rejected package");
            System.out.println("S3_PACKAGE_PREVIEW_OK package=" + packageValue.packageId()
                    + " statusBytes=" + status.length());
        } finally {
            S3PackagePreviewRuntime.stop();
        }
    }

    private static void testDirectDrawPlan() {
        SemanticEventArena arena = new SemanticEventArena();
        NativeReadLease payload = NativeReadLease.owned(ByteBuffer.allocate(36), 36);
        SemanticBufferRange range = new SemanticBufferRange(7L, 0L, 36L, 1L);
        SemanticOwnedRange owned = new SemanticOwnedRange(range, payload);
        SemanticOwnershipSnapshot snapshot = new SemanticOwnershipSnapshot(7L, 1L,
                new SemanticOwnedRange[]{owned});
        SemanticOwnershipBinding ownership = new SemanticOwnershipBinding(range, snapshot);
        arena.append(SemanticEventType.BUFFER_WRITE, 7L, 0L, 36L, 0L, payload, owned);
        arena.append(SemanticEventType.RESOURCE_GENERATION, 20L, 1L, 0L, 0L, null, null);
        float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        arena.append(SemanticEventType.VIEW_MATRIX, 0L, 0L, 0L, 0L,
                new SemanticViewState(MatrixLayout.COLUMN_MAJOR, identity, identity,
                        0.0, 0.0, 0.0, 0.0f, 0.0f, 100.0f), null);
        arena.append(SemanticEventType.RENDER_PASS_BEGIN, 9L, 1L, 0L, 0L,
                new SemanticRenderPassFacts(0, 0, 1, 1, new long[]{20L}, 0L,
                        new long[]{1L}, 0L, true, true, false),
                new SemanticRenderPassClearValues(new float[]{0, 0, 0, 1}, 1.0, false));
        SemanticPipelineFacts pipeline = new SemanticPipelineFacts("test:pipeline", "test:vertex",
                "test:fragment", "TRIANGLES", false, "FILL", "NONE", false,
                0.0f, 0.0f, new SemanticColorTarget[]{new SemanticColorTarget("RGBA8_UNORM", 15, "NONE")});
        SemanticShaderInterface shader = new SemanticShaderInterface(
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
                new String[0], new int[0], new int[0], 12L);
        SemanticPipelineBindingFacts binding = new SemanticPipelineBindingFacts(pipeline, shader,
                SemanticStageInterfaceFacts.empty(),
                "#version 330\\nvoid main() { gl_Position = vec4(0.0); }",
                "#version 330\\nout vec4 Color; void main() { Color = vec4(1.0); }");
        arena.append(SemanticEventType.PIPELINE_PREPARE, 10L, 11L, 0L, 0L, pipeline, null);
        arena.append(SemanticEventType.SHADER_PREPARE, 11L, 0L, 1L, 0L, shader, null);
        arena.append(SemanticEventType.PIPELINE_BIND, 9L, 10L, 11L, 12L, Long.valueOf(1L), binding);
        SemanticVertexBinding vertex = new SemanticVertexBinding(range, snapshot, 12, 0, -1, -1,
                new SemanticVertexAttribute[]{new SemanticVertexAttribute("Position", 0, "RGB32_FLOAT")});
        arena.append(SemanticEventType.VERTEX_BIND, 9L, 0L, 7L, 0L, 36L, 1L, 12L, ownership, vertex);
        arena.appendDirectDraw(9L, 0, 0, 3, -1, 1, 0);
        arena.append(SemanticEventType.ATTACHMENT_CHECKPOINT, 20L, 1L, 1L, 9L,
                new SemanticAttachmentFacts(20L, 1L, true, 1L, 9L, 1L, 1L), null);
        arena.append(SemanticEventType.RENDER_PASS_END, 0L, 0L, 0L, 0L, null, null);
        arena.append(SemanticEventType.PRESENT, 20L, 1L, 1L, 0L,
                System.nanoTime(), 0L, 0L, null, null);
        arena.append(SemanticEventType.SUBMIT, 1L, 0L, 0L, 0L, null, null);
        SemanticFramePackage packageValue = SemanticFramePackage.seal(1L, arena.seal());
        require(packageValue.complete(), "direct-draw package fixture was rejected: "
                + packageValue.firstRejectionReason() + " oracle="
                + top.ceroxe.mcvulkanrt.semantic.SemanticReplayOracle.verify(packageValue).failure());
        S3PackageRenderPlan plan = S3PackageRenderPlan.translate(packageValue);
        require(plan.drawCount() == 1 && plan.operations().size() == 3,
                "S3 did not expand one direct draw into the ordered plan");
        require(plan.operations().get(1) instanceof S3PackageRenderPlan.Draw,
                "S3 plan lost the direct draw operation");
    }

    private static String get(String address) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
        connection.setConnectTimeout(1000);
        connection.setReadTimeout(1000);
        try (var input = connection.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
