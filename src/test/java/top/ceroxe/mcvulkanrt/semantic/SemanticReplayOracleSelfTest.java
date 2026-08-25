package top.ceroxe.mcvulkanrt.semantic;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.Buffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Executor;

/** Independent contract tests for the synchronous semantic replay device. */
public final class SemanticReplayOracleSelfTest {
    private SemanticReplayOracleSelfTest() {
    }

    public static void main(String[] args) {
        verifyDynamicUniformScope();
        verifyIndexedAndNonIndexedRanges();
        verifyIndirectPacketRange();
        verifyContentVersionsAndPostSubmitRelease();
        verifyBorrowedContentOnlyAdvancesOnChange();
        verifyFingerprintDeterminism();
        verifyBorrowedBytesAffectFullObservationDigest();
        verifyPromotedBytesAffectFullObservationDigest();
        verifyStaleIndexBindingRemainsLegalForNonIndexedDraw();
        verifyAttachmentWritesAdvanceVersionsAndRetainViewedStorage();
        verifyResolveWritesAndAttachmentAspects();
        verifyResolveAttachmentLifetime();
        verifySourceCloseClearsReplayResources();
        verifyOracleRetainsNoHistoryOrBorrowedBuffers();
        System.out.println("SEMANTIC_REPLAY_ORACLE_OK");
    }

    private static void verifyDynamicUniformScope() {
        Fixture fixture = new Fixture(false);
        fixture.stream.beginRenderPass(fixture.pass);
        fixture.bindCommon(false);
        fixture.stream.bindUniform("Frame", fixture.uniform, 0L, 256L);
        fixture.stream.bindDynamicUniform("Frame", fixture.uniform, 64L, 128L);
        fixture.stream.draw(0, 0, 6, 1, 0, false, null);
        require(fixture.stream.matchesCurrentUniform("Frame", fixture.uniform, 0L, 256L),
                "dynamic uniform was not restored in the stream");
        fixture.stream.endRenderPass();
        fixture.stream.present(fixture.view, 16, 16);
        fixture.stream.submit(1L);
        require(!fixture.oracle.state().dynamicUniformPending(), "oracle retained a draw-local uniform");

        Fixture escaped = new Fixture(false);
        escaped.stream.beginRenderPass(escaped.pass);
        escaped.bindCommon(false);
        escaped.stream.bindUniform("Frame", escaped.uniform, 0L, 256L);
        escaped.stream.bindDynamicUniform("Frame", escaped.vertex, 64L, 128L);
        expectFailure(() -> escaped.stream.closeResource(escaped.uniform),
                "dynamic-uniform backup resource was closed while still referenced");
    }

    private static void verifyIndexedAndNonIndexedRanges() {
        Fixture nonIndexed = new Fixture(false);
        nonIndexed.stream.beginRenderPass(nonIndexed.pass);
        nonIndexed.bindCommon(false);
        nonIndexed.stream.draw(0, 4, 12, 2, 3, false, null);
        nonIndexed.stream.endRenderPass();
        nonIndexed.stream.present(nonIndexed.view, 16, 16);
        nonIndexed.stream.submit(1L);

        Fixture indexed = new Fixture(false);
        indexed.stream.beginRenderPass(indexed.pass);
        indexed.bindCommon(true);
        indexed.stream.draw(7, 4, 12, 2, 3, true, SemanticDrawState.IndexEncoding.UINT16);
        indexed.stream.endRenderPass();
        indexed.stream.present(indexed.view, 16, 16);
        indexed.stream.submit(1L);

        require(nonIndexed.oracle.state().lastSubmissionCommandCount() > 0L
                        && indexed.oracle.state().lastSubmissionCommandCount() > 0L,
                "draw range submissions were not replayed");
        require(nonIndexed.oracle.lastSubmissionFingerprint() != indexed.oracle.lastSubmissionFingerprint(),
                "indexed and non-indexed draw semantics collapsed to one digest");
    }

    private static void verifyIndirectPacketRange() {
        Fixture fixture = new Fixture(false);
        ByteBuffer commands = ByteBuffer.allocate(60).order(java.nio.ByteOrder.nativeOrder());
        for (int index = 0; index < 3; ++index) {
            commands.putInt(6).putInt(1).putInt(0).putInt(0).putInt(0);
        }
        commands.flip();
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(commands)) {
            fixture.stream.promote(new SemanticContentSlice(fixture.indirect, 0, 32L, 60L), borrowed);
        }
        fixture.stream.beginRenderPass(fixture.pass);
        fixture.bindCommon(true);
        fixture.stream.indirectDraw(fixture.indirect, 32L, 3, true, SemanticDrawState.IndexEncoding.UINT16);
        fixture.stream.endRenderPass();
        fixture.stream.present(fixture.view, 16, 16);
        fixture.stream.submit(1L);
        SemanticReplayOracle.State state = fixture.oracle.state();
        require(state.lastSubmissionCommandCount() > 0L && !state.renderPassActive(),
                "indirect packet did not close its pass in the oracle");
    }

    private static void verifyContentVersionsAndPostSubmitRelease() {
        Fixture fixture = new Fixture(false);
        ByteBuffer bytes = ByteBuffer.allocate(32);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            fixture.stream.promote(new SemanticContentSlice(fixture.vertex, 0, 0L, 32L), borrowed);
        }
        fixture.stream.copy(new SemanticContentSlice(fixture.vertex, 0, 0L, 32L),
                new SemanticContentSlice(fixture.uniform, 0, 0L, 32L));
        fixture.stream.markExternallyModified(fixture.uniform);
        fixture.stream.submit(1L);
        SemanticResourceId transientResource = new SemanticResourceId(90L);
        fixture.stream.registerResource(transientResource, new SemanticResourceDescriptor.Buffer(0L, 32L));
        fixture.stream.submit(2L);
        fixture.stream.releaseResourceAfterSubmission(transientResource);
        SemanticReplayOracle.State state = fixture.oracle.state();
        require(state.submissions() == 2L && state.currentCommandCount() == 0L,
                "post-submit release polluted the next command count");

        expectFailure(() -> fixture.stream.markExternallyModified(transientResource),
                "closed post-submit resource remained usable");
    }

    private static void verifyBorrowedContentOnlyAdvancesOnChange() {
        Fixture fixture = new Fixture(true);
        SemanticContentSlice slice = new SemanticContentSlice(fixture.vertex, 0, 0L, 8L);
        ByteBuffer first = ByteBuffer.allocate(8);
        first.put(0, (byte) 7);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(first)) {
            require(fixture.stream.borrow(slice, borrowed) == 1L,
                    "first borrowed content did not establish revision one");
        }
        ByteBuffer same = ByteBuffer.allocate(8);
        same.put(0, (byte) 7);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(same)) {
            require(fixture.stream.borrow(slice, borrowed) == 1L,
                    "unchanged borrowed content advanced its revision");
        }
        ByteBuffer changed = ByteBuffer.allocate(8);
        changed.put(0, (byte) 9);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(changed)) {
            require(fixture.stream.borrow(slice, borrowed) == 2L,
                    "changed borrowed content did not advance its revision");
        }
    }

    private static void verifyFingerprintDeterminism() {
        long first = drawDigest(4);
        long second = drawDigest(4);
        long changed = drawDigest(5);
        require(first == second, "equal semantic submissions produced different digests");
        require(first != changed, "changed draw range did not change the digest");
    }

    private static void verifyBorrowedBytesAffectFullObservationDigest() {
        long first = borrowedDigest((byte)1);
        long same = borrowedDigest((byte)1);
        long changed = borrowedDigest((byte)2);
        require(first == same, "equal borrowed content produced different full-observation digests");
        require(first != changed, "changed borrowed content did not change full-observation digest");
    }

    private static void verifyPromotedBytesAffectFullObservationDigest() {
        long first = promotedDigest((byte)1);
        long same = promotedDigest((byte)1);
        long changed = promotedDigest((byte)2);
        require(first == same, "equal promoted content produced different full-observation digests");
        require(first != changed, "changed promoted content did not change full-observation digest");
    }

    private static void verifyStaleIndexBindingRemainsLegalForNonIndexedDraw() {
        Fixture fixture = new Fixture(false);
        fixture.stream.beginRenderPass(fixture.pass);
        fixture.bindCommon(true);
        fixture.stream.draw(0, 0, 6, 1, 0, false, null);
        fixture.stream.endRenderPass();
        fixture.stream.present(fixture.view, 16, 16);
        fixture.stream.submit(1L);
        require(fixture.oracle.state().submissions() == 1L,
                "non-indexed draw with a residual index binding was rejected");
    }

    private static void verifyAttachmentWritesAdvanceVersionsAndRetainViewedStorage() {
        Fixture fixture = new Fixture(false);
        RenderPassState clearPass = new RenderPassState("clear", List.of(
                new RenderPassState.ColorAttachment(Optional.of(fixture.view),
                        Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(true)),
                        0.25f, 0.5f, 0.75f, 1.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        fixture.stream.beginRenderPass(clearPass);
        require(fixture.assets.contentVersion(fixture.texture) == 1L,
                "pass clear did not advance the color attachment version");
        fixture.bindCommon(false);
        fixture.stream.draw(0, 0, 3, 1, 0, false, null);
        require(fixture.assets.contentVersion(fixture.texture) == 2L,
                "physical draw did not advance the color attachment version");
        fixture.stream.endRenderPass();
        fixture.stream.present(fixture.view, 16, 16);
        fixture.stream.submit(1L);

        Fixture retainedView = new Fixture(false);
        retainedView.stream.closeResource(retainedView.texture);
        retainedView.stream.beginRenderPass(retainedView.pass);
        retainedView.bindCommon(false);
        retainedView.stream.draw(0, 0, 3, 1, 0, false, null);
        retainedView.stream.endRenderPass();
        retainedView.stream.present(retainedView.view, 16, 16);
        retainedView.stream.submit(1L);
        require(retainedView.oracle.state().submissions() == 1L,
                "render-target write through a live view lost retained texture storage");
    }

    private static void verifyResolveWritesAndAttachmentAspects() {
        Fixture fixture = new Fixture(false);
        SemanticResourceId colorResolveTexture = new SemanticResourceId(8L);
        SemanticResourceId colorResolveView = new SemanticResourceId(9L);
        SemanticResourceId colorSourceTexture = new SemanticResourceId(14L);
        SemanticResourceId colorSourceView = new SemanticResourceId(15L);
        SemanticResourceId depthTexture = new SemanticResourceId(10L);
        SemanticResourceId depthView = new SemanticResourceId(11L);
        SemanticResourceId depthResolveTexture = new SemanticResourceId(12L);
        SemanticResourceId depthResolveView = new SemanticResourceId(13L);
        fixture.stream.registerResource(colorResolveTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));
        fixture.stream.registerResource(colorResolveView,
                new SemanticResourceDescriptor.TextureView(colorResolveTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        fixture.stream.registerResource(colorSourceTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 4));
        fixture.stream.registerResource(colorSourceView,
                new SemanticResourceDescriptor.TextureView(colorSourceTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        fixture.stream.registerResource(depthTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.D32_FLOAT, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 4));
        fixture.stream.registerResource(depthView, new SemanticResourceDescriptor.TextureView(depthTexture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.DEPTH));
        fixture.stream.registerResource(depthResolveTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.D32_FLOAT, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));
        fixture.stream.registerResource(depthResolveView,
                new SemanticResourceDescriptor.TextureView(depthResolveTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.DEPTH));

        RenderPassState.AttachmentLifecycle colorLifecycle = new RenderPassState.AttachmentLifecycle(
                RenderPassState.LoadOperation.LOAD, RenderPassState.StoreOperation.DISCARD,
                Optional.of(colorResolveView), 4);
        RenderPassState.AttachmentLifecycle depthLifecycle = new RenderPassState.AttachmentLifecycle(
                RenderPassState.LoadOperation.LOAD, RenderPassState.StoreOperation.DISCARD,
                Optional.of(depthResolveView), 4);
        RenderPassState resolvePass = new RenderPassState("resolve", List.of(
                new RenderPassState.ColorAttachment(Optional.of(colorSourceView), Optional.of(colorLifecycle),
                        0.0f, 0.0f, 0.0f, 0.0f)), Optional.of(
                new RenderPassState.DepthAttachment(depthView, depthLifecycle, 0.0)),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        fixture.stream.beginRenderPass(resolvePass);
        fixture.stream.endRenderPass();
        require(fixture.assets.contentVersion(colorSourceTexture) == 1L
                        && fixture.assets.contentVersion(depthTexture) == 1L,
                "discarded source attachments did not advance their invalidation versions");
        require(fixture.assets.contentVersion(colorResolveTexture) == 1L
                        && fixture.assets.contentVersion(depthResolveTexture) == 1L,
                "pass resolve did not advance both resolve-target versions");
        fixture.stream.present(colorResolveView, 16, 16);
        fixture.stream.submit(1L);
        require(fixture.oracle.state().submissions() == 1L,
                "resolve-target writes diverged from replay command boundaries");

        Fixture wrongColor = new Fixture(false);
        SemanticResourceId wrongDepthTexture = new SemanticResourceId(10L);
        SemanticResourceId wrongDepthView = new SemanticResourceId(11L);
        wrongColor.stream.registerResource(wrongDepthTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.D32_FLOAT, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));
        wrongColor.stream.registerResource(wrongDepthView,
                new SemanticResourceDescriptor.TextureView(wrongDepthTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.DEPTH));
        RenderPassState invalidColorPass = new RenderPassState("invalid-color", List.of(
                new RenderPassState.ColorAttachment(Optional.of(wrongDepthView),
                        Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(false)),
                        0.0f, 0.0f, 0.0f, 0.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        expectFailure(() -> wrongColor.stream.beginRenderPass(invalidColorPass),
                "depth texture was accepted as a color attachment");

        Fixture wrongDepth = new Fixture(false);
        RenderPassState invalidDepthPass = new RenderPassState("invalid-depth", List.of(), Optional.of(
                new RenderPassState.DepthAttachment(wrongDepth.view,
                        RenderPassState.AttachmentLifecycle.singleSampledStored(false), 0.0)),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        expectFailure(() -> wrongDepth.stream.beginRenderPass(invalidDepthPass),
                "color texture was accepted as a depth attachment");
    }

    private static void verifyResolveAttachmentLifetime() {
        Fixture fixture = new Fixture(false);
        SemanticResourceId resolveTexture = new SemanticResourceId(8L);
        SemanticResourceId resolveView = new SemanticResourceId(9L);
        SemanticResourceId sourceTexture = new SemanticResourceId(14L);
        SemanticResourceId sourceView = new SemanticResourceId(15L);
        fixture.stream.registerResource(sourceTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 4));
        fixture.stream.registerResource(sourceView,
                new SemanticResourceDescriptor.TextureView(sourceTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        fixture.stream.registerResource(resolveTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));
        fixture.stream.registerResource(resolveView,
                new SemanticResourceDescriptor.TextureView(resolveTexture, 0, 1, 0, 1,
                        SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        RenderPassState.AttachmentLifecycle lifecycle = new RenderPassState.AttachmentLifecycle(
                RenderPassState.LoadOperation.LOAD, RenderPassState.StoreOperation.STORE,
                Optional.of(resolveView), 4);
        RenderPassState pass = new RenderPassState("resolve-lifetime", List.of(
                new RenderPassState.ColorAttachment(Optional.of(sourceView), Optional.of(lifecycle),
                        0.0f, 0.0f, 0.0f, 0.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        fixture.stream.beginRenderPass(pass);
        // A rejected command cannot be followed by a submit on the same
        // stream; the isolated fixture makes that invalid continuation
        // impossible while still proving the active resolve dependency gate.
        expectFailure(() -> fixture.stream.closeResource(resolveView),
                "active color resolve view was closed before the pass ended");
    }

    private static void verifySourceCloseClearsReplayResources() {
        Fixture fixture = new Fixture(false);
        fixture.stream.submit(1L);
        fixture.stream.closeCommandSource(false);
        fixture.stream.closeCommandSource(true);
        SemanticReplayOracle.State state = fixture.oracle.state();
        require(state.sourceClosed() && state.retainedResources() == 0,
                "source close retained replay resources");
    }

    private static void verifyOracleRetainsNoHistoryOrBorrowedBuffers() {
        for (Field field : SemanticReplayOracle.class.getDeclaredFields()) {
            Class<?> type = field.getType();
            require(!Buffer.class.isAssignableFrom(type), "oracle retains a byte buffer: " + field);
            require(!Queue.class.isAssignableFrom(type), "oracle owns a queue: " + field);
            require(!Executor.class.isAssignableFrom(type), "oracle owns an executor: " + field);
            require(!List.class.isAssignableFrom(type), "oracle owns a command list: " + field);
            require(!field.getName().toLowerCase().contains("history"), "oracle declares command history: " + field);
        }
        boolean hasResourceMap = false;
        for (Field field : SemanticReplayResources.class.getDeclaredFields()) {
            if (Map.class.isAssignableFrom(field.getType())) hasResourceMap = true;
        }
        require(hasResourceMap, "oracle has no bounded current resource registry");
    }

    private static long drawDigest(int firstElement) {
        Fixture fixture = new Fixture(false);
        fixture.stream.beginRenderPass(fixture.pass);
        fixture.bindCommon(false);
        fixture.stream.draw(0, firstElement, 12, 1, 0, false, null);
        fixture.stream.endRenderPass();
        fixture.stream.present(fixture.view, 16, 16);
        fixture.stream.submit(1L);
        return fixture.oracle.lastSubmissionFingerprint();
    }

    private static long borrowedDigest(byte value) {
        Fixture fixture = new Fixture(true);
        ByteBuffer data = ByteBuffer.allocate(8);
        data.put(0, value);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(data)) {
            fixture.stream.borrow(new SemanticContentSlice(fixture.vertex, 0, 0L, 8L), borrowed);
        }
        fixture.stream.submit(1L);
        return fixture.oracle.lastSubmissionFingerprint();
    }

    private static long promotedDigest(byte value) {
        Fixture fixture = new Fixture(true);
        ByteBuffer data = ByteBuffer.allocate(8);
        data.put(0, value);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(data)) {
            fixture.stream.promote(new SemanticContentSlice(fixture.vertex, 0, 0L, 8L), borrowed);
        }
        fixture.stream.submit(1L);
        return fixture.oracle.lastSubmissionFingerprint();
    }

    private static final class Fixture {
        private final SemanticResourceId vertex = new SemanticResourceId(1L);
        private final SemanticResourceId uniform = new SemanticResourceId(2L);
        private final SemanticResourceId index = new SemanticResourceId(3L);
        private final SemanticResourceId texture = new SemanticResourceId(4L);
        private final SemanticResourceId view = new SemanticResourceId(5L);
        private final SemanticResourceId sampler = new SemanticResourceId(6L);
        private final SemanticResourceId indirect = new SemanticResourceId(7L);
        private final OwnedSemanticAssets assets = new OwnedSemanticAssets(32, 1L << 20, 256);
        private final SemanticReplayOracle oracle;
        private final SynchronousSemanticStream stream;
        private final RenderPassState pass;
        private final PipelineState pipeline;

        private Fixture(boolean includeBytes) {
            oracle = new SemanticReplayOracle(32, includeBytes);
            stream = new SynchronousSemanticStream(assets, new SemanticStateCatalog(16), oracle, 16);
            stream.registerResource(vertex, new SemanticResourceDescriptor.Buffer(0L, 4096L));
            stream.registerResource(uniform, new SemanticResourceDescriptor.Buffer(0L, 4096L));
            stream.registerResource(index, new SemanticResourceDescriptor.Buffer(0L, 4096L));
            stream.registerResource(texture,
                    new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                            SemanticTextureDimension.TEXTURE_2D, 1, 1));
            stream.registerResource(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                    SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
            stream.registerResource(sampler, new SemanticResourceDescriptor.Sampler(
                    SemanticResourceDescriptor.AddressMode.REPEAT, SemanticResourceDescriptor.AddressMode.REPEAT,
                    SemanticResourceDescriptor.FilterMode.LINEAR, SemanticResourceDescriptor.FilterMode.LINEAR,
                    1, OptionalDouble.empty()));
            stream.registerResource(indirect, new SemanticResourceDescriptor.Buffer(0L, 4096L));
            VertexLayout layout = new VertexLayout(16, 0,
                    List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGBA32_FLOAT)));
            pipeline = new PipelineState("test", new PipelineState.ShaderProgram("vertex", "fragment", "main", "main",
                    Optional.of("vertex"), Optional.of("fragment"), Map.of(), Set.of(), List.of(),
                    Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(), List.of(), List.of(),
                            List.of(), List.of(), Optional.empty()))),
                    List.of(new PipelineState.VertexBinding(0, layout)), PipelineState.PrimitiveTopology.TRIANGLES,
                    new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                            PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                            new PipelineState.MultisampleState(1, false, false)),
                    List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM), 0xF,
                            Optional.empty())), Optional.empty());
            pass = new RenderPassState("test", List.of(new RenderPassState.ColorAttachment(Optional.of(view),
                    Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(false)),
                    0.0f, 0.0f, 0.0f, 0.0f)), Optional.empty(),
                    new RenderPassState.RenderArea(0, 0, 16, 16),
                    new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        }

        private void bindCommon(boolean indexed) {
            stream.bindPipeline(pipeline);
            stream.bindVertexBuffer(0, vertex, 0L, 1024L);
            if (indexed) stream.bindIndexBuffer(index, SemanticDrawState.IndexEncoding.UINT16);
            stream.bindTexture("Atlas", view, sampler);
        }
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
