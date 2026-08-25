package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import top.ceroxe.mcvulkanrt.semantic.PipelineState;
import top.ceroxe.mcvulkanrt.semantic.BorrowedByteWindow;
import top.ceroxe.mcvulkanrt.semantic.OwnedSemanticAssets;
import top.ceroxe.mcvulkanrt.semantic.SemanticFormat;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceDescriptor;
import top.ceroxe.mcvulkanrt.semantic.SemanticResourceId;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureDimension;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureAspect;
import top.ceroxe.mcvulkanrt.semantic.SemanticTextureViewDimension;
import top.ceroxe.mcvulkanrt.semantic.VertexLayout;
import top.ceroxe.mcvulkanrt.semantic.SemanticDrawState;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;
import top.ceroxe.mcvulkanrt.semantic.SemanticWorldFrame;
import top.ceroxe.mcvulkanrt.pipeline.SemanticPackageIngress;
import top.ceroxe.rt.renderer.api.RenderingSemanticCapabilities;
import top.ceroxe.rt.renderer.api.TextureFormat;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AccelerationStructureKind;
import top.ceroxe.rt.renderer.api.AccelerationStructureResource;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;
import top.ceroxe.rt.renderer.api.ResourceVersion;
import top.ceroxe.rt.renderer.api.RenderResourceId;
import top.ceroxe.rt.renderer.api.BufferUsage;
import top.ceroxe.rt.renderer.api.DestroyAccelerationStructureCommand;
import top.ceroxe.rt.renderer.api.RenderCommandTransaction;
import top.ceroxe.rt.renderer.api.RenderResourceTransaction;

/** Mechanical checks for the fail-closed RendererAPI projection boundary. */
public final class RendererApiProjectionSelfTest {
    private RendererApiProjectionSelfTest() {
    }

    public static void main(String[] args) {
        verifyExactFormatIntersection();
        verifyProviderCapabilityGate();
        verifyResourceOnlyCapabilityGate();
        verifyStorageGenerationDoesNotTrackContent();
        verifySessionSubmissionClockInterleaving();
        verifyRtReadableUniformProjection();
        verifyNonStorageLifetime();
        verifyTextureViewLifetime();
        verifyTextureShapeAndViewProjection();
        verifyContentDerivedSpirvKeys();
        verifyProjectionLedgerCannotHideLoss();
        verifyProjectionFrameWindow();
        verifyExactRtGeometryAndBoundedReuse();
        verifyBoundedTlasUpdates();
        verifyCapturedViewOwnership();
        verifyWorldCaptureCoordinator();
        verifyDelayedSemanticSealDoesNotMixFrames();
        verifyCaptureRetainsClosedDrawResource();
        verifyCaptureRetainsClosedAttachmentAcrossTerminalBoundary();
        System.out.println("RENDERER_API_PROJECTION_OK");
    }

    private static void verifyRtReadableUniformProjection() {
        RendererApiResourceTable resources = new RendererApiResourceTable(4);
        SemanticResourceId uniform = new SemanticResourceId(70L);
        SemanticResourceId texel = new SemanticResourceId(71L);
        resources.register(uniform, new SemanticResourceDescriptor.Buffer(128L, 64L));
        resources.register(texel, new SemanticResourceDescriptor.Buffer(256L, 64L));
        for (SemanticResourceId id : List.of(uniform, texel)) {
            Set<BufferUsage> usage = resources.buffer(id).usage();
            require(usage.contains(BufferUsage.UNIFORM) && usage.contains(BufferUsage.STORAGE_READ),
                    "captured uniform/texel buffer cannot enter the RT read-only binding ABI");
        }
    }

    private static void verifyExactFormatIntersection() {
        require(RendererApiFormatMap.requireExactTextureFormat(SemanticFormat.RGBA8_UNORM)
                        == TextureFormat.RGBA8_UNORM,
                "exact RGBA8 format changed");
        require(RendererApiFormatMap.findExactTextureFormat(SemanticFormat.RGBA8_SNORM).isEmpty(),
                "SNORM texture was silently approximated");
        expectFailure(() -> RendererApiFormatMap.requireExactTextureFormat(SemanticFormat.D32_FLOAT_S8_UINT),
                "unrepresentable depth-stencil format was accepted");
        require(RendererApiFormatMap.findExactTextureFormat(SemanticFormat.D24_UNORM_S8_UINT).isEmpty(),
                "depth-stencil texture without an explicit view aspect was approximated");
    }

    private static void verifyProviderCapabilityGate() {
        RenderingSemanticCapabilities.Builder complete = RenderingSemanticCapabilities.builder();
        for (RenderingSemanticCapabilities.Feature feature : RenderingSemanticCapabilities.Feature.values()) {
            complete.feature(feature, new RenderingSemanticCapabilities.Entry(
                    RenderingSemanticCapabilities.Status.EXECUTABLE, "self-test provider"));
        }
        RendererApiCapabilityGate.Report accepted = RendererApiCapabilityGate.assess(complete.build());
        require(accepted.executable(), "complete capability snapshot was rejected");

        RenderingSemanticCapabilities incomplete = RenderingSemanticCapabilities.builder().feature(
                RenderingSemanticCapabilities.Feature.GRAPHICS_PIPELINES,
                new RenderingSemanticCapabilities.Entry(RenderingSemanticCapabilities.Status.EXECUTABLE,
                        "only graphics pipelines are ready")).build();
        RendererApiCapabilityGate.Report rejected = RendererApiCapabilityGate.assess(incomplete);
        require(!rejected.executable()
                        && rejected.missing().containsKey(RenderingSemanticCapabilities.Feature.SPIRV_SHADER_MODULES),
                "missing SPIR-V capability was not reported");
        expectFailure(rejected::requireExecutable, "capability gap did not fail closed");

        RenderingSemanticCapabilities.Builder hostPresentEvidence = RenderingSemanticCapabilities.builder();
        for (RenderingSemanticCapabilities.Feature feature : RenderingSemanticCapabilities.Feature.values()) {
            if (feature != RenderingSemanticCapabilities.Feature.FRAME_PRESENTATION_EVIDENCE) {
                hostPresentEvidence.feature(feature, new RenderingSemanticCapabilities.Entry(
                        RenderingSemanticCapabilities.Status.EXECUTABLE, "visible evidence is owned by the host boundary"));
            }
        }
        require(RendererApiCapabilityGate.assessRtTakeover(hostPresentEvidence.build()).executable(),
                "RT takeover gate still required host-owned visible-present evidence from the backend");
        hostPresentEvidence.feature(RenderingSemanticCapabilities.Feature.EXTERNAL_FRAME_CONSUMER,
                new RenderingSemanticCapabilities.Entry(RenderingSemanticCapabilities.Status.UNSUPPORTED,
                        "host consumer absent"));
        RendererApiCapabilityGate.Report noConsumer = RendererApiCapabilityGate.assessRtTakeover(hostPresentEvidence.build());
        require(!noConsumer.executable()
                        && noConsumer.missing().containsKey(RenderingSemanticCapabilities.Feature.EXTERNAL_FRAME_CONSUMER),
                "RT takeover gate accepted a provider without an external frame consumer");
    }

    private static void verifyResourceOnlyCapabilityGate() {
        RenderingSemanticCapabilities.Builder capabilities = RenderingSemanticCapabilities.builder();
        for (RenderingSemanticCapabilities.Feature feature : RenderingSemanticCapabilities.Feature.values()) {
            if (feature == RenderingSemanticCapabilities.Feature.GRAPHICS_PIPELINES
                    || feature == RenderingSemanticCapabilities.Feature.RENDER_PASSES
                    || feature == RenderingSemanticCapabilities.Feature.DIRECT_DRAW
                    || feature == RenderingSemanticCapabilities.Feature.INDEXED_DRAW
                    || feature == RenderingSemanticCapabilities.Feature.INSTANCED_DRAW
                    || feature == RenderingSemanticCapabilities.Feature.INDIRECT_DRAW) {
                continue;
            }
            capabilities.feature(feature, new RenderingSemanticCapabilities.Entry(
                    RenderingSemanticCapabilities.Status.EXECUTABLE, "resource-only self-test provider"));
        }
        require(RendererApiCapabilityGate.assessResourceProjection(capabilities.build()).executable(),
                "resource-only capability subset was rejected by graphics-only requirements");
        require(RendererApiCapabilityGate.assessRtTakeover(capabilities.build()).executable(),
                "resource-only RT takeover capability subset was rejected by graphics-only requirements");
    }

    private static void verifyStorageGenerationDoesNotTrackContent() {
        RendererApiResourceTable table = new RendererApiResourceTable(4);
        SemanticResourceId id = new SemanticResourceId(71L);
        table.register(id, new SemanticResourceDescriptor.Buffer(8L | 32L, 256L));
        long generation = table.version(id);
        table.acknowledgeChangedResources();
        table.observeContentVersion(id, 1L);
        table.observeContentVersion(id, 2L);
        require(table.version(id) == generation, "content mutation manufactured a storage generation");
        require(table.changedResources().isEmpty(), "content mutation re-published a storage descriptor");
    }

    private static void verifySessionSubmissionClockInterleaving() {
        RendererApiSubmissionClock clock = new RendererApiSubmissionClock();
        AccelerationStructureResource disposable = new AccelerationStructureResource(new RenderResourceId(700L),
                ResourceVersion.initial(), AccelerationStructureKind.BOTTOM_LEVEL, false);
        RenderResourceTransaction projectorResources = new RenderResourceTransaction(20L,
                List.of(), List.of(), Set.of());
        RenderResourceTransaction providerResources = new RenderResourceTransaction(10L,
                List.of(), List.of(), Set.of());
        RenderCommandTransaction projectorCommands = new RenderCommandTransaction(160L,
                List.of(new DestroyAccelerationStructureCommand(disposable)));
        RenderCommandTransaction providerCommands = new RenderCommandTransaction(10L,
                List.of(new DestroyAccelerationStructureCommand(disposable)));

        long resource1 = clock.scheduleResources(projectorResources).revision();
        long command1 = clock.scheduleCommands(projectorCommands).sequence();
        long resource2 = clock.scheduleResources(providerResources).revision();
        long command2 = clock.scheduleCommands(providerCommands).sequence();
        long resource3 = clock.scheduleResources(projectorResources).revision();
        long command3 = clock.scheduleCommands(projectorCommands).sequence();

        require(resource1 < resource2 && resource2 < resource3,
                "interleaved resource producers did not share one monotonic revision domain");
        require(command1 < command2 && command2 < command3,
                "interleaved command producers did not share one monotonic sequence domain");
        require(resource2 != providerResources.revision() && command2 != providerCommands.sequence(),
                "provider frame identity escaped as a RendererAPI transaction identity");
    }

    private static void verifyTextureViewLifetime() {
        RendererApiResourceTable table = new RendererApiResourceTable(4);
        SemanticResourceId texture = new SemanticResourceId(76L);
        SemanticResourceId view = new SemanticResourceId(77L);
        table.register(texture, new SemanticResourceDescriptor.Texture(1L | 4L,
                SemanticFormat.RGBA8_UNORM, 4, 4, 1, 1, false, SemanticTextureDimension.TEXTURE_2D, 1, 1));
        table.register(view, new SemanticResourceDescriptor.TextureView(texture, 0, 1, 0, 1,
                SemanticTextureViewDimension.TEXTURE_2D, SemanticTextureAspect.COLOR));
        require(table.close(texture).isEmpty(), "parent texture was retired while its view was live");
        require(table.textureView(view).texture().width() == 4,
                "live texture view lost its retained parent storage");
        require(table.close(view).isPresent(), "last texture view did not release the parent generation");
    }

    private static void verifyNonStorageLifetime() {
        RendererApiResourceTable table = new RendererApiResourceTable(4);
        SemanticResourceId fence = new SemanticResourceId(78L);
        table.register(fence, new SemanticResourceDescriptor.Fence());
        require(table.close(fence).isEmpty(), "non-storage fence produced an API generation");
        require(table.size() == 0, "non-storage fence identity was retained after close");
    }

    private static void verifyTextureShapeAndViewProjection() {
        RendererApiResourceTable table = new RendererApiResourceTable(8);
        SemanticResourceId textureId = new SemanticResourceId(72L);
        SemanticResourceId viewId = new SemanticResourceId(73L);
        table.register(textureId, new SemanticResourceDescriptor.Texture(1L | 4L, SemanticFormat.RGBA8_UNORM,
                64, 64, 6, 1, true, SemanticTextureDimension.TEXTURE_2D, 1, 1));
        table.register(viewId, new SemanticResourceDescriptor.TextureView(textureId, 0, 1, 0, 6,
                SemanticTextureViewDimension.CUBE, SemanticTextureAspect.COLOR));
        var texture = table.texture(textureId);
        require(texture == table.texture(textureId),
                "repeated storage projection manufactured a new texture descriptor");
        require(texture.dimension() == top.ceroxe.rt.renderer.api.TextureDimension.TEXTURE_2D
                        && texture.depth() == 1 && texture.arrayLayerCount() == 6 && texture.sampleCount() == 1,
                "texture storage shape was not projected exactly");
        var view = table.textureView(viewId);
        require(view == table.textureView(viewId),
                "repeated view projection manufactured a new descriptor");
        require(view.texture() == texture,
                "texture view did not retain the stable projected storage descriptor");
        require(view.dimension() == top.ceroxe.rt.renderer.api.TextureViewDimension.CUBE
                        && view.range().arrayLayerCount() == 6,
                "texture view shape or layer range was not projected exactly");

        SemanticResourceId samplerId = new SemanticResourceId(79L);
        table.register(samplerId, new SemanticResourceDescriptor.Sampler(
                SemanticResourceDescriptor.AddressMode.REPEAT,
                SemanticResourceDescriptor.AddressMode.CLAMP_TO_EDGE,
                SemanticResourceDescriptor.FilterMode.LINEAR,
                SemanticResourceDescriptor.FilterMode.NEAREST, 8, OptionalDouble.empty()));
        require(table.sampler(samplerId) == table.sampler(samplerId),
                "repeated sampler projection manufactured a new descriptor");

        SemanticResourceId volumeId = new SemanticResourceId(74L);
        SemanticResourceId volumeViewId = new SemanticResourceId(75L);
        table.register(volumeId, new SemanticResourceDescriptor.Texture(1L, SemanticFormat.RGBA8_UNORM,
                8, 4, 1, 3, false, SemanticTextureDimension.TEXTURE_3D, 4, 1));
        table.register(volumeViewId, new SemanticResourceDescriptor.TextureView(volumeId, 1, 2, 0, 1,
                SemanticTextureViewDimension.TEXTURE_3D, SemanticTextureAspect.COLOR));
        var volume = table.texture(volumeId);
        require(volume.dimension() == top.ceroxe.rt.renderer.api.TextureDimension.TEXTURE_3D
                        && volume.depth() == 4 && volume.arrayLayerCount() == 1,
                "three-dimensional storage shape was not projected exactly");
        require(table.textureView(volumeViewId).dimension()
                        == top.ceroxe.rt.renderer.api.TextureViewDimension.TEXTURE_3D,
                "three-dimensional view shape was not projected exactly");
    }

    private static void verifyContentDerivedSpirvKeys() {
        SpirvProgramKey first = SpirvProgramKey.from(pipeline(Map.of("FOG", "1", "LIGHT", "0"),
                Set.of("ALPHA_TEST", "USE_FOG"), "void main() { gl_Position = vec4(1.0); }"));
        SpirvProgramKey equivalent = SpirvProgramKey.from(pipeline(Map.of("LIGHT", "0", "FOG", "1"),
                Set.of("USE_FOG", "ALPHA_TEST"), "void main() { gl_Position = vec4(1.0); }"));
        SpirvProgramKey changed = SpirvProgramKey.from(pipeline(Map.of("FOG", "2", "LIGHT", "0"),
                Set.of("ALPHA_TEST", "USE_FOG"), "void main() { gl_Position = vec4(1.0); }"));
        require(first.equals(equivalent), "equivalent shader content received different cache keys");
        require(!first.equals(changed), "changed shader definition reused stale SPIR-V key");
        expectFailure(() -> SpirvProgramKey.from(new PipelineState("incomplete",
                new PipelineState.ShaderProgram("vertex", "fragment", "main", "main", Optional.empty(),
                        Optional.of("void main() {}"), Map.of(), Set.of(), List.of(), Optional.empty()),
                List.of(), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty())),
                "missing GLSL source was accepted for compilation");
    }

    private static void verifyProjectionLedgerCannotHideLoss() {
        RtProjectionLedger ledger = new RtProjectionLedger();
        ledger.accepted();
        ledger.rejected(RtProjectionLedger.Rejection.OWNED_CONTENT_UNAVAILABLE);
        RtProjectionLedger.Snapshot snapshot = ledger.snapshot();
        require(snapshot.accepted() == 1L && !snapshot.complete(), "projection loss was hidden");
        expectFailure(snapshot::requireComplete, "incomplete projection passed readiness");
    }

    private static void verifyProjectionFrameWindow() {
        RtProjectionLedger ledger = new RtProjectionLedger();
        ledger.rejected(RtProjectionLedger.Rejection.UNSUPPORTED_TRANSFER);
        ledger.beginFrame();
        require(ledger.frameSnapshot().complete(), "historical projection rejection poisoned a new frame");
        ledger.rejected(RtProjectionLedger.Rejection.RESOURCE_NOT_RESIDENT);
        expectFailure(ledger.frameSnapshot()::requireComplete,
                "current-frame projection rejection was not fail-closed");
        require(!ledger.snapshot().complete(), "lifetime rejection diagnostics were discarded");
    }

    private static void verifyExactRtGeometryAndBoundedReuse() {
        RendererApiResourceTable table = new RendererApiResourceTable(4);
        SemanticResourceId vertex = new SemanticResourceId(81L);
        table.register(vertex, new SemanticResourceDescriptor.Buffer(8L | 32L, 36L));
        table.observeContentVersion(vertex, 1L);
        PipelineState pipeline = new PipelineState("rt-geometry", new PipelineState.ShaderProgram(
                "vertex", "fragment", "main", "main", Optional.of("void main() {}"), Optional.of("void main() {}"),
                Map.of(), Set.of(), List.of(), Optional.empty()), List.of(new PipelineState.VertexBinding(0,
                        new VertexLayout(12, 0, List.of(new VertexLayout.Attribute("Position", 0, 0,
                                SemanticFormat.RGB32_FLOAT))))), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, false,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
        SemanticDrawState draw = new FixedDrawState(pipeline, vertex, 36L, null,
                SemanticDrawState.IndexEncoding.UINT32);
        RayTracingGeometryMapper.PositionBinding position =
                new RayTracingGeometryMapper.PositionBinding(0, "Position", 0);
        RayTracingGeometryMapper.MappedGeometry first = RayTracingGeometryMapper.map(table, draw,
                0, 0, 3, 1, 0, false, null, position);
        require(first.geometry().vertices().resource().usage().contains(
                        top.ceroxe.rt.renderer.api.BufferUsage.ACCELERATION_STRUCTURE_BUILD_INPUT),
                "vertex resource was not published with AS build usage");

        SemanticResourceId generatedTopologyVertex = new SemanticResourceId(82L);
        table.register(generatedTopologyVertex, new SemanticResourceDescriptor.Buffer(8L | 32L, 120L));
        table.observeContentVersion(generatedTopologyVertex, 1L);
        PipelineState fanPipeline = new PipelineState("rt-fan", pipeline.shaders(), pipeline.vertexBindings(),
                PipelineState.PrimitiveTopology.TRIANGLE_FAN, pipeline.raster(), pipeline.colorTargets(),
                pipeline.depthState());
        SemanticDrawState fanDraw = new FixedDrawState(fanPipeline, generatedTopologyVertex, 120L, null, null);
        RayTracingGeometryMapper.MappedGeometry fan = RayTracingGeometryMapper.map(table, fanDraw,
                0, 0, 10, 1, 0, false, null, position);
        require(fan.geometry().indices().isPresent() && fan.geometry().indexCount() == 24
                        && fan.generatedResources().size() == 1,
                "non-indexed fan did not publish its exact generated triangle index stream");

        PipelineState quadPipeline = new PipelineState("rt-quads", pipeline.shaders(), pipeline.vertexBindings(),
                PipelineState.PrimitiveTopology.QUADS, pipeline.raster(), pipeline.colorTargets(),
                pipeline.depthState());
        SemanticDrawState quadDraw = new FixedDrawState(quadPipeline, generatedTopologyVertex, 120L, null, null);
        RayTracingGeometryMapper.MappedGeometry quads = RayTracingGeometryMapper.map(table, quadDraw,
                0, 0, 8, 1, 0, false, null, position);
        require(quads.geometry().indices().isPresent() && quads.geometry().indexCount() == 12
                        && quads.generatedResources().size() == 1,
                "non-indexed quads did not publish their exact generated triangle index stream");
        try (RtAccelerationStructurePlanner planner = new RtAccelerationStructurePlanner(2)) {
            RtAccelerationStructurePlanner.Plan built = planner.resolve(first);
            RtAccelerationStructurePlanner.Plan reused = planner.resolve(first);
            require(built.changed() && built.build().isPresent(), "first geometry did not produce a BLAS build");
            require(!reused.changed() && reused.build().isEmpty(), "unchanged geometry rebuilt its BLAS");
            planner.commit();
            table.observeContentVersion(vertex, 2L);
            RayTracingGeometryMapper.MappedGeometry changed = RayTracingGeometryMapper.map(table, draw,
                    0, 0, 3, 1, 0, false, null, position);
            RtAccelerationStructurePlanner.Plan replacement = planner.resolve(changed);
            require(replacement.changed() && replacement.predecessor().isPresent(),
                    "changed vertex content did not replace the BLAS");
            planner.commit();
            table.observeContentVersion(vertex, 3L);
            RayTracingGeometryMapper.MappedGeometry rolledBack = RayTracingGeometryMapper.map(table, draw,
                    0, 0, 3, 1, 0, false, null, position);
            RtAccelerationStructurePlanner.Plan staged = planner.resolve(rolledBack);
            planner.rollback();
            RtAccelerationStructurePlanner.Plan retried = planner.resolve(rolledBack);
            require(staged.resource().equals(retried.resource()),
                    "BLAS rollback consumed a resource identity");
            planner.commit();
        }
        PipelineState nonTriangles = new PipelineState("non-triangle", pipeline.shaders(), pipeline.vertexBindings(),
                PipelineState.PrimitiveTopology.LINES, pipeline.raster(), pipeline.colorTargets(), pipeline.depthState());
        SemanticDrawState invalid = new FixedDrawState(nonTriangles, vertex, 36L, null,
                null);
        expectFailure(() -> RayTracingGeometryMapper.map(table, invalid, 0, 0, 3, 1, 0, false,
                null, position), "non-triangle draw entered RT geometry");
    }

    private static void verifyWorldCaptureCoordinator() {
        RtCaptureCoordinator coordinator = new RtCaptureCoordinator(2);
        SemanticResourceId vertex = new SemanticResourceId(501L);
        coordinator.resourceRegistered(vertex, new SemanticResourceDescriptor.Buffer(32L, 36L));
        SemanticViewState view = new SemanticViewState(1.0, 2.0, 3.0, 4.0f, 5.0f, 70.0f, 1024.0f,
                "AIR", false, identityMatrix(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identityMatrix(), identityMatrix(), identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
        coordinator.beginWorldFrame(view);
        coordinator.resourceContentBorrowed(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                vertex, 0, 0L, 36L), null, 1L);
        PipelineState pipeline = pipeline(Map.of(), Set.of(), "void main() { }");
        SemanticDrawState draw = new FixedDrawState(pipeline, vertex, 36L, null, null);
        coordinator.draw(draw, 0, 0, 3, 1, 0, false, null);
        coordinator.submitted(1L, 1L);
        coordinator.endWorldFrame(640, 480);
        SemanticWorldFrame frame = coordinator.pollLatestWorldFrame().orElseThrow();
        require(frame.complete() && frame.draws().size() == 1 && frame.width() == 640,
                "world capture did not publish one complete immutable draw snapshot");
        require(frame.view().x() == 1.0 && frame.view().depthFar() == 1024.0f,
                "world capture did not retain the exact camera facts");
        coordinator.beginWorldFrame(view);
        coordinator.indirectDraw(draw, vertex, 0L, 1, false, null);
        coordinator.endWorldFrame(640, 480);
        SemanticWorldFrame rejected = coordinator.pollLatestWorldFrame().orElseThrow();
        require(!rejected.complete() && rejected.rejection().contains("indirect"),
                "unsupported indirect draw was silently accepted");
        require(frame.draws().size() == 1 && frame.draws().get(0).elementCount() == 3,
                "published world draw arena was mutated by the following frame");
        coordinator.close();

        OwnedSemanticAssets owned = new OwnedSemanticAssets(4, 4096);
        RtCaptureCoordinator decoded = new RtCaptureCoordinator(4);
        decoded.attachAssets(owned);
        owned.register(vertex, new SemanticResourceDescriptor.Buffer(32L, 36L));
        decoded.resourceRegistered(vertex, new SemanticResourceDescriptor.Buffer(32L, 36L));
        SemanticResourceId commandBuffer = new SemanticResourceId(502L);
        owned.register(commandBuffer, new SemanticResourceDescriptor.Buffer(512L, 16L));
        decoded.resourceRegistered(commandBuffer, new SemanticResourceDescriptor.Buffer(512L, 16L));
        ByteBuffer command = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder())
                .putInt(3).putInt(1).putInt(0).putInt(0);
        command.flip();
        try (BorrowedByteWindow bytes = BorrowedByteWindow.open(command)) {
            owned.promote(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                    commandBuffer, 0, 0L, 16L), bytes);
        }
        decoded.resourceContentBorrowed(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                commandBuffer, 0, 0L, 16L), null, 1L);
        decoded.beginWorldFrame(view);
        decoded.indirectDraw(draw, commandBuffer, 0L, 1, false, null);
        decoded.endWorldFrame(640, 480);
        SemanticWorldFrame decodedFrame = decoded.pollLatestWorldFrame().orElseThrow();
        require(decodedFrame.complete() && decodedFrame.draws().size() == 1,
                "owned indirect command was not decoded into an equivalent draw");
        decoded.close();
    }

    /**
     * A terminal submit may reach the ingress worker after the next host frame has already
     * started. The coordinator must reject that next admission without waiting, preserve the
     * pending immutable world, and reopen only after the worker seals it.
     */
    private static void verifyDelayedSemanticSealDoesNotMixFrames() {
        RtCaptureCoordinator coordinator = new RtCaptureCoordinator(4);
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 4096);
        coordinator.attachAssets(assets);
        SemanticFramePackage.Builder builder = new SemanticFramePackage.Builder();
        builder.attachSourceAssets(assets);
        CountDownLatch submitEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch packageReady = new CountDownLatch(1);
        SemanticPackageIngress ingress = new SemanticPackageIngress(builder, 4, 32,
                coordinator::semanticIngressOverflow, coordinator::semanticIngressFrameBegan, () -> {
                    submitEntered.countDown();
                    try {
                        if (!releaseWorker.await(5L, TimeUnit.SECONDS)) {
                            throw new AssertionError("semantic worker delay gate timed out");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("semantic worker delay gate interrupted", interrupted);
                    }
                    coordinator.semanticIngressSubmitted();
                });
        coordinator.attachPackageBuilder(builder);
        coordinator.attachPackageIngress(ingress);
        coordinator.attachPackageReadyConsumer(frame -> {
            frame.close();
            packageReady.countDown();
        });
        try {
            SemanticViewState view = testView();
            coordinator.beginWorldFrame(view);
            coordinator.endWorldFrame(64, 64);
            coordinator.submitted(1L, 1L);
            ingress.submitted(1L, 1L);
            ingress.submissionTail();
            try {
                require(submitEntered.await(5L, TimeUnit.SECONDS),
                        "semantic worker did not reach the delayed terminal submit");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("semantic worker delay test interrupted", interrupted);
            }

            long beginNanos = System.nanoTime();
            coordinator.beginWorldFrame(view);
            long admissionNanos = System.nanoTime() - beginNanos;
            require(admissionNanos < TimeUnit.MILLISECONDS.toNanos(100L),
                    "Render thread waited for semantic worker during frame admission");
            coordinator.endWorldFrame(64, 64);

            releaseWorker.countDown();
            try {
                require(packageReady.await(5L, TimeUnit.SECONDS),
                        "pending semantic package was not sealed after worker release");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("semantic package seal test interrupted", interrupted);
            }
            coordinator.beginWorldFrame(view);
            coordinator.endWorldFrame(64, 64);
        } finally {
            releaseWorker.countDown();
            ingress.close();
            coordinator.close();
        }
    }

    private static SemanticViewState testView() {
        return new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f, 1024.0f,
                "AIR", false, identityMatrix(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identityMatrix(), identityMatrix(), identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
    }

    /**
     * The source handle may disappear during a vanilla world interval (for example when a
     * dynamic UBO grows).  G2 must retain its already-owned bytes until provider preparation has
     * consumed the captured frame, then release the hold instead of leaking the resource.
     */
    private static void verifyCaptureRetainsClosedDrawResource() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(4, 4096);
        RtCaptureCoordinator coordinator = new RtCaptureCoordinator(2);
        coordinator.attachAssets(assets);
        SemanticResourceId vertex = new SemanticResourceId(601L);
        SemanticResourceDescriptor.Buffer descriptor = new SemanticResourceDescriptor.Buffer(32L, 36L);
        assets.register(vertex, descriptor);
        coordinator.resourceRegistered(vertex, descriptor);
        ByteBuffer bytes = ByteBuffer.allocate(36);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            assets.promote(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(vertex, 0, 0L, 36L), borrowed);
        }
        SemanticViewState view = new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f,
                1024.0f, "AIR", false, identityMatrix(), SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identityMatrix(), identityMatrix(), identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
        coordinator.beginWorldFrame(view);
        coordinator.resourceContentBorrowed(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                vertex, 0, 0L, 36L), null, 1L);
        SemanticDrawState draw = new FixedDrawState(pipeline(Map.of(), Set.of(), "void main() { }"),
                vertex, 36L, null, null);
        coordinator.draw(draw, 0, 0, 3, 1, 0, false, null);
        // Match the real callback order: the stream closes its owned source before the fanout
        // reports the close to the world coordinator.
        assets.close(vertex);
        coordinator.resourceClosed(vertex);
        coordinator.endWorldFrame(64, 64);
        SemanticWorldFrame frame = coordinator.pollLatestWorldFrame().orElseThrow();
        require(frame.complete() && frame.resources().containsKey(vertex),
                "a source close discarded a resource still referenced by the captured draw");
        require(assets.hasKnownContent(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(
                vertex, 0, 0L, 36L)), "closed captured bytes were released before provider preparation");
        coordinator.releaseCapturedFrame(frame);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "captured resource hold was not released after frame consumption");
        coordinator.close();
    }

    /**
     * CFR retires transient framebuffer storage after LevelRenderer returns, while the encoder
     * can still present and submit that same world transaction. The coordinator must retain the
     * view and its parent through that terminal window instead of removing the parent descriptor
     * between the world snapshot and the present checkpoint.
     */
    private static void verifyCaptureRetainsClosedAttachmentAcrossTerminalBoundary() {
        OwnedSemanticAssets assets = new OwnedSemanticAssets(8, 4096);
        RtCaptureCoordinator coordinator = new RtCaptureCoordinator(4);
        coordinator.attachAssets(assets);
        SemanticResourceId texture = new SemanticResourceId(602L);
        SemanticResourceId view = new SemanticResourceId(603L);
        SemanticResourceDescriptor.Texture textureDescriptor = new SemanticResourceDescriptor.Texture(
                15L, SemanticFormat.RGBA8_UNORM, 1, 1, 1, 1, false,
                SemanticTextureDimension.TEXTURE_2D, 1, 1);
        SemanticResourceDescriptor.TextureView viewDescriptor = new SemanticResourceDescriptor.TextureView(
                texture, 0, 1, 0, 1, SemanticTextureViewDimension.TEXTURE_2D,
                SemanticTextureAspect.COLOR);
        assets.register(texture, textureDescriptor);
        assets.register(view, viewDescriptor);
        coordinator.resourceRegistered(texture, textureDescriptor);
        coordinator.resourceRegistered(view, viewDescriptor);
        ByteBuffer bytes = ByteBuffer.allocate(4);
        try (BorrowedByteWindow borrowed = BorrowedByteWindow.open(bytes)) {
            assets.promote(new top.ceroxe.mcvulkanrt.semantic.SemanticContentSlice(texture, 0, 0L, 4L), borrowed);
        }

        coordinator.beginWorldFrame(testView());
        coordinator.renderTargetWritten(view, top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink.RenderTargetAspect.COLOR,
                0, top.ceroxe.mcvulkanrt.semantic.SemanticCommandSink.RenderTargetWriteOrigin.DRAW, 1L);
        coordinator.endWorldFrame(1, 1);

        // The native close order is parent storage first, then the view, before present/submit.
        assets.close(texture);
        coordinator.resourceClosed(texture);
        assets.close(view);
        coordinator.resourceClosed(view);
        coordinator.presented(view, 1, 1);

        SemanticWorldFrame frame = coordinator.pollLatestWorldFrame().orElseThrow();
        require(frame.complete() && frame.resources().containsKey(texture)
                        && frame.resources().containsKey(view),
                "terminal attachment close removed a resource fact from the captured world");
        coordinator.releaseCapturedFrame(frame);
        require(assets.state().resources() == 0 && assets.state().ownedBytes() == 0L,
                "terminal attachment capture hold was not released after frame consumption");
        coordinator.close();
    }

    private static void verifyCapturedViewOwnership() {
        float[] view = identityMatrix();
        float[] viewProjection = identityMatrix();
        SemanticViewState captured = new SemanticViewState(10.0, 20.0, 30.0, 1.0f, 2.0f, 70.0f,
                2048.0f, "WATER", true, view, SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                view, viewProjection, identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f));
        view[0] = 99.0f;
        viewProjection[15] = 99.0f;
        require(captured.viewRotation()[0] == 1.0f && captured.viewRotationProjection()[15] == 1.0f,
                "captured camera retained caller-owned matrix storage");
        float[] returned = captured.viewRotation();
        returned[1] = 99.0f;
        require(captured.viewRotation()[1] == 0.0f,
                "captured camera exposed mutable matrix storage");
        expectFailure(() -> new SemanticViewState(0.0, 0.0, 0.0, 0.0f, 0.0f, 70.0f, 1.0f,
                "AIR", false, new float[15], SemanticViewState.MatrixLayout.COLUMN_MAJOR,
                identityMatrix(), identityMatrix(), identityMatrix(),
                SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, 1, 1, 0.0, 1.0),
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState("NONE", 0f, 0f, 0f, 1f,
                        0f, 1f, 0f, 1f, 1f, 1f)),
                "invalid camera matrix length was accepted");

        RtCaptureCoordinator missing = new RtCaptureCoordinator(1);
        missing.beginWorldFrame();
        missing.endWorldFrame(1, 1);
        SemanticWorldFrame rejected = missing.pollLatestWorldFrame().orElseThrow();
        require(!rejected.complete() && rejected.rejection().contains("camera"),
                "camera-less capture was silently marked complete");
        missing.close();
    }

    private static float[] identityMatrix() {
        return new float[]{1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 0.0f, 1.0f};
    }

    private static void verifyBoundedTlasUpdates() {
        AccelerationStructureResource blas = new AccelerationStructureResource(new RenderResourceId(91L),
                ResourceVersion.initial(), AccelerationStructureKind.BOTTOM_LEVEL, false);
        AccelerationStructureInstance instance = new AccelerationStructureInstance(blas,
                AffineTransform3x4.identity(), 0, 0xff, 0, false, false);
        try (RtTopLevelAccelerationStructurePlanner planner = new RtTopLevelAccelerationStructurePlanner(92L)) {
            var first = planner.resolve(List.of(instance), false);
            planner.commit();
            var same = planner.resolve(List.of(instance), false);
            require(first.changed() && first.build().isPresent(), "initial TLAS build was omitted");
            require(!same.changed() && same.build().isEmpty(), "unchanged TLAS was rebuilt");
            AccelerationStructureInstance moved = new AccelerationStructureInstance(blas,
                    new AffineTransform3x4(1, 0, 0, 2, 0, 1, 0, 0, 0, 0, 1, 0), 0, 0xff, 0, false, false);
            expectFailure(() -> planner.resolve(List.of(moved), false),
                    "in-flight TLAS was updated without completion evidence");
            var update = planner.resolve(List.of(moved), true);
            require(update.changed() && update.build().orElseThrow().mode()
                            == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.UPDATE,
                    "completed TLAS change did not use UPDATE");
            planner.rollback();
            var retriedUpdate = planner.resolve(List.of(moved), true);
            require(retriedUpdate.changed() && retriedUpdate.build().orElseThrow().mode()
                            == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.UPDATE,
                    "TLAS rollback left the previous instance list unusable");
            planner.commit();

            AccelerationStructureInstance second = new AccelerationStructureInstance(blas,
                    AffineTransform3x4.identity(), 1, 0xff, 0, false, false);
            var replacement = planner.resolve(List.of(moved, second), true);
            require(replacement.changed() && replacement.build().orElseThrow().mode()
                            == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.BUILD,
                    "TLAS instance-count change incorrectly used UPDATE");
            require(replacement.predecessor().isPresent()
                            && !replacement.resource().equals(replacement.predecessor().orElseThrow()),
                    "TLAS shape replacement did not expose an independent predecessor");
            planner.rollback();
            var retriedReplacement = planner.resolve(List.of(moved, second), true);
            require(retriedReplacement.build().orElseThrow().mode()
                            == top.ceroxe.rt.renderer.api.AccelerationStructureBuildMode.BUILD,
                    "TLAS replacement rollback did not preserve shape-change semantics");
            planner.commit();
        }
    }

    private static final class FixedDrawState implements SemanticDrawState {
        private final PipelineState pipeline;
        private final SemanticResourceId vertex;
        private final long vertexLength;
        private final SemanticResourceId index;
        private final IndexEncoding indexEncoding;

        private FixedDrawState(PipelineState pipeline, SemanticResourceId vertex, long vertexLength,
                SemanticResourceId index, IndexEncoding indexEncoding) {
            this.pipeline = pipeline;
            this.vertex = vertex;
            this.vertexLength = vertexLength;
            this.index = index;
            this.indexEncoding = indexEncoding;
        }

        @Override public PipelineState pipeline() { return pipeline; }
        @Override public int vertexBufferCount() { return 1; }
        @Override public int vertexBufferSlot(int index) { return 0; }
        @Override public SemanticResourceId vertexBufferResource(int index) { return vertex; }
        @Override public long vertexBufferOffset(int index) { return 0L; }
        @Override public long vertexBufferLength(int index) { return vertexLength; }
        @Override public SemanticResourceId indexBuffer() { return index; }
        @Override public IndexEncoding indexEncoding() { return indexEncoding; }
        @Override public int uniformCount() { return 0; }
        @Override public String uniformName(int index) { throw new IndexOutOfBoundsException(); }
        @Override public SemanticResourceId uniformResource(int index) { throw new IndexOutOfBoundsException(); }
        @Override public long uniformOffset(int index) { throw new IndexOutOfBoundsException(); }
        @Override public long uniformLength(int index) { throw new IndexOutOfBoundsException(); }
        @Override public int textureCount() { return 0; }
        @Override public String textureName(int index) { throw new IndexOutOfBoundsException(); }
        @Override public SemanticResourceId textureView(int index) { throw new IndexOutOfBoundsException(); }
        @Override public SemanticResourceId sampler(int index) { throw new IndexOutOfBoundsException(); }
        @Override public boolean scissorEnabled() { return false; }
        @Override public int scissorX() { return 0; }
        @Override public int scissorY() { return 0; }
        @Override public int scissorWidth() { return 0; }
        @Override public int scissorHeight() { return 0; }
    }

    private static PipelineState pipeline(Map<String, String> values, Set<String> flags, String vertexSource) {
        VertexLayout layout = new VertexLayout(16, 0, List.of(
                new VertexLayout.Attribute("Position", 0, 0, SemanticFormat.RGBA32_FLOAT)));
        return new PipelineState("self-test", new PipelineState.ShaderProgram("vertex", "fragment", "main", "main",
                Optional.of(vertexSource), Optional.of("void main() { }"), values, flags,
                List.of(new PipelineState.BindGroup(
                        List.of("Sampler0"),
                        List.of(new PipelineState.UniformBinding(
                                "ModelViewMat", PipelineState.UniformKind.UNIFORM_BUFFER, Optional.empty())))),
                Optional.of(new PipelineState.ShaderInterface(List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), Optional.empty()))),
                List.of(new PipelineState.VertexBinding(0, layout)), PipelineState.PrimitiveTopology.TRIANGLES,
                new PipelineState.RasterState(PipelineState.PolygonMode.FILL, true,
                        PipelineState.FrontFace.COUNTER_CLOCKWISE, Optional.empty(),
                        new PipelineState.MultisampleState(1, false, false)), List.of(), Optional.empty());
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
