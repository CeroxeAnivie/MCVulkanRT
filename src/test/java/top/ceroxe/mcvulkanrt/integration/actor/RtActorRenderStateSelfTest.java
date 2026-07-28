package top.ceroxe.mcvulkanrt.integration.actor;

import com.sun.management.ThreadMXBean;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.mcvulkanrt.integration.authority.RtActorAuthorityBridgeSelfTest;

import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.joml.Matrix4f;

/** Adversarial G11 actor ownership, generation, atomicity and hot-path gate. */
public final class RtActorRenderStateSelfTest {
    private static final int ENTITY_ID = 17;
    private static final int ENTITY_TYPE = 4;
    private static final long UUID_MOST = 0x1122334455667788L;
    private static final long UUID_LEAST = 0x8877665544332211L;
    private static final long SECTION_KEY = 0x1020304050607080L;
    private static final long BLOCK_POS = 0x0102030405060708L;
    private static final int PERFORMANCE_FRAMES = 100_000;

    private RtActorRenderStateSelfTest() {
    }

    public static void main(String[] arguments) throws Exception {
        visibleStateIsGenerationStampedAndSelfContained();
        missingVisibilityDoesNotRetireMembership();
        exactRetirementAndReplacementRejectStaleState();
        blockEntityStateCarriesExplicitOffscreenPolicy();
        modelPayloadReusesAssetsAndClearsAbortDebt();
        modelAssetIdentityConflictFailsClosed();
        modelMaterialDefinitionsAreGenerationBoundAndConflictChecked();
        publishedFrameBorrowIsExactAndCannotEscape();
        emptyFramePublishesExactRemovalBoundary();
        RtActorModelCubeOracle.assertParity();
        RtActorTextureCompilerSelfTest.assertCompiler();
        RtActorMaterialCompilerSelfTest.assertCompiler();
        RtActorAuthorityBridgeSelfTest.assertBridge();
        transitionOwnershipAndFaultsFailClosed();
        concurrentColdReaderNeverObservesTornState();
        concurrentMembershipChurnNeverCorruptsLookup();
        RtActorStateJfrSelfTest.assertRecorded();
        PerformanceSample performance = performance();
        PerformanceSample modelPerformance = modelPerformance();
        System.out.printf(
                "G11_ACTOR_STATE_PASS frames=%d framesPerSecond=%d "
                        + "allocatedBytesPerFrame=%d elapsedNanos=%d "
                        + "modelFramesPerSecond=%d modelAllocatedBytesPerFrame=%d%n",
                performance.frames(), performance.framesPerSecond(),
                performance.allocatedBytesPerFrame(), performance.elapsedNanos(),
                modelPerformance.framesPerSecond(), modelPerformance.allocatedBytesPerFrame()
        );
    }

    private static void visibleStateIsGenerationStampedAndSelfContained() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        check(owner.beginFrame(), "active actor owner rejected first frame");
        publishVisible(owner, 2L, 37.0);
        check(owner.endFrame(), "complete actor frame did not publish");

        RtEntityFrameStateSnapshot snapshot = owner.entitySnapshot(ENTITY_ID);
        check(snapshot != null && snapshot.generation() == 2L && snapshot.levelEpoch() == 1L,
                "visible entity lost its membership stamp");
        check(snapshot.x() == 37.0 && snapshot.y() == 38.0 && snapshot.z() == 39.0
                        && snapshot.yaw() == 45.0f && snapshot.pitch() == -12.0f,
                "visible entity common transform was not atomically captured");
        check(snapshot.boundsMinX() == 36.5 && snapshot.boundsMaxZ() == 39.5
                        && snapshot.ageInTicks() == 37.25f
                        && snapshot.packedLight() == 0x00A000B0,
                "visible entity render payload diverged");
        RtActorGateSnapshot gate = owner.gateSnapshot();
        check(gate.framesPublished() == 1L && gate.entityVisibleUpdates() == 1L
                        && gate.activeEntityRecords() == 1 && !gate.gateFailed(),
                "valid visible entity contaminated the gate: " + gate);
    }

    private static void missingVisibilityDoesNotRetireMembership() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        check(owner.beginFrame() && owner.endFrame(), "empty visible frame was rejected");
        check(owner.entitySnapshot(ENTITY_ID) != null
                        && owner.gateSnapshot().activeEntityRecords() == 1,
                "missing visible-list entry retired entity membership");
        owner.updateEntityCommon(
                ENTITY_ID, 2L, SECTION_KEY + 1L,
                50.0, 51.0, 52.0, 90.0f, 5.0f,
                49.5, 50.5, 51.5, 50.5, 51.5, 52.5, 0x00C000D0
        );
        RtEntityFrameStateSnapshot snapshot = owner.entitySnapshot(ENTITY_ID);
        check(snapshot != null && snapshot.x() == 50.0 && snapshot.lastTickFrame() == 1L
                        && snapshot.lastVisibleFrame() == 0L,
                "offscreen tick policy failed to advance common state");
        check(owner.entityOffscreenStrategy()
                        == RtActorOffscreenStrategy.ENTITY_TICK_COMMON_STATE_REDUCED_RATE,
                "entity offscreen policy changed silently");
    }

    private static void exactRetirementAndReplacementRejectStaleState() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        owner.generationSuperseded(RtAuthorityRecordKind.ENTITY, ENTITY_ID, 1L, 1L);
        check(owner.entitySnapshot(ENTITY_ID) != null,
                "stale retirement generation removed the current record");
        owner.generationSuperseded(RtAuthorityRecordKind.ENTITY, ENTITY_ID, 1L, 2L);
        check(owner.entitySnapshot(ENTITY_ID) == null,
                "exact retirement generation did not remove actor state");

        owner.reconcileMembership(entityView(4L, RtAuthorityRecordState.ACTIVE));
        check(owner.beginFrame(), "replacement frame did not open");
        owner.updateVisibleEntity(
                ENTITY_ID, 2L, SECTION_KEY, 1.0, 2.0, 3.0,
                0.0f, 0.0f, 0.5, 1.5, 2.5, 1.5, 2.5, 3.5,
                1.0f, 0.6f, 1.8f, 1.5f, 4.0,
                0x00F000F0, 0, 0, 0, 0, 1
        );
        check(owner.endFrame(), "replacement frame did not close");
        check(owner.gateSnapshot().staleGenerationSkips() == 1L
                        && owner.entitySnapshot(ENTITY_ID).generation() == 4L,
                "old entity generation mutated replacement state");
    }

    private static void blockEntityStateCarriesExplicitOffscreenPolicy() {
        RtActorRenderStateOwner owner = activeOwner();
        RtAuthorityRecordView view = new RtAuthorityRecordView(
                RtAuthorityRecordKind.BLOCK_ENTITY, BLOCK_POS, 1L, 7L,
                RtAuthorityRecordState.ACTIVE, 3L, BLOCK_POS, 9,
                0L, 0L, false, 11L
        );
        owner.reconcileMembership(view);
        check(owner.beginFrame(), "BE frame did not open");
        owner.updateVisibleBlockEntity(
                BLOCK_POS, 7L, 123, 0x00500060, 4, 99, true
        );
        check(owner.endFrame(), "BE frame did not close");
        RtBlockEntityFrameStateSnapshot snapshot = owner.blockEntitySnapshot(BLOCK_POS);
        check(snapshot != null && snapshot.generation() == 7L
                        && snapshot.blockStateId() == 123 && snapshot.breakingProgress() == 4
                        && snapshot.globallyRendered(),
                "BE render-state payload diverged");
        check(owner.blockEntityOffscreenStrategy()
                        == RtActorOffscreenStrategy.BLOCK_ENTITY_EVICT_AND_REBUILD,
                "BE offscreen policy changed silently");
    }

    private static void transitionOwnershipAndFaultsFailClosed() throws Exception {
        RtActorRenderStateOwner pending = new RtActorRenderStateOwner();
        pending.observeLevelTransition(1L);
        check(!pending.beginFrame() && !pending.gateSnapshot().gateFailed()
                        && pending.gateSnapshot().transitionPendingSkips() == 1L,
                "pending transition was treated as renderable or as corruption");

        RtActorRenderStateOwner reentrant = activeOwner();
        check(reentrant.beginFrame() && !reentrant.beginFrame()
                        && reentrant.gateSnapshot().reentrantFrames() == 1L
                        && reentrant.gateSnapshot().gateFailed(),
                "reentrant frame did not fail closed");

        RtActorRenderStateOwner wrongThread = activeOwner();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = Thread.ofPlatform().start(() -> {
            try {
                wrongThread.beginFrame();
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        thread.join();
        if (failure.get() != null) throw new AssertionError("wrong-thread probe threw", failure.get());
        check(wrongThread.gateSnapshot().wrongThreadAccesses() == 1L
                        && wrongThread.gateSnapshot().gateFailed(),
                "wrong-thread actor access was not rejected");

        RtActorRenderStateOwner closed = activeOwner();
        closed.close();
        check(!closed.beginFrame() && closed.gateSnapshot().closed()
                        && closed.gateSnapshot().gateFailed(),
                "closed actor owner accepted a new frame");
    }

    private static void modelPayloadReusesAssetsAndClearsAbortDebt() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        RtActorModelAssetDefinition asset = modelAsset(7L, 0, 0.0f);

        check(owner.beginFrame(), "model frame did not open");
        int first = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 7L,
                1, 2, -1, 0, 0x00F000F0, 0, -1, 0, new Matrix4f(), null
        );
        check(first == 0 && owner.registerModelAsset(asset),
                "first model asset was not admitted");
        owner.captureModelPart(first, 7L, 0, new Matrix4f().translation(1.0f, 2.0f, 3.0f));
        check(owner.endFrame(), "first model frame did not publish");
        RtActorGateSnapshot firstGate = owner.gateSnapshot();
        check(firstGate.modelAssetCount() == 1 && firstGate.modelSubmissionsTotal() == 1L
                        && firstGate.modelPartsTotal() == 1L,
                "first model payload diverged: " + firstGate);

        check(owner.beginFrame(), "transform-only model frame did not open");
        int second = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 7L,
                1, 2, -1, 0, 0x00A000B0, 0, -1, 0, new Matrix4f(), null
        );
        check(second == 0 && owner.registerModelAsset(modelAsset(7L, 0, 0.0f)),
                "identical immutable asset was treated as a conflict");
        owner.captureModelPart(second, 7L, 0, new Matrix4f().translation(4.0f, 5.0f, 6.0f));
        check(owner.endFrame(), "transform-only model frame did not publish");
        RtActorGateSnapshot reused = owner.gateSnapshot();
        check(reused.modelAssetCount() == 1 && reused.modelSubmissionsTotal() == 2L
                        && reused.modelPartsTotal() == 2L && !reused.gateFailed(),
                "transform/light-only update rebuilt or failed the asset: " + reused);

        check(owner.beginFrame(), "abort model frame did not open");
        int aborted = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 7L,
                1, 2, -1, 0, 0x00F000F0, 0, -1, 0, new Matrix4f(), null
        );
        owner.captureModelPart(aborted, 7L, 0, new Matrix4f());
        owner.abortFrame();
        RtActorGateSnapshot abortedGate = owner.gateSnapshot();
        check(!abortedGate.frameOpen() && abortedGate.modelSubmissionsThisFrame() == 0
                        && abortedGate.modelPartsThisFrame() == 0
                        && abortedGate.modelAbortedSubmissions() == 1L
                        && abortedGate.modelAbortedParts() == 1L,
                "aborted actor model frame retained payload debt: " + abortedGate);
    }

    private static void modelAssetIdentityConflictFailsClosed() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        check(owner.beginFrame(), "conflict model frame did not open");
        int submission = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 9L,
                1, 2, -1, 0, 0x00F000F0, 0, -1, 0, new Matrix4f(), null
        );
        check(submission == 0 && owner.registerModelAsset(modelAsset(9L, 0, 0.0f)),
                "conflict fixture did not install its first asset");
        check(!owner.registerModelAsset(modelAsset(9L, 0, 1.0f)),
                "same asset identity accepted different geometry");
        check(owner.gateSnapshot().gateFailed()
                        && owner.gateSnapshot().firstFailureCode()
                        == RtActorFailureCode.ASSET_IDENTITY_CONFLICT,
                "asset identity conflict did not fail closed");
        owner.abortFrame();
    }

    private static void modelMaterialDefinitionsAreGenerationBoundAndConflictChecked() {
        RtActorRenderStateOwner owner = activeOwner();
        check(owner.beginFrame(), "material definition frame did not open");
        RtActorRenderTypeDefinition renderType = renderType(11L, 0, "entity-cutout");
        RtActorSpriteDefinition sprite = new RtActorSpriteDefinition(
                11L, 0, "minecraft:textures/atlas/items.png",
                "minecraft:item/diamond", 16, 16, 1, false, 0
        );
        check(owner.registerRenderType(renderType) && owner.registerSprite(sprite),
                "first actor material definitions were rejected");
        check(owner.registerRenderType(renderType) && owner.registerSprite(sprite),
                "identical actor material definitions were not idempotent");
        RtActorGateSnapshot snapshot = owner.gateSnapshot();
        check(snapshot.modelMaterialResourceGeneration() == 11L
                        && snapshot.modelRenderTypeCount() == 1
                        && snapshot.modelSpriteCount() == 1
                        && snapshot.modelMaterialRetainedBytes() > 0L,
                "material catalog observability diverged: " + snapshot);
        owner.abortFrame();

        RtActorRenderStateOwner conflict = activeOwner();
        check(conflict.beginFrame(), "material conflict frame did not open");
        check(conflict.registerRenderType(renderType(11L, 0, "first")),
                "material conflict fixture did not install first definition");
        check(!conflict.registerRenderType(renderType(11L, 0, "replacement"))
                        && conflict.gateSnapshot().firstFailureCode()
                        == RtActorFailureCode.ASSET_IDENTITY_CONFLICT,
                "same render-type identity accepted a different definition");
        conflict.abortFrame();

        check(RtActorBlendMode.classify(java.util.Optional.empty()) == RtActorBlendMode.OPAQUE
                        && RtActorBlendMode.classify(java.util.Optional.of(
                        com.mojang.blaze3d.pipeline.BlendFunction.TRANSLUCENT
                )) == RtActorBlendMode.TRANSLUCENT
                        && RtActorBlendMode.classify(java.util.Optional.of(
                        com.mojang.blaze3d.pipeline.BlendFunction.ADDITIVE
                )) == RtActorBlendMode.ADDITIVE,
                "vanilla blend equations collapsed to the wrong material class");
    }

    private static RtActorRenderTypeDefinition renderType(
            long generation, int id, String name
    ) {
        return new RtActorRenderTypeDefinition(
                generation, id, name, "minecraft:test", "minecraft:test.png",
                RtActorBlendMode.OPAQUE, RtActorSamplerDefinition.SOURCE_DEFAULT,
                0.1F, false, false, true, true, false,
                false, false, false, 1,
                true, true, 0, 15, 0.0f, 0.0f,
                1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f
        );
    }

    private static void publishedFrameBorrowIsExactAndCannotEscape() {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        AtomicReference<RtActorPublishedFrame> escaped = new AtomicReference<>();
        owner.installFrameSink(frame -> {
            check(frame.frameSequence() == 1L && frame.resourceGeneration() == 13L
                            && frame.environmentRevision() == 41L
                            && frame.environmentLevelEpoch() == 1L
                            && frame.cameraX() == 101.0 && frame.cameraY() == 65.0
                            && frame.cameraZ() == -27.0
                            && frame.submissionCount() == 1 && frame.partCount() == 1,
                    "published actor frame identity diverged");
            check(frame.ownerKind(0) == RtActorModelOwnerKind.ENTITY
                            && frame.ownerKey(0) == ENTITY_ID
                            && frame.ownerGeneration(0) == 2L
                            && frame.renderType(0).equals(renderType(13L, 0, "borrow"))
                            && frame.sprite(0) == null
                            && frame.asset(0) != null
                            && frame.partSubmission(0) == 0
                            && frame.partAssetId(0) == 0
                            && frame.rootTransformElement(0, 12) == 9.0f
                            && frame.partTransformElement(0, 12) == 3.0f,
                    "published actor frame payload diverged");
            escaped.set(frame);
            return true;
        });
        check(owner.beginFrame(), "published-frame fixture did not open");
        check(owner.bindFrameResourceGeneration(13L)
                        && owner.bindFrameEnvironment(41L, 1L, 101.0, 65.0, -27.0),
                "published-frame causality could not be bound");
        check(owner.registerRenderType(renderType(13L, 0, "borrow")),
                "published-frame render type was rejected");
        int submission = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 13L,
                1, 0, -1, 0, 0x00F000F0, 0, -1, 0,
                new Matrix4f().translation(9.0f, 8.0f, 7.0f), null
        );
        check(owner.registerModelAsset(modelAsset(13L, 0, 0.0f)),
                "published-frame asset was rejected");
        owner.captureModelPart(submission, 13L, 0, new Matrix4f().translation(3.0f, 4.0f, 5.0f));
        check(owner.endFrame() && owner.gateSnapshot().modelFramesOffered() == 1L
                        && owner.gateSnapshot().modelFrameBackpressure() == 0L,
                "published-frame handoff did not close exactly once");
        expectFailure(() -> escaped.get().submissionCount());
    }

    private static void emptyFramePublishesExactRemovalBoundary() {
        RtActorRenderStateOwner owner = activeOwner();
        long[] observed = new long[4];
        owner.installFrameSink(frame -> {
            observed[0] = frame.frameSequence();
            observed[1] = frame.resourceGeneration();
            observed[2] = frame.environmentRevision();
            observed[3] = frame.submissionCount();
            return true;
        });
        check(owner.beginFrame()
                        && owner.bindFrameResourceGeneration(17L)
                        && owner.bindFrameEnvironment(53L, 1L, 4.0, 5.0, 6.0)
                        && owner.endFrame(),
                "empty actor removal frame was rejected");
        check(observed[0] == 1L && observed[1] == 17L && observed[2] == 53L
                        && observed[3] == 0L
                        && owner.gateSnapshot().modelFramesOffered() == 1L,
                "empty actor frame was not published as an exact removal boundary");
    }

    private static void expectFailure(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException expected) {
            return;
        }
        throw new AssertionError("expected operation to fail");
    }

    private static RtActorModelAssetDefinition modelAsset(
            long generation,
            int assetId,
            float xOffset
    ) {
        return new RtActorModelAssetDefinition(
                generation, assetId,
                new float[]{xOffset, 0.0f, 0.0f, xOffset + 1.0f, 0.0f, 0.0f,
                        xOffset, 1.0f, 0.0f},
                new float[]{0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f},
                new float[]{0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                        0.0f, 0.0f, 1.0f},
                new int[]{0, 1, 2}
        );
    }

    private static void concurrentColdReaderNeverObservesTornState() throws Exception {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread reader = Thread.ofPlatform().start(() -> {
            try {
                while (!done.get()) {
                    RtEntityFrameStateSnapshot snapshot = owner.entitySnapshot(ENTITY_ID);
                    if (snapshot == null || snapshot.revision() <= 1L) continue;
                    check(snapshot.y() == snapshot.x() + 1.0
                                    && snapshot.z() == snapshot.x() + 2.0,
                            "cold reader observed torn actor coordinates");
                    check(snapshot.boundsMinX() == snapshot.x() - 0.5
                                    && snapshot.boundsMaxZ() == snapshot.z() + 0.5,
                            "cold reader observed torn actor bounds");
                }
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        for (int frame = 0; frame < 20_000; frame++) {
            check(owner.beginFrame(), "publisher frame rejected");
            publishVisible(owner, 2L, frame);
            check(owner.endFrame(), "publisher frame failed");
        }
        done.set(true);
        reader.join();
        if (failure.get() != null) throw new AssertionError("concurrent reader failed", failure.get());
        check(!owner.gateSnapshot().gateFailed(), "concurrent actor publication failed");
    }

    private static void concurrentMembershipChurnNeverCorruptsLookup() throws Exception {
        RtActorRenderStateOwner owner = activeOwner();
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread reader = Thread.ofPlatform().start(() -> {
            try {
                while (!done.get()) {
                    RtEntityFrameStateSnapshot entity = owner.entitySnapshot(ENTITY_ID);
                    if (entity != null) {
                        check(entity.entityId() == ENTITY_ID && entity.generation() > 0L,
                                "entity lookup published a corrupt identity");
                    }
                    RtBlockEntityFrameStateSnapshot blockEntity =
                            owner.blockEntitySnapshot(BLOCK_POS);
                    if (blockEntity != null) {
                        check(blockEntity.blockPos() == BLOCK_POS
                                        && blockEntity.generation() > 0L,
                                "BE lookup published a corrupt identity");
                    }
                }
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        for (long generation = 1L; generation <= 20_000L; generation++) {
            owner.reconcileMembership(entityView(generation, RtAuthorityRecordState.ACTIVE));
            owner.reconcileMembership(new RtAuthorityRecordView(
                    RtAuthorityRecordKind.BLOCK_ENTITY, BLOCK_POS, 1L, generation,
                    RtAuthorityRecordState.ACTIVE, 3L, BLOCK_POS, 9,
                    0L, 0L, false, generation
            ));
            owner.generationSuperseded(
                    RtAuthorityRecordKind.ENTITY, ENTITY_ID, 1L, generation
            );
            owner.generationSuperseded(
                    RtAuthorityRecordKind.BLOCK_ENTITY, BLOCK_POS, 1L, generation
            );
        }
        done.set(true);
        reader.join();
        if (failure.get() != null) {
            throw new AssertionError("concurrent membership lookup failed", failure.get());
        }
        check(owner.gateSnapshot().activeEntityRecords() == 0
                        && owner.gateSnapshot().activeBlockEntityRecords() == 0,
                "membership churn retained actor records");
    }

    private static PerformanceSample performance() {
        performance(10_000, 0L, Long.MAX_VALUE);
        return performance(PERFORMANCE_FRAMES, 1_000_000L, 0L);
    }

    private static PerformanceSample modelPerformance() {
        modelPerformance(10_000, 0L, Long.MAX_VALUE);
        return modelPerformance(PERFORMANCE_FRAMES, 500_000L, 0L);
    }

    private static PerformanceSample modelPerformance(
            int frames,
            long minimumFramesPerSecond,
            long maximumAllocatedBytesPerFrame
    ) {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        Matrix4f transform = new Matrix4f().translation(1.0f, 2.0f, 3.0f);
        check(owner.beginFrame(), "model performance warmup frame rejected");
        int first = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, ENTITY_ID, 7L,
                1, 2, -1, 0, 0x00F000F0, 0, -1, 0, transform, null
        );
        check(first == 0 && owner.registerModelAsset(modelAsset(7L, 0, 0.0f)),
                "model performance asset fixture failed");
        owner.captureModelPart(first, 7L, 0, transform);
        check(owner.endFrame(), "model performance warmup frame did not publish");

        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
            if (!owner.beginFrame()) throw new AssertionError("model performance frame rejected");
            int submission = owner.beginModelSubmission(
                    RtActorModelOwnerKind.ENTITY, ENTITY_ID, 7L,
                    1, 2, -1, 0, 0x00F000F0, 0, -1, 0, transform, null
            );
            if (submission != 0) throw new AssertionError("model submission identity diverged");
            owner.captureModelPart(submission, 7L, 0, transform);
            if (!owner.endFrame()) throw new AssertionError("model performance frame failed");
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedBytesPerFrame = allocated / frames;
        RtActorGateSnapshot gate = owner.gateSnapshot();
        check(framesPerSecond >= minimumFramesPerSecond,
                "G11 actor model throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedBytesPerFrame <= maximumAllocatedBytesPerFrame,
                "G11 actor model allocation above gate: " + allocatedBytesPerFrame);
        check(!gate.gateFailed() && gate.modelAssetCount() == 1
                        && gate.modelSubmissionsTotal() == frames + 1L
                        && gate.modelPartsTotal() == frames + 1L
                        && gate.modelSubmissionPageAllocations() == 1
                        && gate.modelPartPageAllocations() == 1,
                "G11 model performance run rebuilt assets or leaked debt: " + gate);
        return new PerformanceSample(frames, elapsed, framesPerSecond, allocatedBytesPerFrame);
    }

    private static PerformanceSample performance(
            int frames,
            long minimumFramesPerSecond,
            long maximumAllocatedBytesPerFrame
    ) {
        RtActorRenderStateOwner owner = activeOwner();
        owner.reconcileMembership(entityView(2L, RtAuthorityRecordState.ACTIVE));
        ThreadMXBean allocation = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocation == null ? 0L : allocation.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        for (int frame = 0; frame < frames; frame++) {
            if (!owner.beginFrame()) throw new AssertionError("performance frame rejected");
            publishVisible(owner, 2L, frame);
            if (!owner.endFrame()) throw new AssertionError("performance frame failed");
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(threadId) - allocatedBefore;
        long framesPerSecond = frames * 1_000_000_000L / elapsed;
        long allocatedBytesPerFrame = allocated / frames;
        RtActorGateSnapshot gate = owner.gateSnapshot();
        check(framesPerSecond >= minimumFramesPerSecond,
                "G11 actor throughput below gate: " + framesPerSecond);
        check(allocation == null || allocatedBytesPerFrame <= maximumAllocatedBytesPerFrame,
                "G11 actor allocation above gate: " + allocatedBytesPerFrame);
        check(!gate.gateFailed() && gate.framesPublished() == frames
                        && gate.entityVisibleUpdates() == frames && !gate.frameOpen(),
                "G11 actor performance run leaked debt or failed: " + gate);
        return new PerformanceSample(frames, elapsed, framesPerSecond, allocatedBytesPerFrame);
    }

    private static RtActorRenderStateOwner activeOwner() {
        RtActorRenderStateOwner owner = new RtActorRenderStateOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        return owner;
    }

    private static RtAuthorityRecordView entityView(
            long generation,
            RtAuthorityRecordState state
    ) {
        return new RtAuthorityRecordView(
                RtAuthorityRecordKind.ENTITY, ENTITY_ID, 1L, generation, state,
                0L, SECTION_KEY, ENTITY_TYPE, UUID_MOST, UUID_LEAST, false, generation
        );
    }

    private static void publishVisible(
            RtActorRenderStateOwner owner,
            long generation,
            double marker
    ) {
        owner.updateVisibleEntity(
                ENTITY_ID, generation, SECTION_KEY,
                marker, marker + 1.0, marker + 2.0,
                45.0f, -12.0f,
                marker - 0.5, marker + 0.5, marker + 1.5,
                marker + 0.5, marker + 1.5, marker + 2.5,
                (float) marker + 0.25f, 0.6f, 1.8f, 1.5f,
                marker * marker, 0x00A000B0, 0x00ffffff,
                7, 1, 3, 42
        );
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation)
                || !allocation.isThreadAllocatedMemorySupported()) return null;
        if (!allocation.isThreadAllocatedMemoryEnabled()) {
            allocation.setThreadAllocatedMemoryEnabled(true);
        }
        return allocation;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            long frames,
            long elapsedNanos,
            long framesPerSecond,
            long allocatedBytesPerFrame
    ) {
    }
}
