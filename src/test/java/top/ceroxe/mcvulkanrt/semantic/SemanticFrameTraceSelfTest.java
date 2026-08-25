package top.ceroxe.mcvulkanrt.semantic;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Adversarial tests for the offline semantic proof artifact. These tests keep
 * the trace small, but exercise the same submission/presentation/close
 * boundaries used by the live adapter.
 */
public final class SemanticFrameTraceSelfTest {
    private static final long CAPACITY = 1L << 20;

    private SemanticFrameTraceSelfTest() {
    }

    public static void main(String[] arguments) throws Exception {
        Path directory = Files.createTempDirectory("mcvulkanrt-semantic-trace-");
        try {
            verifyDeterministicTraceAndContentSensitivity(directory);
            verifyVerifierRejectsCorruption(directory);
            verifyCapacityIsFailClosed(directory);
            verifyLifecycleBoundaries(directory);
            System.out.println("SEMANTIC_FRAME_TRACE_OK");
        } finally {
            deleteTree(directory);
        }
    }

    private static void verifyDeterministicTraceAndContentSensitivity(Path directory) throws Exception {
        Path first = directory.resolve("first.trace");
        Path same = directory.resolve("same.trace");
        Path changedContent = directory.resolve("changed-content.trace");
        Path changedDraw = directory.resolve("changed-draw.trace");
        writeOneSubmission(first, (byte) 7, 4);
        writeOneSubmission(same, (byte) 7, 4);
        writeOneSubmission(changedContent, (byte) 8, 4);
        writeOneSubmission(changedDraw, (byte) 7, 5);
        require(Arrays.equals(Files.readAllBytes(first), Files.readAllBytes(same)),
                "equal semantic submissions produced different trace bytes");
        require(!Arrays.equals(Files.readAllBytes(first), Files.readAllBytes(changedContent)),
                "changed content produced identical trace bytes");
        require(!Arrays.equals(Files.readAllBytes(first), Files.readAllBytes(changedDraw)),
                "changed draw range produced identical trace bytes");
        SemanticFrameTraceVerifier.Result result = SemanticFrameTraceVerifier.verify(first);
        require(result.submissions() == 1L && result.presentations() == 1L && result.commands() > 0L
                        && result.terminalCommands() == 1L,
                "valid trace summary is incomplete");
    }

    private static void verifyVerifierRejectsCorruption(Path directory) throws Exception {
        Path valid = directory.resolve("valid.trace");
        writeOneSubmission(valid, (byte) 3, 4);
        byte[] bytes = Files.readAllBytes(valid);

        Path truncated = directory.resolve("truncated.trace");
        Files.write(truncated, Arrays.copyOf(bytes, bytes.length - 1));
        expectFailure(() -> SemanticFrameTraceVerifier.verify(truncated),
                "verifier accepted a truncated trace");

        Path unknown = directory.resolve("unknown.trace");
        byte[] unknownBytes = bytes.clone();
        unknownBytes[SemanticFrameTraceFormat.HEADER_BYTES] = (byte) 0x55;
        Files.write(unknown, unknownBytes);
        expectFailure(() -> SemanticFrameTraceVerifier.verify(unknown),
                "verifier accepted an unknown record type");

        Path tampered = directory.resolve("tampered.trace");
        byte[] tamperedBytes = bytes.clone();
        tamperedBytes[tamperedBytes.length - 1] ^= 0x01;
        Files.write(tampered, tamperedBytes);
        expectFailure(() -> SemanticFrameTraceVerifier.verify(tampered),
                "verifier accepted a tampered footer");

        Path appended = directory.resolve("appended.trace");
        byte[] appendedBytes = Arrays.copyOf(bytes, bytes.length + 1);
        appendedBytes[appendedBytes.length - 1] = 1;
        Files.write(appended, appendedBytes);
        expectFailure(() -> SemanticFrameTraceVerifier.verify(appended),
                "verifier accepted data after the completion footer");
    }

    private static void verifyCapacityIsFailClosed(Path directory) {
        Path target = directory.resolve("capacity.trace");
        long exactOneRecord = SemanticFrameTraceFormat.HEADER_BYTES
                + SemanticFrameTraceFormat.SUBMISSION_BYTES + SemanticFrameTraceFormat.TERMINAL_BYTES
                + SemanticFrameTraceFormat.FOOTER_BYTES;
        SemanticFrameTraceWriter writer = SemanticFrameTraceWriter.open(target, exactOneRecord);
        writer.recordSubmission(1L, 1L, 2L, 0, 1, 1L, 1, 1);
        require(Files.exists(target.resolveSibling("capacity.trace.partial")) && !Files.exists(target),
                "trace was published before completion");
        expectFailure(() -> writer.recordSubmission(2L, 1L, 3L, 0, 1, 1L, 1, 1),
                "trace capacity overflow was accepted");
        require(!Files.exists(target) && !Files.exists(target.resolveSibling("capacity.trace.partial")),
                "capacity failure left a publishable trace artifact");
    }

    private static void verifyLifecycleBoundaries(Path directory) throws Exception {
        Path duplicate = directory.resolve("duplicate.trace");
        SemanticReplayOracle oracle = newTraceOracle(duplicate);
        submitWithContent(oracle, (byte) 1);
        oracle.sealCompletedSubmissionTrace();
        expectFailure(oracle::sealCompletedSubmissionTrace, "duplicate trace seal was accepted");
        require(!Files.exists(duplicate), "duplicate seal left a published trace");

        Path unsealed = directory.resolve("unsealed.trace");
        SemanticReplayOracle unsealedOracle = newTraceOracle(unsealed);
        submitWithContent(unsealedOracle, (byte) 1);
        expectFailure(() -> unsealedOracle.commandSourceClosed(true),
                "device close accepted an unsealed submission");
        require(!Files.exists(unsealed), "unsealed close left a published trace");

        Path noPresentation = directory.resolve("no-presentation.trace");
        SemanticReplayOracle noPresentationOracle = newTraceOracle(noPresentation);
        noPresentationOracle.resourceRegistered(new SemanticResourceId(1L),
                new SemanticResourceDescriptor.Buffer(0L, 8L));
        long count = noPresentationOracle.state().currentCommandCount() + 1L;
        noPresentationOracle.submitted(1L, count);
        noPresentationOracle.sealCompletedSubmissionTrace();
        expectFailure(() -> noPresentationOracle.commandSourceClosed(true),
                "a completed trace without any presented frame was accepted");
        require(!Files.exists(noPresentation)
                        && !Files.exists(noPresentation.resolveSibling("no-presentation.trace.partial")),
                "presentation-less trace left a publishable artifact");

        Path terminalCleanup = directory.resolve("terminal-cleanup.trace");
        SemanticReplayOracle cleanupOracle = newTraceOracle(terminalCleanup);
        submitWithContent(cleanupOracle, (byte) 1);
        cleanupOracle.sealCompletedSubmissionTrace();
        cleanupOracle.resourceClosed(new SemanticResourceId(1L));
        cleanupOracle.resourceClosed(new SemanticResourceId(3L));
        cleanupOracle.resourceClosed(new SemanticResourceId(2L));
        cleanupOracle.commandSourceClosed(true);
        SemanticFrameTraceVerifier.Result cleanup = SemanticFrameTraceVerifier.verify(terminalCleanup);
        require(cleanup.terminalCommands() == 4L && cleanup.invalidatedResources() == 0,
                "terminal resource cleanup was not preserved exactly");

        Path danglingCommand = directory.resolve("dangling-command.trace");
        SemanticReplayOracle danglingOracle = newTraceOracle(danglingCommand);
        submitWithContent(danglingOracle, (byte) 1);
        danglingOracle.sealCompletedSubmissionTrace();
        danglingOracle.resourceRegistered(new SemanticResourceId(4L),
                new SemanticResourceDescriptor.Buffer(0L, 8L));
        danglingOracle.commandSourceClosed(true);
        SemanticFrameTraceVerifier.Result dangling = SemanticFrameTraceVerifier.verify(danglingCommand);
        require(dangling.terminalCommands() == 2L
                        && (dangling.terminalCommandKinds() & (1L << 1)) != 0L
                        && (dangling.terminalCommandKinds() & (1L << 32)) != 0L,
                "terminal tail did not expose all command categories");
    }

    private static void writeOneSubmission(Path target, byte value, int firstElement) throws Exception {
        SemanticReplayOracle oracle = newTraceOracle(target);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(16, 1L << 20, 256);
        SynchronousSemanticStream stream = new SynchronousSemanticStream(
                assets, new SemanticStateCatalog(8), oracle, 8);
        SemanticResourceId buffer = new SemanticResourceId(1L);
        SemanticResourceId texture = new SemanticResourceId(2L);
        SemanticResourceId view = new SemanticResourceId(3L);
        stream.registerResource(buffer, new SemanticResourceDescriptor.Buffer(0L, 4096L));
        stream.registerResource(texture, new SemanticResourceDescriptor.Texture(
                0L, SemanticFormat.RGBA8_UNORM, 1, 1, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1));
        stream.registerResource(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        ByteBuffer bytes = ByteBuffer.allocate(8);
        bytes.put(0, value);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            stream.promote(new SemanticContentSlice(buffer, 0, 0L, 8L), borrowed);
        }
        VertexLayout layout = new VertexLayout(16, 0,
                List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGBA32_FLOAT)));
        PipelineState pipeline = new PipelineState("trace-test", new PipelineState.ShaderProgram(
                "vertex", "fragment", "main", "main", Optional.of("vertex"), Optional.of("fragment"),
                Map.of(), Set.of(), List.of(), Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), Optional.empty()))),
                List.of(new PipelineState.VertexBinding(0, layout)),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM),
                        0xF, Optional.empty())), Optional.empty());
        RenderPassState pass = new RenderPassState("trace-test",
                List.of(new RenderPassState.ColorAttachment(Optional.of(view),
                        Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(false)),
                        0.0f, 0.0f, 0.0f, 0.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 1, 1),
                new RenderPassState.Viewport(0, 0, 1, 1, 0.0, 1.0));
        stream.beginRenderPass(pass);
        stream.bindPipeline(pipeline);
        stream.bindVertexBuffer(0, buffer, 0L, 1024L);
        stream.draw(0, firstElement, 3, 1, 0, false, null);
        stream.endRenderPass();
        stream.present(view, 1, 1);
        stream.submit(1L);
        oracle.sealCompletedSubmissionTrace();
        stream.closeCommandSource(true);
    }

    private static SemanticReplayOracle newTraceOracle(Path target) {
        return new SemanticReplayOracle(16, 8, target, CAPACITY);
    }

    private static void submitWithContent(SemanticReplayOracle oracle, byte value) {
        SemanticResourceId buffer = new SemanticResourceId(1L);
        SemanticResourceId texture = new SemanticResourceId(2L);
        SemanticResourceId view = new SemanticResourceId(3L);
        oracle.resourceRegistered(buffer, new SemanticResourceDescriptor.Buffer(0L, 8L));
        oracle.resourceRegistered(texture, new SemanticResourceDescriptor.Texture(
                0L, SemanticFormat.RGBA8_UNORM, 1, 1, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1));
        oracle.resourceRegistered(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        ByteBuffer bytes = ByteBuffer.allocate(8);
        bytes.put(0, value);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            oracle.resourceContentPromoted(new SemanticContentSlice(buffer, 0, 0L, 8L),
                    new ContentPromotion(1L, true, 8L, 8L), borrowed);
        }
        oracle.presented(view, 1, 1);
        long count = oracle.state().currentCommandCount() + 1L;
        oracle.submitted(1L, count);
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteTree(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException failure) {
                    throw new IllegalStateException("Cannot clean semantic trace test directory", failure);
                }
            });
        }
    }
}
