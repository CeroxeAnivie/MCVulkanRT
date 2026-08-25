package top.ceroxe.mcvulkanrt.semantic;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.Buffer;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Queue;
import java.util.concurrent.Executor;

public final class SemanticCommandStreamSelfTest {
    private SemanticCommandStreamSelfTest() {
    }

    public static void main(String[] args) {
        verifySynchronousCompleteDrawState();
        verifyBorrowedBufferCopyPromotesDestinationWithoutExtraCommand();
        verifyCommandContractCannotDeferWork();
        verifyStreamOwnsNoHistoryOrBorrowedBuffers();
        verifyFanoutSkipsClosedSecondSink();
        System.out.println("SEMANTIC_COMMAND_STREAM_OK");
    }

    private static void verifyBorrowedBufferCopyPromotesDestinationWithoutExtraCommand() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 64 * 1024L, 256);
        RecordingSink sink = new RecordingSink();
        SynchronousSemanticStream stream = new SynchronousSemanticStream(assets,
                new SemanticStateCatalog(2), sink, 4);
        SemanticResourceId source = new SemanticResourceId(90L);
        SemanticResourceId destination = new SemanticResourceId(91L);
        stream.registerResource(source, new SemanticResourceDescriptor.Buffer(0L, 512L));
        stream.registerResource(destination, new SemanticResourceDescriptor.Buffer(0L, 512L));

        byte[] payload = new byte[300];
        for (int index = 0; index < payload.length; ++index) payload[index] = (byte)(index * 13);
        SemanticContentSlice sourceSlice = new SemanticContentSlice(source, 0, 100L, payload.length);
        SemanticContentSlice destinationSlice = new SemanticContentSlice(destination, 0, 180L, payload.length);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(java.nio.ByteBuffer.wrap(payload))) {
            stream.copyFromBorrowedSource(sourceSlice, borrowed, destinationSlice);
        }

        require(assets.hasKnownContent(destinationSlice),
                "mapped source copy left the destination vertex range unknown");
        java.nio.ByteBuffer readback = java.nio.ByteBuffer.allocate(payload.length);
        assets.read(destinationSlice, readback);
        require(java.util.Arrays.equals(payload, readback.array()),
                "mapped source copy changed destination bytes");
        require(sink.copiedCommands == 1,
                "borrowed source copy emitted more than one semantic copy command");
    }

    private static void verifySynchronousCompleteDrawState() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(16, 1024 * 1024L, 256);
        RecordingSink sink = new RecordingSink();
        SemanticStateCatalog catalog = new SemanticStateCatalog(4);
        SynchronousSemanticStream stream = new SynchronousSemanticStream(assets, catalog, sink, 8);
        SemanticResourceId vertexBuffer = new SemanticResourceId(1L);
        SemanticResourceId uniformBuffer = new SemanticResourceId(2L);
        SemanticResourceId texture = new SemanticResourceId(3L);
        SemanticResourceId textureView = new SemanticResourceId(4L);
        SemanticResourceId sampler = new SemanticResourceId(5L);
        SemanticResourceId depthTexture = new SemanticResourceId(6L);
        stream.registerResource(vertexBuffer, new SemanticResourceDescriptor.Buffer(0L, 4096L));
        stream.registerResource(uniformBuffer, new SemanticResourceDescriptor.Buffer(0L, 256L));
        stream.registerResource(texture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.RGBA8_UNORM, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));
        stream.registerResource(textureView, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        stream.registerResource(sampler, new SemanticResourceDescriptor.Sampler(
                SemanticResourceDescriptor.AddressMode.REPEAT,
                SemanticResourceDescriptor.AddressMode.CLAMP_TO_EDGE,
                SemanticResourceDescriptor.FilterMode.LINEAR,
                SemanticResourceDescriptor.FilterMode.NEAREST, 1, java.util.OptionalDouble.empty()));
        stream.registerResource(depthTexture,
                new SemanticResourceDescriptor.Texture(0L, SemanticFormat.D32_FLOAT, 16, 16, 1, 1, false,
                        SemanticTextureDimension.TEXTURE_2D, 1, 1));

        SemanticTextureRegion colorRegion = new SemanticTextureRegion(texture, 0, 0, 1, 0, 0, 16, 16);
        SemanticTextureRegion depthRegion = new SemanticTextureRegion(depthTexture, 0, 0, 1, 0, 0, 16, 16);
        stream.clearColor(colorRegion, 0.1f, 0.2f, 0.3f, 1.0f);
        stream.clearDepth(depthRegion, 0.0);
        stream.clearColorAndDepth(colorRegion, 0.4f, 0.5f, 0.6f, 1.0f,
                depthRegion, 1.0, true, 0, 0, 8, 8);
        stream.copyBufferToTexture(new SemanticBufferSlice(vertexBuffer, 0L, 1024L),
                0, 0, 16, 16, colorRegion);
        stream.copyTextureToBuffer(colorRegion, new SemanticBufferSlice(vertexBuffer, 1024L, 1024L));
        stream.copyTexture(colorRegion, colorRegion);

        RenderPassState pass = new RenderPassState("world",
                List.of(new RenderPassState.ColorAttachment(Optional.of(textureView),
                        Optional.of(RenderPassState.AttachmentLifecycle.singleSampledStored(false)),
                        0.0f, 0.0f, 0.0f, 0.0f)), Optional.empty(),
                new RenderPassState.RenderArea(0, 0, 16, 16),
                new RenderPassState.Viewport(0, 0, 16, 16, 0.0, 1.0));
        VertexLayout layout = new VertexLayout(16, 0,
                List.of(new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGBA32_FLOAT)));
        Map<String, String> orderedValues = new LinkedHashMap<>();
        orderedValues.put("FOG", "1");
        orderedValues.put("LIGHT", "2");
        Set<String> orderedFlags = new LinkedHashSet<>();
        orderedFlags.add("ALPHA_TEST");
        orderedFlags.add("DEPTH_TEST");
        PipelineState pipeline = new PipelineState("opaque",
                new PipelineState.ShaderProgram("vertex", "fragment", "main", "main",
                        Optional.of("vertex source"), Optional.of("fragment source"), orderedValues, orderedFlags,
                        List.of(), completeShaderInterface()),
                List.of(new PipelineState.VertexBinding(0, layout)),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM), 0xF,
                        Optional.empty())), Optional.of(new PipelineState.DepthState(
                                PipelineState.CompareOperation.GREATER_OR_EQUAL, true, 0.0f, 0.0f)));

        stream.beginRenderPass(pass);
        stream.bindPipeline(pipeline);
        stream.bindVertexBuffer(0, new SemanticBufferSlice(vertexBuffer, 0L, 1024L));
        stream.bindUniform("Frame", new SemanticBufferSlice(uniformBuffer, 0L, 256L));
        stream.bindTexture("Atlas", textureView, sampler);
        stream.setScissor(true, 1, 2, 13, 14);
        stream.bindDynamicUniform("Frame", uniformBuffer, 64L, 128L);
        require(stream.matchesCurrentPipeline(pipeline), "current pipeline observation diverged");
        require(stream.matchesCurrentVertexBuffer(0, vertexBuffer, 0L, 1024L)
                        && stream.hasNoCurrentVertexBuffer(1),
                "current vertex bindings diverged");
        require(stream.hasNoCurrentIndexBuffer(), "current index binding diverged");
        require(stream.matchesCurrentUniform("Frame", uniformBuffer, 64L, 128L)
                        && stream.matchesCurrentPersistentUniform("Frame", uniformBuffer, 0L, 256L)
                        && stream.matchesCurrentTexture("Atlas", textureView, sampler)
                        && stream.matchesCurrentPersistentBindingCounts(1, 1),
                "current named bindings diverged");
        require(stream.matchesCurrentScissor(true, 1, 2, 13, 14), "current scissor diverged");
        stream.draw(0, 0, 6, 1, 0);
        require(stream.matchesCurrentUniform("Frame", uniformBuffer, 0L, 256L),
                "draw-local uniform remained after its physical draw");
        stream.draw(4, 6, 12, 2, 3);
        stream.endRenderPass();
        stream.present(textureView, 16, 16);
        stream.submit(1L);

        PipelineState equivalent = new PipelineState("opaque", new PipelineState.ShaderProgram(
                "vertex", "fragment", "main", "main", Optional.of("vertex source"), Optional.of("fragment source"),
                Map.of("FOG", "1", "LIGHT", "2"), Set.of("ALPHA_TEST", "DEPTH_TEST"), List.of(),
                completeShaderInterface()),
                List.of(new PipelineState.VertexBinding(0, layout)),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM), 0xF,
                        Optional.empty())), Optional.of(new PipelineState.DepthState(
                                PipelineState.CompareOperation.GREATER_OR_EQUAL, true, 0.0f, 0.0f)));
        require(catalog.intern(equivalent) == catalog.intern(pipeline),
                "equivalent pipeline content did not reuse the catalog value");
        require(catalog.state().equivalentHits() == 2L && catalog.state().pipelines() == 1,
                "pipeline catalog did not apply bounded content interning");

        Map<String, String> reversedValues = new LinkedHashMap<>();
        reversedValues.put("LIGHT", "2");
        reversedValues.put("FOG", "1");
        Set<String> reversedFlags = new LinkedHashSet<>();
        reversedFlags.add("DEPTH_TEST");
        reversedFlags.add("ALPHA_TEST");
        PipelineState reorderedEquivalent = new PipelineState("opaque",
                new PipelineState.ShaderProgram("vertex", "fragment", "main", "main",
                        Optional.of("vertex source"), Optional.of("fragment source"), reversedValues, reversedFlags,
                        List.of(), completeShaderInterface()),
                List.of(new PipelineState.VertexBinding(0, layout)),
                PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)),
                List.of(new PipelineState.ColorTarget(Optional.of(SemanticFormat.RGBA8_UNORM), 0xF,
                        Optional.empty())), Optional.of(new PipelineState.DepthState(
                                PipelineState.CompareOperation.GREATER_OR_EQUAL, true, 0.0f, 0.0f)));
        require(SemanticFingerprint.addPipeline(SemanticFingerprint.begin(), pipeline)
                        == SemanticFingerprint.addPipeline(SemanticFingerprint.begin(), reorderedEquivalent),
                "equivalent shader definitions produced an order-dependent fingerprint");

        require(sink.draws == 2 && sink.firstDrawState == sink.secondDrawState,
                "draw path allocated or replaced its reusable state view");
        require(sink.completeStateChecks == 2, "draw callback did not expose complete binding state");
        require(sink.clearCommands == 3 && sink.transferCommands == 3 && sink.renderTargetWrites == 2,
                "clear, resource-copy, or render-target write command was not forwarded exactly");
        expectFailure(() -> sink.firstDrawState.pipeline(), "draw state remained readable after callback return");
        SynchronousSemanticStream.State state = stream.state();
        require(!state.renderPassActive() && state.currentCommandCount() == 0L && state.submissions() == 1L
                        && state.uniformBindings() == 0 && state.textureBindings() == 0
                        && state.vertexBindings() == 0 && !state.drawCallbackActive(),
                "submitted stream retained active pass or binding state");
    }

    private static void verifyCommandContractCannotDeferWork() {
        for (Method method : SemanticCommandSink.class.getDeclaredMethods()) {
            require(method.getReturnType() == void.class, "semantic sink can return deferred work: " + method);
            require(!Modifier.isStatic(method.getModifiers()), "semantic sink method unexpectedly static: " + method);
        }
    }

    private static void verifyStreamOwnsNoHistoryOrBorrowedBuffers() {
        for (Class<?> implementation : List.of(SynchronousSemanticStream.class, CurrentDrawBindings.class)) {
            for (Field field : implementation.getDeclaredFields()) {
                Class<?> type = field.getType();
                require(!Buffer.class.isAssignableFrom(type), "semantic stream retains a Buffer: " + field);
                require(!Queue.class.isAssignableFrom(type), "semantic stream owns a queue: " + field);
                require(!Executor.class.isAssignableFrom(type), "semantic stream owns an executor: " + field);
                require(!List.class.isAssignableFrom(type) && !Map.class.isAssignableFrom(type),
                        "semantic stream owns command history: " + field);
            }
        }
    }

    private static void verifyFanoutSkipsClosedSecondSink() {
        RecordingSink first = new RecordingSink();
        ClosableSink second = new ClosableSink();
        SemanticCommandFanout fanout = new SemanticCommandFanout(first, second);
        SemanticResourceId resource = new SemanticResourceId(700L);
        fanout.resourceRegistered(resource, new SemanticResourceDescriptor.Buffer(0L, 16L));
        require(first.resourceRegistrations == 1 && second.resourceRegistrations == 1,
                "fanout did not forward the initial resource registration");
        second.close();
        fanout.resourceRegistered(new SemanticResourceId(701L), new SemanticResourceDescriptor.Buffer(0L, 16L));
        require(first.resourceRegistrations == 2 && second.resourceRegistrations == 1,
                "fanout kept forwarding into a closed second sink");
    }

    private static Optional<PipelineState.ShaderInterface> completeShaderInterface() {
        return Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), Optional.empty()));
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

    private static class RecordingSink implements SemanticCommandSink {
        private SemanticDrawState firstDrawState;
        private SemanticDrawState secondDrawState;
        private int draws;
        private int completeStateChecks;
        private int clearCommands;
        private int transferCommands;
        private int renderTargetWrites;
        private int copiedCommands;
        int resourceRegistrations;

        @Override
        public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
            ++resourceRegistrations;
        }

        @Override
        public void resourceContentCopied(SemanticContentSlice source, SemanticContentSlice destination,
                ContentPromotion promotion) {
            ++copiedCommands;
        }

        @Override
        public void renderTargetWritten(SemanticResourceId textureView, RenderTargetAspect aspect,
                int colorAttachmentIndex, RenderTargetWriteOrigin origin, long contentVersion) {
            ++renderTargetWrites;
        }

        @Override
        public void colorCleared(SemanticTextureRegion region, float red, float green, float blue, float alpha,
                long contentVersion) {
            ++clearCommands;
        }

        @Override
        public void colorAndDepthCleared(SemanticTextureRegion colorRegion, float red, float green, float blue,
                float alpha, SemanticTextureRegion depthRegion, double depth, boolean regional,
                int x, int y, int width, int height, long colorVersion, long depthVersion) {
            ++clearCommands;
        }

        @Override
        public void depthCleared(SemanticTextureRegion region, double depth, long contentVersion) {
            ++clearCommands;
        }

        @Override
        public void bufferToTextureCopied(SemanticBufferSlice source, int sourceX, int sourceY,
                int sourceWidth, int sourceHeight, SemanticTextureRegion destination, long contentVersion) {
            ++transferCommands;
        }

        @Override
        public void textureToBufferCopied(SemanticTextureRegion source, SemanticBufferSlice destination,
                long contentVersion) {
            ++transferCommands;
        }

        @Override
        public void textureCopied(SemanticTextureRegion source, SemanticTextureRegion destination,
                long contentVersion) {
            ++transferCommands;
        }

        @Override
        public void draw(SemanticDrawState state, int baseVertex, int firstElement, int elementCount,
                int instanceCount, int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
            if (draws == 0) firstDrawState = state;
            else secondDrawState = state;
            ++draws;
            require(state.pipeline() != null && state.vertexBufferCount() == 1
                            && state.vertexBufferSlot(0) == 0 && state.uniformCount() == 1
                            && state.textureCount() == 1 && state.scissorEnabled()
                            && state.scissorX() == 1 && state.scissorY() == 2
                            && state.scissorWidth() == 13 && state.scissorHeight() == 14,
                    "draw state is incomplete");
            ++completeStateChecks;
        }
    }

    private static final class ClosableSink extends RecordingSink implements SemanticCommandSinkLifecycle {
        private boolean closed;

        @Override
        public void resourceRegistered(SemanticResourceId id, SemanticResourceDescriptor descriptor) {
            if (closed) throw new AssertionError("closed sink received a callback");
            super.resourceRegistered(id, descriptor);
        }

        @Override
        public boolean acceptsCommands() {
            return !closed;
        }

        private void close() {
            closed = true;
        }
    }
}
