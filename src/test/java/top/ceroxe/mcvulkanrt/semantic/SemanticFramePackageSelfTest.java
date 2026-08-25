package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Focused checks for the immutable package interval and independent G1 event audit. */
public final class SemanticFramePackageSelfTest {
    private SemanticFramePackageSelfTest() {
    }

    private static SemanticEnvironmentState environment() {
        return new SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f, 0f, 1f, 0f, 1f, 1f, 1f);
    }

    public static void main(String[] args) {
        SemanticResourceId buffer = new SemanticResourceId(11L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 64L);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 1024);
        assets.register(buffer, descriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        SemanticEventSequenceRecorder independent = new SemanticEventSequenceRecorder();
        builder.resourceRegistered(buffer, descriptor);
        independent.resourceRegistered(buffer, descriptor);
        builder.attachIndependentAudit(independent);
        builder.begin(7L);
        builder.closeCommandInterval();
        builder.resourceExternallyModified(buffer, 1L);
        independent.resourceExternallyModified(buffer, 1L);
        builder.submitted(3L, 1L);
        independent.submitted(3L, 1L);
        List<SemanticFramePackage.Kind> independentlyObserved = independent.currentFrameEvents();
        SemanticViewState view = new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                70.0f, 1024.0f, "test", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identity(), identity(), identity(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f, 0f, 1f, 0f, 1f, 1f, 1f));
        SemanticWorldFrame world = new SemanticWorldFrame(
                7L, 1, 1, view, true, null, List.of(),
                Map.of(buffer, new SemanticWorldFrame.ResourceFact(buffer, descriptor, -1L)), 1L);
        SemanticFramePackage frame = builder.seal(world, assets);
        SemanticFrameAudit.Report report = SemanticFrameAudit.verify(frame);
        require(report.baselineEvents() == 1L && report.submissions() == 1L,
                "baseline/current submission split is not exact");
        require(frame.excludedEventCount() == 1L && frame.excludedEvents().size() == 1
                        && frame.excludedEvents().get(0).kind() == SemanticFramePackage.Kind.RESOURCE_EXTERNALLY_MODIFIED,
                "post-interval callback was silently discarded");
        SemanticFrameAudit.verifyEventSequence(frame, independentlyObserved);
        SemanticEventSequenceRecorder replay = new SemanticEventSequenceRecorder();
        frame.replayTo(replay);
        require(replay.events().equals(List.of(SemanticFramePackage.Kind.RESOURCE_REGISTERED,
                        SemanticFramePackage.Kind.SUBMITTED)),
                "sealed package replay did not preserve baseline/current order");
        verifyFrameFactsReachReplayAndFingerprint(frame, world, assets, buffer, descriptor, view);
        frame.close();
        frame.close();
        try {
            frame.events();
            throw new AssertionError("closed semantic package remained readable");
        } catch (IllegalStateException expected) {
            // expected terminal state
        }
        verifyHistoricalUploadPayloads();
        verifyCopyDestinationIsNotAnInput();
        verifyPreFrameCommandHistoryIsCheckpointed();
        verifyTiledBorrowedPayloadCoverage();
        verifyProducedRenderTargetCoverage();
        verifyRenderTargetCoverageAcrossPackages();
        verifyDrawReadsOnlyReferencedVertexRange();
        verifyCommandIntervalClosureIsRequired();
        verifyGenerationProvenanceSurvivesSourceClose();
        System.out.println("SEMANTIC_FRAME_PACKAGE_OK");
    }

    private static void verifyFrameFactsReachReplayAndFingerprint(SemanticFramePackage frame,
            SemanticWorldFrame world, OwnedSemanticAssets assets, SemanticResourceId buffer,
            SemanticResourceDescriptor.Buffer descriptor, SemanticViewState view) {
        final SemanticViewState[] replayed = new SemanticViewState[1];
        frame.replayTo(new SemanticCommandSink() {
            @Override public void frameView(SemanticViewState value) { replayed[0] = value; }
        });
        require(replayed[0] != null && replayed[0].matrixLayout() == SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                "replay omitted the captured matrix layout");
        require(replayed[0].viewMatrix()[0] == view.viewMatrix()[0],
                "replay omitted the complete view matrix");
        require("NONE".equals(replayed[0].environment().fogType())
                        && replayed[0].environment().cloudEnd() == view.environment().cloudEnd(),
                "replay omitted fog/environment facts");

        float[] alteredMatrix = identity();
        alteredMatrix[0] = 2.0f;
        SemanticEnvironmentState alteredEnvironment = new SemanticEnvironmentState(
                "WATER", 0.25f, 0.5f, 0.75f, 0.9f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f, 7.0f);
        SemanticViewState alteredView = new SemanticViewState(view.x(), view.y(), view.z(), view.xRotation(),
                view.yRotation(), view.fieldOfView(), view.depthFar(), view.medium(), view.detached(), alteredMatrix,
                view.matrixLayout(), view.viewRotation(), view.viewRotationProjection(), view.projectionMatrix(),
                view.depthConvention(), view.framebufferOrigin(), view.viewport(), alteredEnvironment);
        SemanticWorldFrame alteredWorld = new SemanticWorldFrame(world.sequence(), world.width(), world.height(),
                alteredView, true, null, List.of(),
                Map.of(buffer, new SemanticWorldFrame.ResourceFact(buffer, descriptor, -1L)), 1L);
        SemanticFramePackage.Builder alteredBuilder = new SemanticFramePackage.Builder();
        alteredBuilder.resourceRegistered(buffer, descriptor);
        alteredBuilder.begin(world.sequence());
        alteredBuilder.closeCommandInterval();
        alteredBuilder.submitted(3L, 1L);
        SemanticFramePackage altered = alteredBuilder.seal(alteredWorld, assets);
        try {
            require(frame.frameFingerprint() != altered.frameFingerprint(),
                    "frame fingerprint ignored matrix/environment facts");
        } finally {
            altered.close();
        }
    }

    /** A large persistent backing allocation must not make a one-vertex draw incomplete. */
    private static void verifyDrawReadsOnlyReferencedVertexRange() {
        SemanticResourceId buffer = new SemanticResourceId(71L);
        long backingBytes = 128L * 1024L * 1024L;
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, backingBytes);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 128L * 1024L);
        assets.register(buffer, descriptor);
        byte[] vertex = new byte[16];

        VertexLayout layout = new VertexLayout(16, 0,
                List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGBA32_FLOAT)));
        PipelineState pipeline = new PipelineState("large-backing-draw",
                new PipelineState.ShaderProgram("vertex", "fragment", "main", "main", Optional.empty(),
                        Optional.empty(), Map.of(), java.util.Set.of(), List.of(), Optional.empty()),
                List.of(new PipelineState.VertexBinding(0, layout)), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
        SemanticDrawState state = new SemanticDrawState() {
            @Override public PipelineState pipeline() { return pipeline; }
            @Override public int vertexBufferCount() { return 1; }
            @Override public int vertexBufferSlot(int index) { return 0; }
            @Override public SemanticResourceId vertexBufferResource(int index) { return buffer; }
            @Override public long vertexBufferOffset(int index) { return 0L; }
            @Override public long vertexBufferLength(int index) { return backingBytes; }
            @Override public SemanticResourceId indexBuffer() { return null; }
            @Override public IndexEncoding indexEncoding() { return null; }
            @Override public int uniformCount() { return 0; }
            @Override public String uniformName(int index) { throw new AssertionError(); }
            @Override public SemanticResourceId uniformResource(int index) { throw new AssertionError(); }
            @Override public long uniformOffset(int index) { throw new AssertionError(); }
            @Override public long uniformLength(int index) { throw new AssertionError(); }
            @Override public int textureCount() { return 0; }
            @Override public String textureName(int index) { throw new AssertionError(); }
            @Override public SemanticResourceId textureView(int index) { throw new AssertionError(); }
            @Override public SemanticResourceId sampler(int index) { throw new AssertionError(); }
            @Override public boolean scissorEnabled() { return false; }
            @Override public int scissorX() { return 0; }
            @Override public int scissorY() { return 0; }
            @Override public int scissorWidth() { return 0; }
            @Override public int scissorHeight() { return 0; }
        };
        SemanticWorldFrame.Draw worldDraw = SemanticWorldFrame.Draw.capture(state, 0, 0, 1, 1, 0, false, null);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(buffer, descriptor);
        builder.begin(71L);
        try (BorrowedByteWindow source = BorrowedByteWindow.open(ByteBuffer.wrap(vertex))) {
            builder.resourceContentBorrowed(new SemanticContentSlice(buffer, 0, 0L, vertex.length), source, 1L);
        }
        builder.draw(state, 0, 0, 1, 1, 0, false, null);
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(buffer, 1, 1);
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(71L, 1, 1,
                new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f, 1.0f,
                        "large-backing", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()), true, null, List.of(worldDraw),
                Map.of(buffer, new SemanticWorldFrame.ResourceFact(buffer, descriptor, 1L)), 1L), assets);
        require(frame.complete(), "draw coverage incorrectly required the entire backing allocation");
        frame.close();
    }

    private static void verifyCommandIntervalClosureIsRequired() {
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.begin(72L);
        builder.submitted(1L, 1L);
        builder.presented(new SemanticResourceId(720L), 1, 1);
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(
                72L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "missing-close", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(), 1L), new OwnedSemanticAssets(2, 64L));
        require(!frame.complete(), "unclosed command interval was accepted as complete");
        require(frame.rejections().stream().anyMatch(rejection ->
                        rejection.reason().equals("COMMAND_INTERVAL_NOT_CLOSED")),
                "unclosed command interval did not produce a rejection");
        frame.close();
    }

    /** A detached package must resolve attachment provenance after both source handles are closed. */
    private static void verifyGenerationProvenanceSurvivesSourceClose() {
        SemanticResourceId texture = new SemanticResourceId(81L);
        SemanticResourceId view = new SemanticResourceId(82L);
        SemanticResourceDescriptor.Texture textureDescriptor = new SemanticResourceDescriptor.Texture(
                0L, SemanticFormat.RGBA8_UNORM, 2, 2, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        SemanticResourceDescriptor.TextureView viewDescriptor = new SemanticResourceDescriptor.TextureView(
                texture, 0, 1, 0, 1, SemanticTextureViewDimension.TEXTURE_2D,
                SemanticTextureAspect.COLOR);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 128L);
        assets.register(texture, textureDescriptor);
        assets.register(view, viewDescriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(texture, textureDescriptor);
        builder.resourceRegistered(view, viewDescriptor);
        builder.begin(81L);
        SemanticTextureRegion region = new SemanticTextureRegion(texture, 0, 0, 1, 0, 0, 2, 2);
        builder.colorCleared(region, 0.0f, 0.0f, 0.0f, 1.0f, 1L);
        builder.renderTargetWritten(view, SemanticCommandSink.RenderTargetAspect.COLOR, 0,
                SemanticCommandSink.RenderTargetWriteOrigin.PASS_CLEAR, 1L);
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(view, 2, 2);
        assets.close(view);
        assets.close(texture);
        SemanticWorldFrame world = new SemanticWorldFrame(81L, 2, 2,
                new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f, 2.0f,
                        "closed-provenance", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(), SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 2, 2, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(
                        texture, new SemanticWorldFrame.ResourceFact(texture, textureDescriptor, 1L),
                        view, new SemanticWorldFrame.ResourceFact(view, viewDescriptor, 1L)), 1L);
        SemanticFramePackage frame = builder.seal(world, assets);
        require(frame.complete(), "closed source handles invalidated generation-owned texture provenance");
        require(frame.generation().descriptor(view).equals(viewDescriptor),
                "package generation did not retain typed texture-view provenance");
        frame.close();
    }

    private static void verifyProducedRenderTargetCoverage() {
        SemanticResourceId texture = new SemanticResourceId(61L);
        SemanticResourceId view = new SemanticResourceId(62L);
        SemanticResourceDescriptor.Texture textureDescriptor = new SemanticResourceDescriptor.Texture(
                0L, SemanticFormat.RGBA8_UNORM, 2, 2, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        SemanticResourceDescriptor.TextureView viewDescriptor = new SemanticResourceDescriptor.TextureView(
                texture, 0, 1, 0, 1, SemanticTextureViewDimension.TEXTURE_2D,
                SemanticTextureAspect.COLOR);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 128L);
        assets.register(texture, textureDescriptor);
        assets.register(view, viewDescriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(texture, textureDescriptor);
        builder.resourceRegistered(view, viewDescriptor);
        builder.begin(15L);
        SemanticTextureRegion region = new SemanticTextureRegion(texture, 0, 0, 1, 0, 0, 2, 2);
        RenderPassState pass = new RenderPassState("coverage", List.of(
                new RenderPassState.ColorAttachment(Optional.of(view),
                        Optional.of(new RenderPassState.AttachmentLifecycle(
                                RenderPassState.LoadOperation.LOAD,
                                RenderPassState.StoreOperation.STORE, Optional.empty(), 1)),
                        0.0f, 0.0f, 0.0f, 1.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 2, 2),
                new RenderPassState.Viewport(0, 0, 2, 2, 0.0, 1.0));
        // The clear establishes the first version without a CPU payload. The DRAW write then
        // establishes the same attachment for the second LOAD pass. Both facts must survive
        // package sealing as ordered replay coverage rather than synthetic bytes.
        builder.colorCleared(region, 0.1f, 0.2f, 0.3f, 1.0f, 1L);
        builder.renderPassStarted(pass);
        builder.renderTargetWritten(view, SemanticCommandSink.RenderTargetAspect.COLOR, 0,
                SemanticCommandSink.RenderTargetWriteOrigin.DRAW, 2L);
        builder.renderPassEnded();
        builder.renderPassStarted(pass);
        builder.renderPassEnded();
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(view, 2, 2);
        Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> resources = Map.of(
                texture, new SemanticWorldFrame.ResourceFact(texture, textureDescriptor, 2L),
                view, new SemanticWorldFrame.ResourceFact(view, viewDescriptor, 2L));
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(
                15L, 2, 2, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 2.0f, "clear-coverage", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 2, 2, 0.0, 1.0), environment()),
                true, null, List.of(), resources, 1L), assets);
        require(frame.complete(), "ordered clear and draw coverage did not satisfy later LOAD reads");
        frame.close();
    }

    private static void verifyRenderTargetCoverageAcrossPackages() {
        SemanticResourceId texture = new SemanticResourceId(63L);
        SemanticResourceId view = new SemanticResourceId(64L);
        SemanticResourceDescriptor.Texture textureDescriptor = new SemanticResourceDescriptor.Texture(
                0L, SemanticFormat.RGBA8_UNORM, 2, 2, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        SemanticResourceDescriptor.TextureView viewDescriptor = new SemanticResourceDescriptor.TextureView(
                texture, 0, 1, 0, 1, SemanticTextureViewDimension.TEXTURE_2D,
                SemanticTextureAspect.COLOR);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 128L);
        assets.register(texture, textureDescriptor);
        assets.register(view, viewDescriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(texture, textureDescriptor);
        builder.resourceRegistered(view, viewDescriptor);
        RenderPassState pass = new RenderPassState("cross-frame", List.of(
                new RenderPassState.ColorAttachment(Optional.of(view),
                        Optional.of(new RenderPassState.AttachmentLifecycle(
                                RenderPassState.LoadOperation.LOAD,
                                RenderPassState.StoreOperation.STORE, Optional.empty(), 1)),
                        0.0f, 0.0f, 0.0f, 1.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 2, 2),
                new RenderPassState.Viewport(0, 0, 2, 2, 0.0, 1.0));
        SemanticViewState viewState = new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                70.0f, 2.0f, "cross-frame", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identity(), identity(), identity(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment());
        Map<SemanticResourceId, SemanticWorldFrame.ResourceFact> resources = Map.of(
                texture, new SemanticWorldFrame.ResourceFact(texture, textureDescriptor, 1L),
                view, new SemanticWorldFrame.ResourceFact(view, viewDescriptor, 1L));

        builder.begin(16L);
        builder.colorCleared(new SemanticTextureRegion(texture, 0, 0, 1, 0, 0, 2, 2),
                0.1f, 0.2f, 0.3f, 1.0f, 1L);
        builder.renderPassStarted(pass);
        builder.renderTargetWritten(view, SemanticCommandSink.RenderTargetAspect.COLOR, 0,
                SemanticCommandSink.RenderTargetWriteOrigin.DRAW, 1L);
        builder.renderPassEnded();
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(view, 2, 2);
        SemanticFramePackage first = builder.seal(new SemanticWorldFrame(
                16L, 2, 2, viewState, true, null, List.of(), resources, 1L), assets);
        require(first.complete(), "initial render-target package was incomplete");
        first.close();

        // No CPU upload exists for frame two.  The only valid proof is the immutable checkpoint
        // published by frame one; dropping it would incorrectly reject this ordinary LOAD pass.
        builder.begin(17L);
        builder.renderPassStarted(pass);
        builder.renderPassEnded();
        builder.closeCommandInterval();
        builder.submitted(2L, 1L);
        builder.presented(view, 2, 2);
        SemanticFramePackage second = builder.seal(new SemanticWorldFrame(
                17L, 2, 2, viewState, true, null, List.of(), resources, 1L), assets);
        require(second.complete(), "cross-frame render-target checkpoint was not retained");
        second.close();
    }

    private static void verifyTiledBorrowedPayloadCoverage() {
        SemanticResourceId source = new SemanticResourceId(51L);
        SemanticResourceId destination = new SemanticResourceId(52L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 8L);
        SemanticContentSlice first = new SemanticContentSlice(source, 0, 0L, 4L);
        SemanticContentSlice second = new SemanticContentSlice(source, 0, 4L, 4L);
        SemanticContentSlice whole = new SemanticContentSlice(source, 0, 0L, 8L);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 128L);
        assets.register(source, descriptor);
        assets.register(destination, descriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(source, descriptor);
        builder.resourceRegistered(destination, descriptor);
        builder.begin(13L);
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[]{1, 2, 3, 4}))) {
            builder.resourceContentBorrowed(first, bytes, 1L);
        }
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[]{5, 6, 7, 8}))) {
            builder.resourceContentBorrowed(second, bytes, 2L);
        }
        builder.resourceCopied(whole, new SemanticContentSlice(destination, 0, 0L, 8L), 3L);
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(destination, 1, 1);
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(
                13L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "tiled-payload", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(
                        source, new SemanticWorldFrame.ResourceFact(source, descriptor, 2L),
                        destination, new SemanticWorldFrame.ResourceFact(destination, descriptor, 3L)), 1L), assets);
        require(frame.complete(), "adjacent borrowed payloads did not prove one exact source range");
        ByteBuffer replay = ByteBuffer.allocate(8);
        frame.assets().readKnown(whole, replay);
        require(Arrays.equals(replay.array(), new byte[]{1, 2, 3, 4, 5, 6, 7, 8}),
                "tiled payload read did not preserve byte order");
        frame.close();
    }

    private static void verifyPreFrameCommandHistoryIsCheckpointed() {
        SemanticResourceId buffer = new SemanticResourceId(41L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 4L);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 64L);
        assets.register(buffer, descriptor);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        SemanticEventSequenceRecorder independent = new SemanticEventSequenceRecorder();
        builder.attachIndependentAudit(independent);

        // These callbacks belong to the already completed startup interval. They are retained as
        // a resource checkpoint only; replaying their old terminal transaction would require
        // bytes that are no longer part of the current frame.
        builder.resourceRegistered(buffer, descriptor);
        builder.submitted(1L, 9L);
        builder.presented(buffer, 1, 1);
        independent.resourceRegistered(buffer, descriptor);
        independent.submitted(1L, 9L);
        independent.presented(buffer, 1, 1);

        builder.begin(12L);
        builder.closeCommandInterval();
        builder.submitted(2L, 1L);
        builder.presented(buffer, 1, 1);
        independent.submitted(2L, 1L);
        independent.presented(buffer, 1, 1);
        List<SemanticFramePackage.Kind> independentlyObserved = independent.currentFrameEvents();
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(
                12L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "checkpoint", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(buffer,
                        new SemanticWorldFrame.ResourceFact(buffer, descriptor, -1L)), 1L), assets);
        require(frame.complete(), "checkpointed baseline made a valid frame incomplete");
        require(frame.baselineEvents().size() == 1L
                        && frame.baselineEvents().get(0).kind() == SemanticFramePackage.Kind.RESOURCE_REGISTERED,
                "completed pre-frame transactions leaked into the baseline checkpoint");
        SemanticFrameAudit.verifyEventSequence(frame, independentlyObserved);
        frame.close();
        independent.finishFrame();
    }

    private static void verifyCopyDestinationIsNotAnInput() {
        SemanticResourceId source = new SemanticResourceId(31L);
        SemanticResourceId destination = new SemanticResourceId(32L);
        SemanticContentSlice sourceSlice = new SemanticContentSlice(source, 0, 0L, 4L);
        SemanticContentSlice destinationSlice = new SemanticContentSlice(destination, 0, 0L, 4L);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 128L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(0L, 4L);
        assets.register(source, descriptor);
        assets.register(destination, descriptor);
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}))) {
            assets.promote(sourceSlice, bytes);
        }

        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(source, descriptor);
        builder.resourceRegistered(destination, descriptor);
        builder.begin(11L);
        builder.resourceCopied(sourceSlice, destinationSlice, 1L);
        builder.closeCommandInterval();
        builder.submitted(1L, 1L);
        builder.presented(destination, 1, 1);
        SemanticFramePackage frame = builder.seal(new SemanticWorldFrame(
                11L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "copy-destination", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(), 1L), assets);
        require(frame.complete(), "copy destination was incorrectly treated as a required input");
        frame.close();
    }

    private static void verifyHistoricalUploadPayloads() {
        SemanticResourceId buffer = new SemanticResourceId(21L);
        SemanticContentSlice slice = new SemanticContentSlice(buffer, 0, 0L, 4L);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(2, 64);
        assets.register(buffer, new SemanticResourceDescriptor.Buffer(0L, 4L));
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.resourceRegistered(buffer, new SemanticResourceDescriptor.Buffer(0L, 4L));
        builder.begin(9L);
        try (BorrowedByteWindow first = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {1, 2, 3, 4}))) {
            builder.resourceContentBorrowed(slice, first, 1L);
        }
        try (BorrowedByteWindow second = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {5, 6, 7, 8}))) {
            builder.resourceContentBorrowed(slice, second, 2L);
        }
        try (BorrowedByteWindow duplicate = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {5, 6, 7, 8}))) {
            builder.resourceContentBorrowed(slice, duplicate, 2L);
        }
        SemanticWorldFrame world = new SemanticWorldFrame(
                9L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "payload", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(buffer,
                        new SemanticWorldFrame.ResourceFact(buffer,
                                new SemanticResourceDescriptor.Buffer(0L, 4L), 2L)), 0L);
        SemanticFramePackage frame = builder.seal(world, assets);
        require(frame.ownership().capturedPayloadReferences() == 3L,
                "borrowed history references were not retained independently");
        require(frame.ownership().uniqueCapturedPayloads() == 2L,
                "identical content version was copied more than once");
        List<byte[]> replayed = new ArrayList<>();
        frame.replayTo(new SemanticCommandSink() {
            @Override
            public void resourceContentBorrowed(SemanticContentSlice actual, BorrowedByteWindow source,
                    long version) {
                require(actual.equals(slice), "replayed borrowed slice changed");
                byte[] bytes = new byte[source.length()];
                source.copyTo(0, bytes, 0, bytes.length);
                replayed.add(bytes);
            }
        });
        require(replayed.size() == 3, "historical borrowed events were collapsed");
        require(Arrays.equals(replayed.get(0), new byte[] {1, 2, 3, 4}),
                "first borrowed payload was replaced by final bytes");
        require(Arrays.equals(replayed.get(1), new byte[] {5, 6, 7, 8}),
                "second borrowed payload was not preserved");
        require(Arrays.equals(replayed.get(2), new byte[] {5, 6, 7, 8}),
                "duplicate borrowed payload changed during replay");
        ByteBuffer latest = ByteBuffer.allocate(4);
        frame.assets().readKnown(slice, latest);
        require(Arrays.equals(latest.array(), new byte[] {5, 6, 7, 8}),
                "latest captured payload did not overlay unknown final ownership");
        frame.close();
        expectFailure(() -> frame.replayTo(SemanticCommandSink.NOOP),
                "closed package replay remained available");

        SemanticFramePackage.Builder mismatchBuilder = new SemanticFramePackage.Builder();
        mismatchBuilder.begin(10L);
        try (BorrowedByteWindow first = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {9, 9, 9, 9}))) {
            mismatchBuilder.resourceContentBorrowed(slice, first, 4L);
        }
        try (BorrowedByteWindow different = BorrowedByteWindow.open(ByteBuffer.wrap(new byte[] {8, 8, 8, 8}))) {
            mismatchBuilder.resourceContentBorrowed(slice, different, 4L);
        }
        SemanticWorldFrame mismatchWorld = new SemanticWorldFrame(
                10L, 1, 1, new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f,
                        70.0f, 1.0f, "payload-mismatch", false, identity(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                        identity(), identity(), identity(),
                        SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                        SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                        new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0), environment()),
                true, null, List.of(), Map.of(buffer,
                        new SemanticWorldFrame.ResourceFact(buffer,
                                new SemanticResourceDescriptor.Buffer(0L, 4L), 4L)), 0L);
        SemanticFramePackage mismatch = mismatchBuilder.seal(mismatchWorld, assets);
        require(mismatch.rejections().stream().anyMatch(rejection ->
                        rejection.reason().startsWith("PAYLOAD_VERSION_CONTENT_MISMATCH")),
                "same-version payload conflict was not rejected");
        mismatch.close();
    }

    private static float[] identity() {
        return new float[]{1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 0.0f, 1.0f};
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalStateException expected) {
            // expected terminal state
        }
    }
}
