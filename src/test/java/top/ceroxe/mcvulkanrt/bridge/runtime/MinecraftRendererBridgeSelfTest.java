package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.CameraState;
import top.ceroxe.mcvulkanrt.renderer.api.EnvironmentState;
import top.ceroxe.mcvulkanrt.renderer.api.GpuFrameLease;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRenderer;
import top.ceroxe.mcvulkanrt.renderer.api.RenderFrameRequest;
import top.ceroxe.mcvulkanrt.renderer.api.RendererDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.SubmissionRejectedException;

import java.util.ArrayDeque;
import java.util.Optional;

/** Contract coverage for the unique Minecraft-to-renderer ordering and lease authority. */
public final class MinecraftRendererBridgeSelfTest {
    private MinecraftRendererBridgeSelfTest() {
    }

    public static void main(String[] args) {
        publishesOnlyAcceptedDenseGenerations();
        resetsWorldWithoutReusingRevision();
        coalescesFactBatchesDeterministically();
        retainsMutationsArrivingDuringAcknowledgement();
        suppressesRepeatedStableAssetGenerations();
        neutralizesRemovalOfUnpublishedAssets();
        tracksOnlyUniqueSuccessfulResourceReloads();
        convertsOnlyCompleteSectionFacts();
        rejectsLateCompiledSectionGenerations();
        tracksSparseSectionVisibility();
        publishesOnlyAfterExplicitDrain();
        preservesStateAcrossRecoverableBackpressure();
        preservesPendingFactBatchAcrossBackpressure();
        tracksExactFrameAndLeaseLifetime();
        makesBackendContractFailureTerminal();
        System.out.println("MinecraftRendererBridgeSelfTest passed");
    }

    private static void publishesOnlyAcceptedDenseGenerations() {
        FakeRenderer renderer = new FakeRenderer();
        try (MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer)) {
            require(bridge.apply(SceneTransaction.empty(0L)) == 0L, "first scene revision must be zero");
            expectFailure(() -> bridge.apply(SceneTransaction.empty(2L)), IllegalArgumentException.class);
            require(bridge.snapshot().acceptedSceneRevision() == 0L,
                    "rejected local ordering must not advance bridge authority");
            require(bridge.apply(SceneTransaction.empty(1L)) == 1L,
                    "the exact missing revision must remain admissible");
        }
        require(renderer.closeCalls == 1, "bridge must close its renderer exactly once");
    }

    private static void preservesStateAcrossRecoverableBackpressure() {
        FakeRenderer renderer = new FakeRenderer();
        MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer);
        renderer.rejectNextScene = true;
        expectFailure(() -> bridge.apply(SceneTransaction.empty(0L)), SubmissionRejectedException.class);
        require(bridge.snapshot().state() == MinecraftRendererBridge.State.READY,
                "capacity refusal must remain retryable");
        require(bridge.apply(SceneTransaction.empty(0L)) == 0L,
                "capacity refusal must not consume the scene revision");

        renderer.rejectNextFrame = true;
        expectFailure(() -> bridge.submit(frameFacts()), SubmissionRejectedException.class);
        require(bridge.snapshot().submittedFrameSequence() == -1L,
                "capacity refusal must not consume the frame sequence");
        require(bridge.submit(frameFacts()) == 0L, "the refused frame sequence must remain retryable");
        bridge.close();
    }

    private static void resetsWorldWithoutReusingRevision() {
        FakeRenderer renderer = new FakeRenderer();
        try (MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer)) {
            bridge.apply(SceneTransaction.empty(0L));
            require(bridge.resetScene() == 1L, "world reset must advance the global scene revision");
            require(renderer.lastTransaction != null && renderer.lastTransaction.reset(),
                    "world reset must be represented as an atomic reset transaction");
            require(renderer.lastTransaction.revision() == 1L,
                    "world reset transaction must use the next contiguous revision");
        }
    }

    private static void coalescesFactBatchesDeterministically() {
        SceneDeltaAccumulator accumulator = new SceneDeltaAccumulator();
        accumulator.upsert(new top.ceroxe.mcvulkanrt.renderer.api.SceneLight(
                7L, top.ceroxe.mcvulkanrt.renderer.api.SceneLight.Type.POINT,
                1.0, 2.0, 3.0, 0.0F, 0.0F, 0.0F,
                1.0F, 0.5F, 0.25F, 4.0F, 8.0F, 0.0F, 0.0F, true
        ));
        accumulator.removeLight(7L);
        accumulator.upsert(new top.ceroxe.mcvulkanrt.renderer.api.SceneLight(
                7L, top.ceroxe.mcvulkanrt.renderer.api.SceneLight.Type.POINT,
                9.0, 2.0, 3.0, 0.0F, 0.0F, 0.0F,
                1.0F, 0.5F, 0.25F, 4.0F, 8.0F, 0.0F, 0.0F, true
        ));
        SceneDelta delta = accumulator.drain();
        require(delta.upserts().lights().size() == 1 && delta.removals().lightIds().remaining() == 0,
                "last upsert must cancel a pending removal");
        require(delta.upserts().lights().get(0).x() == 9.0,
                "last upsert must win deterministically");
        require(!accumulator.hasPendingChanges(), "drain must clear exactly the published batch");
    }

    private static void publishesOnlyAfterExplicitDrain() {
        FakeRenderer renderer = new FakeRenderer();
        SceneDeltaAccumulator accumulator = new SceneDeltaAccumulator();
        accumulator.merge(SceneDelta.resetBatch());
        SceneDelta batch = accumulator.drain();
        try (MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer)) {
            require(bridge.apply(batch) == 0L, "reset batch must publish as the first generation");
            require(renderer.lastTransaction.reset(), "drained reset batch must preserve reset semantics");
        }
    }

    private static void retainsMutationsArrivingDuringAcknowledgement() {
        SceneDeltaAccumulator accumulator = new SceneDeltaAccumulator();
        accumulator.upsert(light(1.0));
        SceneDeltaAccumulator.PendingBatch first = accumulator.snapshotPending();

        // This models a worker replacing the same section/entity while the render thread is
        // submitting the earlier snapshot. Selective acknowledgement must retire only the value
        // that was actually accepted, never the newer replacement.
        accumulator.upsert(light(2.0));
        accumulator.acknowledge(first);
        SceneDelta pending = accumulator.snapshot();
        require(pending.upserts().lights().size() == 1, "replacement arriving during submit was lost");
        require(pending.upserts().lights().get(0).x() == 2.0,
                "acknowledgement retired a newer value for the same stable identity");
    }

    private static void suppressesRepeatedStableAssetGenerations() {
        SceneAssetStagingLedger ledger = new SceneAssetStagingLedger();
        top.ceroxe.mcvulkanrt.renderer.api.TextureAsset first = texture(31L, 1);
        SceneDelta initial = ledger.filter(textureDelta(first, false));
        require(initial.upserts().textures().size() == 1,
                "the first texture generation must be staged");
        require(ledger.filter(textureDelta(first, false)).upserts().textures().isEmpty(),
                "the same immutable texture generation must not be staged per section");

        top.ceroxe.mcvulkanrt.renderer.api.TextureAsset replacement = texture(31L, 2);
        require(ledger.filter(textureDelta(replacement, false)).upserts().textures().size() == 1,
                "same-id replacement pixels must remain observable");
        require(ledger.filter(textureDelta(replacement, true)).upserts().textures().size() == 1,
                "scene reset must require dependencies to be restaged");
    }

    private static void neutralizesRemovalOfUnpublishedAssets() {
        SceneAssetResidencyLedger residency = new SceneAssetResidencyLedger();
        SceneDeltaAccumulator accumulator = new SceneDeltaAccumulator();
        SceneDelta upsert = new SceneDelta(
                false,
                new SceneTransaction.Upserts(
                        java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                        java.util.List.of(light(4.0))
                ),
                SceneTransaction.Removals.empty()
        );
        SceneDelta removal = new SceneDelta(
                false,
                SceneTransaction.Upserts.empty(),
                new SceneTransaction.Removals(
                        new long[0], new long[0], new long[0], new long[0], new long[]{17L}
                )
        );

        accumulator.merge(upsert, residency);
        accumulator.merge(removal, residency);
        require(!accumulator.hasPendingChanges(),
                "removal must neutralize an unpublished upsert without deleting a missing backend id");

        residency.accept(upsert);
        accumulator.merge(removal, residency);
        require(accumulator.snapshot().removals().lightIds().remaining() == 1,
                "an accepted resident identity must produce a real renderer removal");
    }

    private static void tracksOnlyUniqueSuccessfulResourceReloads() {
        ResourceReloadTracker tracker = new ResourceReloadTracker();
        java.util.concurrent.CompletableFuture<Void> shared = new java.util.concurrent.CompletableFuture<>();
        tracker.observe(shared);
        tracker.observe(shared);
        shared.complete(null);
        require(tracker.drainSuccessfulGenerations() == 1L,
                "one Minecraft pending future must publish exactly one successful generation");
        require(tracker.drainSuccessfulGenerations() == 0L,
                "consumed resource generations must not replay on later render boundaries");

        java.util.concurrent.CompletableFuture<Void> failed = new java.util.concurrent.CompletableFuture<>();
        tracker.observe(failed);
        failed.completeExceptionally(new IllegalStateException("expected test failure"));
        require(tracker.drainSuccessfulGenerations() == 0L,
                "failed resource reloads must preserve the currently rendered generation");

        java.util.concurrent.CompletableFuture<Void> oldClient = new java.util.concurrent.CompletableFuture<>();
        tracker.observe(oldClient);
        tracker.resetClient();
        oldClient.complete(null);
        require(tracker.drainSuccessfulGenerations() == 0L,
                "late completion from a closed client must not reset the successor scene");

        java.util.concurrent.CompletableFuture<Void> first = new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<Void> second = new java.util.concurrent.CompletableFuture<>();
        tracker.observe(first);
        tracker.observe(second);
        first.complete(null);
        second.complete(null);
        require(tracker.drainSuccessfulGenerations() == 2L,
                "distinct successful reload futures must retain distinct source generations");
    }

    private static SceneDelta textureDelta(
            top.ceroxe.mcvulkanrt.renderer.api.TextureAsset texture,
            boolean reset
    ) {
        return new SceneDelta(
                reset,
                new SceneTransaction.Upserts(
                        java.util.List.of(texture), java.util.List.of(), java.util.List.of(),
                        java.util.List.of(), java.util.List.of()
                ),
                SceneTransaction.Removals.empty()
        );
    }

    private static top.ceroxe.mcvulkanrt.renderer.api.TextureAsset texture(long id, int red) {
        return new top.ceroxe.mcvulkanrt.renderer.api.TextureAsset(
                id, 1, 1,
                top.ceroxe.mcvulkanrt.renderer.api.TextureAsset.ColorSpace.SRGB,
                top.ceroxe.mcvulkanrt.renderer.api.TextureAsset.AddressMode.CLAMP_TO_EDGE,
                top.ceroxe.mcvulkanrt.renderer.api.TextureAsset.AddressMode.CLAMP_TO_EDGE,
                top.ceroxe.mcvulkanrt.renderer.api.TextureAsset.Filter.NEAREST,
                new byte[]{(byte) red, 0, 0, (byte) 255}
        );
    }

    private static void convertsOnlyCompleteSectionFacts() {
        CompiledSectionFacts facts = new CompiledSectionFacts(
                4, 8, -2, 1L,
                new float[]{0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F},
                new float[]{0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                new float[0], new float[]{0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                new float[]{1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F},
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[]{0, 1, 2},
                new long[]{9L},
                java.util.List.of(),
                java.util.List.of(testMaterial(9L))
        );
        require(SectionAssetConversion.mesh(facts, 12L).triangleCount() == 1,
                "complete section facts must convert to one renderer mesh");
        top.ceroxe.mcvulkanrt.renderer.api.SceneInstance instance =
                SectionAssetConversion.instance(facts, 13L, 12L);
        require(instance.meshAssetId() == 12L,
                "converted section instance must reference the converted mesh");
        require(instance.transform().element(3) == 64.0F
                        && instance.transform().element(7) == 128.0F
                        && instance.transform().element(11) == -32.0F,
                "section-local geometry must be translated to the section world origin");
        CompiledSectionFacts empty = new CompiledSectionFacts(4, 8, -2, 2L,
                new float[0], new float[0], new float[0], new float[0], new float[0], new int[0],
                new int[0], new long[0], java.util.List.of(), java.util.List.of());
        require(!empty.hasGeometry(), "empty compiled section must remain explicit");
        expectFailure(() -> SectionAssetConversion.mesh(empty, 14L), IllegalArgumentException.class);
    }

    private static void rejectsLateCompiledSectionGenerations() {
        CompiledSectionTracker tracker = new CompiledSectionTracker(new SceneAssetIdAllocator());
        CompiledSectionTracker.Ticket first = tracker.request(1, 2, 3);
        CompiledSectionTracker.Ticket second = tracker.request(1, 2, 3);
        require(tracker.complete(first, triangleFacts(1L)).outcome() == CompiledSectionTracker.Outcome.STALE,
                "late compiler completion must not overwrite a newer requested generation");
        CompiledSectionTracker.Admission accepted = tracker.complete(second, triangleFacts(2L));
        require(accepted.outcome() == CompiledSectionTracker.Outcome.UPSERT,
                "latest compiler generation must be accepted");
        SceneDelta acceptedDelta = SectionAssetConversion.delta(accepted);
        require(acceptedDelta.upserts().meshes().size() == 1
                        && acceptedDelta.upserts().instances().size() == 1,
                "accepted section must publish mesh and instance atomically");
        long meshId = accepted.meshId();
        CompiledSectionTracker.Ticket emptyTicket = tracker.request(1, 2, 3);
        CompiledSectionTracker.Admission removed = tracker.complete(emptyTicket,
                new CompiledSectionFacts(
                        1, 2, 3, 3L,
                        new float[0], new float[0], new float[0], new float[0], new float[0], new int[0],
                        new int[0], new long[0], java.util.List.of(), java.util.List.of()
                ));
        require(removed.outcome() == CompiledSectionTracker.Outcome.REMOVE && removed.meshId() == meshId,
                "empty replacement must remove the same stable section asset identity");
        SceneDelta removalDelta = SectionAssetConversion.delta(removed);
        require(removalDelta.removals().meshIds().remaining() == 1
                        && removalDelta.removals().instanceIds().remaining() == 1,
                "empty replacement must retire instance and mesh in one transaction");

        CompiledSectionTracker.Ticket oldWorld = tracker.request(9, 8, 7);
        tracker.resetWorld();
        require(tracker.complete(oldWorld, new CompiledSectionFacts(
                9, 8, 7, oldWorld.generation(),
                new float[0], new float[0], new float[0], new float[0], new float[0], new int[0],
                new int[0], new long[0], java.util.List.of(), java.util.List.of()
        )).outcome() == CompiledSectionTracker.Outcome.STALE,
                "worker completion from the previous world epoch must be rejected");

        CompiledSectionTracker chunkTracker = new CompiledSectionTracker(new SceneAssetIdAllocator());
        CompiledSectionTracker.Ticket retiring = chunkTracker.request(11, 4, -3);
        chunkTracker.complete(retiring, new CompiledSectionFacts(
                11, 4, -3, retiring.generation(),
                new float[0], new float[0], new float[0], new float[0], new float[0], new int[0],
                new int[0], new long[0], java.util.List.of(), java.util.List.of()
        ));
        require(chunkTracker.retireChunk(11, -3).size() == 1,
                "authoritative chunk unload must retire every accepted section identity in the column");
        require(!chunkTracker.isCurrent(retiring),
                "chunk retirement must invalidate old async compiler tickets");
    }

    private static void tracksSparseSectionVisibility() {
        CompiledSectionTracker tracker = new CompiledSectionTracker(new SceneAssetIdAllocator());
        CompiledSectionTracker.Ticket ticket = tracker.request(1, 2, 3);
        CompiledSectionTracker.Admission accepted = tracker.complete(ticket, triangleFacts(1L));
        require(accepted.surfaceVisibility() == 1.0F,
                "new section instance must preserve the fully-visible API default");

        CompiledSectionTracker.VisibilityUpdate faded = tracker.observeVisibility(1, 2, 3, 0.25F);
        require(faded != null && faded.instanceId() == accepted.instanceId()
                        && faded.meshId() == accepted.meshId(),
                "visibility update lost the accepted section's stable identities");
        require(SectionAssetConversion.instance(faded).surfaceVisibility() == 0.25F,
                "section visibility did not survive renderer-api conversion");
        require(tracker.observeVisibility(1, 2, 3, 0.25F) == null,
                "identical visibility value produced a redundant instance write");

        CompiledSectionTracker.Ticket emptyTicket = tracker.request(1, 2, 3);
        tracker.complete(emptyTicket, new CompiledSectionFacts(
                1, 2, 3, emptyTicket.generation(),
                new float[0], new float[0], new float[0], new float[0], new float[0], new int[0],
                new int[0], new long[0], java.util.List.of(), java.util.List.of()
        ));
        require(tracker.observeVisibility(1, 2, 3, 0.5F) == null,
                "visibility observation resurrected an accepted empty section");
    }


    private static CompiledSectionFacts triangleFacts(long generation) {
        return new CompiledSectionFacts(
                1, 2, 3, generation,
                new float[]{0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F, 1.0F, 0.0F},
                new float[]{0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                new float[0], new float[]{0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                new float[]{1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F},
                new int[]{0xffff_ffff, 0xffff_ffff, 0xffff_ffff},
                new int[]{0, 1, 2},
                new long[]{9L},
                java.util.List.of(),
                java.util.List.of(testMaterial(9L))
        );
    }

    private static top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset testMaterial(long id) {
        return new top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset(
                id,
                top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset.BlendMode.OPAQUE,
                0xffff_ffff,
                -1L, -1L, -1L, -1L,
                0, 0.0F, 0.5F, 1.0F, 0.0F, 0.0F, 1.0F, false
        );
    }

    private static top.ceroxe.mcvulkanrt.renderer.api.SceneLight light(double x) {
        return new top.ceroxe.mcvulkanrt.renderer.api.SceneLight(
                17L, top.ceroxe.mcvulkanrt.renderer.api.SceneLight.Type.POINT,
                x, 2.0, 3.0, 0.0F, 0.0F, 0.0F,
                1.0F, 0.5F, 0.25F, 4.0F, 8.0F, 0.0F, 0.0F, true
        );
    }

    private static void tracksExactFrameAndLeaseLifetime() {
        FakeRenderer renderer = new FakeRenderer();
        MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer);
        bridge.apply(SceneTransaction.empty(0L));
        bridge.submit(frameFacts());
        FakeLease lease = new FakeLease(0L, 0L);
        renderer.frames.add(lease);

        PresentedFrame frame = bridge.acquireLatestFrame();
        require(frame != null && bridge.snapshot().outstandingLeases() == 1,
                "acquired frame must remain bridge-owned until close");
        frame.release(new GpuFrameLease.CpuCompleted());
        frame.close();
        frame.close();
        require(lease.releaseCalls == 1 && lease.closeCalls == 1,
                "consumer completion and lease close must be exact once");
        require(bridge.snapshot().outstandingLeases() == 0,
                "closed frame must retire bridge lease ownership");
        bridge.close();
    }

    private static void preservesPendingFactBatchAcrossBackpressure() {
        SceneDeltaAccumulator accumulator = new SceneDeltaAccumulator();
        accumulator.merge(SceneDelta.resetBatch());
        SceneDeltaAccumulator.PendingBatch first = accumulator.snapshotPending();
        FakeRenderer renderer = new FakeRenderer();
        renderer.rejectNextScene = true;
        try (MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer)) {
            expectFailure(() -> bridge.apply(first.delta()), SubmissionRejectedException.class);
            require(accumulator.snapshot().equals(first.delta()),
                    "caller-owned batch must remain unchanged after renderer backpressure");
            require(bridge.apply(accumulator.snapshot()) == 0L,
                    "the same immutable batch must be retryable after backpressure");
            accumulator.acknowledge(first);
            require(!accumulator.hasPendingChanges(), "acknowledgement must retire exactly the accepted batch");
        }
    }

    private static void makesBackendContractFailureTerminal() {
        FakeRenderer renderer = new FakeRenderer();
        MinecraftRendererBridge bridge = new MinecraftRendererBridge(renderer);
        renderer.returnWrongSceneRevision = true;
        expectFailure(() -> bridge.apply(SceneTransaction.empty(0L)), IllegalStateException.class);
        require(bridge.snapshot().state() == MinecraftRendererBridge.State.FAILED,
                "backend contract divergence must be terminal");
        require(renderer.closeCalls == 1, "terminal transition must close renderer ownership");
        expectFailure(() -> bridge.apply(SceneTransaction.empty(0L)), IllegalStateException.class);
        bridge.close();
        require(renderer.closeCalls == 1, "bridge must retain exact-once renderer ownership after failure");
    }

    private static FrameFacts frameFacts() {
        return new FrameFacts(
                1280,
                720,
                new CameraState(
                        0.0, 64.0, 0.0,
                        0.0F, 0.0F, -1.0F,
                        1.0F, 0.0F, 0.0F,
                        0.0F, 1.0F, 0.0F,
                        1.0F, 0.5625F
                ),
                EnvironmentState.neutral()
        );
    }

    private static void expectFailure(Runnable action, Class<? extends Throwable> type) {
        try {
            action.run();
        } catch (Throwable failure) {
            if (type.isInstance(failure)) {
                return;
            }
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + failure, failure);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeRenderer implements RayTracingRenderer {
        private final ArrayDeque<GpuFrameLease> frames = new ArrayDeque<>();
        private Status status = Status.READY;
        private boolean rejectNextScene;
        private boolean rejectNextFrame;
        private boolean returnWrongSceneRevision;
        private int closeCalls;
        private SceneTransaction lastTransaction;

        @Override public Status status() { return status; }

        @Override
        public SceneUpdateResult apply(SceneTransaction transaction) {
            lastTransaction = transaction;
            if (rejectNextScene) {
                rejectNextScene = false;
                throw new SubmissionRejectedException("test scene pressure", null);
            }
            return new SceneUpdateResult(transaction.revision() + (returnWrongSceneRevision ? 1L : 0L));
        }

        @Override
        public FrameSubmissionResult submit(RenderFrameRequest request) {
            if (rejectNextFrame) {
                rejectNextFrame = false;
                throw new SubmissionRejectedException("test frame pressure", null);
            }
            return new FrameSubmissionResult(request.sequence(), request.minimumSceneRevision());
        }

        @Override public GpuFrameLease acquireLatestFrame() { return frames.poll(); }

        @Override
        public RendererDiagnostics diagnostics() {
            return new RendererDiagnostics(
                    status, 0L, -1L, -1L, 0, 0, RendererDiagnostics.FrameGpuTiming.unavailable()
            );
        }

        @Override
        public void close() {
            closeCalls++;
            status = Status.CLOSED;
        }
    }

    private static final class FakeLease implements GpuFrameLease {
        private final FrameDescriptor descriptor;
        private final FakeHandle memory = new FakeHandle();
        private boolean released;
        private boolean closed;
        private int releaseCalls;
        private int closeCalls;

        private FakeLease(long sequence, long revision) {
            descriptor = new FrameDescriptor(
                    sequence, revision, 1280, 720, 37, 2, 0, 1, 0, 1,
                    1, 1, 1, 0, 0, 4096L, 0L, true
            );
        }

        @Override public FrameDescriptor descriptor() { return descriptor; }
        @Override public ExportedNativeHandle memoryHandle() { return memory; }
        @Override public Optional<AcquireSignal> acquireSignal() { return Optional.empty(); }

        @Override
        public void release(ConsumerCompletion completion) {
            if (released || closed) throw new IllegalStateException("lease already consumed");
            releaseCalls++;
            released = true;
        }

        @Override public boolean released() { return released; }
        @Override public boolean closed() { return closed; }

        @Override
        public void close() {
            if (closed) return;
            if (!released) throw new IllegalStateException("lease is not released");
            closeCalls++;
            closed = true;
            memory.close();
        }
    }

    private static final class FakeHandle implements GpuFrameLease.ExportedNativeHandle {
        private GpuFrameLease.HandleState state = GpuFrameLease.HandleState.EXPORTED;
        @Override public long value() { return 1L; }
        @Override public int vulkanHandleType() { return 1; }
        @Override public GpuFrameLease.ImportDisposition importDisposition() {
            return GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE;
        }
        @Override public GpuFrameLease.HandleState state() { return state; }
        @Override public boolean markImported() {
            if (state != GpuFrameLease.HandleState.EXPORTED) return false;
            state = GpuFrameLease.HandleState.IMPORTED;
            return true;
        }
        @Override public void close() { state = GpuFrameLease.HandleState.CLOSED; }
    }
}
