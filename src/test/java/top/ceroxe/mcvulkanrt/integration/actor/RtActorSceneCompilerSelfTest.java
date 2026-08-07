package top.ceroxe.mcvulkanrt.integration.actor;

import com.sun.management.ThreadMXBean;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
import top.ceroxe.rt.renderer.api.CardinalLightingState;
import top.ceroxe.rt.renderer.api.DirectionalDiffuseState;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;

import java.nio.FloatBuffer;
import java.lang.management.ManagementFactory;

/** CPU oracle and lifecycle/adversarial gate for the G11 actor scene compiler. */
public final class RtActorSceneCompilerSelfTest {
    private static final int ENTITY_ID = 77;
    private static final long OWNER_KEY = ENTITY_ID;
    private static final long SECTION_KEY = 13L;
    private static final long RESOURCE_GENERATION = 5L;

    private RtActorSceneCompilerSelfTest() {
    }

    public static void main(String[] args) {
        long semanticLookupsPerSecond = renderTypeSemanticIdentityIsBounded();
        long maskChurnPerSecond = objectMaskOwnershipSurvivesLongChurn();
        exactPoseInstanceAndRemovalOracle();
        UvPerformance uvPerformance = uvTransformIsInstanceOnlyOracle();
        OutlinePerformance outlinePerformance = outlineIsInstanceOnlyOracle();
        directionalLightingOracleRejectsDominantAxisApproximation();
        directionalAndSpecialPassesFailClosed();
        dimensionLightingTransitionIsInstanceOnly();
        preparedBatchIsRetriedVerbatim();
        long snapshotsPerSecond = snapshotPerformance();
        Performance performance = unchangedPerformance();
        System.out.printf(
                "G11_ACTOR_SCENE_COMPILER_PASS unchangedFramesPerSecond=%d "
                        + "unchangedAllocatedBytesPerFrame=%d snapshotsPerSecond=%d "
                        + "semanticLookupsPerSecond=%d uvFramesPerSecond=%d "
                        + "outlineFramesPerSecond=%d maskChurnPerSecond=%d%n",
                performance.framesPerSecond(), performance.allocatedBytesPerFrame(),
                snapshotsPerSecond, semanticLookupsPerSecond, uvPerformance.framesPerSecond(),
                outlinePerformance.framesPerSecond(), maskChurnPerSecond
        );
    }

    private static long objectMaskOwnershipSurvivesLongChurn() {
        RtActorObjectMaskLedger ledger = new RtActorObjectMaskLedger();
        int sharedA = ledger.acquire(RtActorModelOwnerKind.ENTITY, 1L, 1L);
        int sharedB = ledger.acquire(RtActorModelOwnerKind.ENTITY, 1L, 1L);
        int distinct = ledger.acquire(RtActorModelOwnerKind.BLOCK_ENTITY, 1L, 1L);
        check(sharedA == sharedB && distinct != sharedA && ledger.activeOwners() == 2,
                "object-mask ledger aliased owners or split one owner generation");
        ledger.release(RtActorModelOwnerKind.ENTITY, 1L, 1L, sharedA);
        check(ledger.activeOwners() == 2,
                "object mask was recycled before its last identity retired");
        ledger.release(RtActorModelOwnerKind.ENTITY, 1L, 1L, sharedA);
        ledger.release(RtActorModelOwnerKind.BLOCK_ENTITY, 1L, 1L, distinct);
        check(ledger.activeOwners() == 0, "object-mask ledger retained accepted ownership");

        int owners = 200_000;
        long started = System.nanoTime();
        for (int owner = 0; owner < owners; owner++) {
            long ownerKey = Integer.toUnsignedLong(owner + 10);
            long generation = owner + 2L;
            int mask = ledger.acquire(RtActorModelOwnerKind.ENTITY, ownerKey, generation);
            check(mask != 0, "object-mask ledger issued the disabled mask");
            ledger.release(RtActorModelOwnerKind.ENTITY, ownerKey, generation, mask);
        }
        long elapsed = System.nanoTime() - started;
        check(ledger.activeOwners() == 0,
                "long owner-generation churn retained object-mask ownership");
        long churnPerSecond = owners * 1_000_000_000L / elapsed;
        check(churnPerSecond >= 100_000L,
                "object-mask churn throughput regressed: " + churnPerSecond);
        return churnPerSecond;
    }

    private static long renderTypeSemanticIdentityIsBounded() {
        RtActorRenderTypeSemanticTable table = new RtActorRenderTypeSemanticTable();
        Object pipeline = new Object();
        Object texture = new String("minecraft:dynamic");
        table.insert(
                "energy_swirl", pipeline, texture,
                false, -1, -1, -1, -1, 0, true, true, 1, 7
        );
        check(table.find(
                "energy_swirl", pipeline, texture,
                false, -1, -1, -1, -1, 0, true, true, 1
        ) == 7,
                "canonical render-type identity was not found");
        check(table.find(
                "energy_swirl", pipeline, texture,
                false, -1, -1, -1, -1, 0, true, false, 1
        ) == -1,
                "different render-type semantics aliased");
        ThreadMXBean allocation = allocationBean();
        long thread = Thread.currentThread().threadId();
        for (int warmup = 0; warmup < 20_000; warmup++) {
            table.find(
                    "energy_swirl", pipeline, texture,
                    false, -1, -1, -1, -1, 0, true, true, 1
            );
        }
        long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(thread);
        long started = System.nanoTime();
        int lookups = 1_000_000;
        for (int lookup = 0; lookup < lookups; lookup++) {
            if (table.find(
                    "energy_swirl", pipeline, texture,
                    false, -1, -1, -1, -1, 0, true, true, 1
            ) != 7) {
                throw new AssertionError("canonical render-type identity changed during stress");
            }
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocation == null ? 0L
                : allocation.getThreadAllocatedBytes(thread) - before;
        check(table.size() == 1, "dynamic render-type cardinality grew during lookup stress");
        long allocatedBytesPerLookup = allocated / lookups;
        check(allocation == null || allocatedBytesPerLookup == 0L,
                "canonical render-type lookup allocated per operation: "
                        + allocatedBytesPerLookup);
        long lookupsPerSecond = lookups * 1_000_000_000L / elapsed;
        check(lookupsPerSecond >= 1_000_000L,
                "canonical render-type lookup throughput regressed: " + lookupsPerSecond);
        return lookupsPerSecond;
    }

    /** Guards the diagnostic façade against accidentally scanning the fixed 131,072-slot table. */
    private static long snapshotPerformance() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        Matrix4f transform = new Matrix4f();
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            check(publishRaw(owner, 1L, transform, transform, 0x00F000F0,
                    renderType(0, true, false), modelAsset(), 0, null),
                    "actor snapshot performance seed was rejected");
            check(compiler.acceptPrepared(1L),
                    "actor snapshot performance seed was not accepted");
            for (int sample = 0; sample < 10_000; sample++) compiler.snapshot();
            int samples = 50_000;
            long started = System.nanoTime();
            for (int sample = 0; sample < samples; sample++) {
                if (compiler.snapshot().activeIdentityCount() != 1) {
                    throw new AssertionError("actor snapshot lost its accepted identity count");
                }
            }
            long elapsed = System.nanoTime() - started;
            long snapshotsPerSecond = samples * 1_000_000_000L / elapsed;
            check(snapshotsPerSecond >= 20_000L,
                    "actor diagnostic snapshot regressed toward table-scan cost: "
                            + snapshotsPerSecond);
            return snapshotsPerSecond;
        }
    }

    private static void preparedBatchIsRetriedVerbatim() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            Matrix4f root = new Matrix4f();
            check(publishRaw(owner, 1L, root, root, 0x00F000F0,
                    renderType(0, true, false), modelAsset(), 0, null),
                    "initial immutable actor batch was rejected");
            RtActorSceneDelta prepared = compiler.preparedDelta();
            publishRaw(owner, 2L, root, root, 0x00F000F0,
                    null, null, 0, null);
            check(compiler.lastStatus() == RtActorSceneCompilerStatus.PENDING_ACCEPTANCE
                            && compiler.preparedDelta() == prepared,
                    "actor backpressure rebuilt or replaced the immutable prepared batch");
            check(compiler.acceptPrepared(1L), "verbatim actor batch could not be accepted");
        }
    }

    private static Performance unchangedPerformance() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        Matrix4f root = new Matrix4f().translation(2.0F, 3.0F, 4.0F);
        Matrix4f part = new Matrix4f(root).translate(0.25F, 0.5F, 0.75F);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            check(publishRaw(owner, 1L, root, part, 0x00F000F0,
                    renderType(0, true, false), modelAsset(), 0, null),
                    "actor performance seed was rejected");
            check(compiler.acceptPrepared(1L), "actor performance seed was not accepted");
            for (int frame = 0; frame < 20_000; frame++) {
                check(publishRaw(owner, frame + 2L, root, part, 0x00F000F0,
                        null, null, 0, null), "actor unchanged warmup failed");
            }
            ThreadMXBean allocation = allocationBean();
            long thread = Thread.currentThread().threadId();
            long before = allocation == null ? 0L : allocation.getThreadAllocatedBytes(thread);
            long started = System.nanoTime();
            int frames = 500_000;
            for (int frame = 0; frame < frames; frame++) {
                check(publishRaw(owner, frame + 20_002L, root, part, 0x00F000F0,
                        null, null, 0, null), "actor unchanged performance frame failed");
            }
            long elapsed = System.nanoTime() - started;
            long allocated = allocation == null ? 0L
                    : allocation.getThreadAllocatedBytes(thread) - before;
            long framesPerSecond = frames * 1_000_000_000L / elapsed;
            long bytesPerFrame = allocated / frames;
            check(framesPerSecond >= 500_000L,
                    "actor unchanged compiler throughput below gate: " + framesPerSecond);
            check(allocation == null || bytesPerFrame == 0L,
                    "actor unchanged compiler allocated per frame: " + bytesPerFrame);
            RtActorSceneCompilerSnapshot snapshot = compiler.snapshot();
            check(snapshot.meshUpserts() == 1L && snapshot.instanceUpserts() == 1L
                            && snapshot.framesUnchanged() == 520_000L,
                    "unchanged actor frames amplified mesh/instance writes: " + snapshot);
            return new Performance(framesPerSecond, bytesPerFrame);
        }
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation) || !allocation.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
        return allocation;
    }

    private record Performance(long framesPerSecond, long allocatedBytesPerFrame) {
    }

    private record UvPerformance(long framesPerSecond) {
    }

    private record OutlinePerformance(long framesPerSecond) {
    }

    private static UvPerformance uvTransformIsInstanceOnlyOracle() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        Matrix4f root = new Matrix4f().translation(2.0F, 3.0F, 4.0F);
        Matrix4f part = new Matrix4f(root).translate(0.25F, 0.5F, 0.75F);
        Matrix4f uvA = new Matrix4f().m00(2.0F).m11(3.0F).m30(0.25F).m31(0.5F);
        Matrix4f uvB = new Matrix4f().m00(2.0F).m11(3.0F).m30(0.75F).m31(0.125F);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            check(publishRawWithUv(
                    owner, 1L, root, part, uvA, 0x00F000F0,
                    renderType(0, true, true), modelAsset(), 0, null
            ), "dynamic UV seed was rejected");
            RtActorSceneDelta seed = compiler.preparedDelta();
            check(seed != null && seed.meshCount() == 1 && seed.instanceCount() == 1,
                    "dynamic UV seed did not close its dependency set");
            assertSourceUvs(seed.mesh(0));
            near(seed.instance(0).renderState().uvTransform().transformU(1.0F, 0.0F),
                    2.25F, "instance UV seed U");
            near(seed.instance(0).renderState().uvTransform().transformV(0.0F, 1.0F),
                    3.5F, "instance UV seed V");
            check(compiler.acceptPrepared(1L), "dynamic UV seed was not accepted");

            check(publishRawWithUv(
                    owner, 2L, root, part, uvB, 0x00F000F0,
                    null, null, 0, null
            ), "UV-only actor update was rejected");
            RtActorSceneDelta changed = compiler.preparedDelta();
            check(changed != null && changed.meshCount() == 0
                            && changed.materialCount() == 0 && changed.instanceCount() == 1,
                    "UV-only actor update amplified into mesh/material writes");
            near(changed.instance(0).renderState().uvTransform().transformU(1.0F, 0.0F),
                    2.75F, "instance UV update U");
            check(compiler.acceptPrepared(2L), "UV-only actor update was not accepted");

            int frames = 50_000;
            long started = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                Matrix4f uv = (frame & 1) == 0 ? uvA : uvB;
                long revision = frame + 3L;
                check(publishRawWithUv(
                        owner, revision, root, part, uv, 0x00F000F0,
                        null, null, 0, null
                ), "dynamic UV stress frame was rejected");
                check(compiler.preparedDelta().meshCount() == 0
                                && compiler.preparedDelta().instanceCount() == 1,
                        "dynamic UV stress rebuilt mesh/BLAS input");
                check(compiler.acceptPrepared(revision),
                        "dynamic UV stress frame was not accepted");
            }
            long elapsed = System.nanoTime() - started;
            long framesPerSecond = frames * 1_000_000_000L / elapsed;
            RtActorSceneCompilerSnapshot snapshot = compiler.snapshot();
            check(snapshot.meshUpserts() == 1L
                            && snapshot.instanceUpserts() == frames + 2L
                            && snapshot.uvOnlyUpdates() == frames + 1L,
                    "dynamic UV stress amplified scene ownership: " + snapshot);
            check(framesPerSecond >= 20_000L,
                    "dynamic UV instance-update throughput regressed: " + framesPerSecond);
            return new UvPerformance(framesPerSecond);
        }
    }

    private static OutlinePerformance outlineIsInstanceOnlyOracle() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        Matrix4f root = new Matrix4f().translation(3.0F, 4.0F, 5.0F);
        Matrix4f part = new Matrix4f(root).translate(0.5F, 0.25F, 0.75F);
        int colorA = 0xff3366cc;
        int colorB = 0xffaa5500;
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            check(publishOutlinedPair(
                    owner, 1L, root, part, colorA,
                    renderType(0, true, false), modelAsset()
            ), "outlined actor seed was rejected");
            RtActorSceneDelta seed = compiler.preparedDelta();
            check(seed != null && seed.meshCount() == 2 && seed.instanceCount() == 2,
                    "outlined actor seed did not retain both ordinary layers");
            int firstMask = seed.instance(0).renderState().objectMask();
            check(firstMask != 0
                            && seed.instance(1).renderState().objectMask() == firstMask,
                    "one actor generation received internal outline seams");
            check(seed.instance(0).renderState().outline().enabled()
                            && seed.instance(0).renderState().outline().colorRgba8()
                            == 0xffcc6633
                            && seed.instance(0).renderState().outline().widthPixels() == 1.0F,
                    "Minecraft ARGB outline did not map exactly to Provider RGBA8");
            check(compiler.acceptPrepared(1L), "outlined actor seed was not accepted");

            check(publishOutlinedPair(owner, 2L, root, part, colorB, null, null),
                    "outline-color-only update was rejected");
            RtActorSceneDelta recolored = compiler.preparedDelta();
            check(recolored.meshCount() == 0 && recolored.materialCount() == 0
                            && recolored.instanceCount() == 2,
                    "outline-color-only update amplified into mesh/material writes");
            check(recolored.instance(0).renderState().objectMask() == firstMask,
                    "outline-color update changed stable object identity");
            check(compiler.acceptPrepared(2L), "outline color update was not accepted");

            int frames = 20_000;
            long started = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                int color = (frame & 1) == 0 ? colorA : colorB;
                long revision = frame + 3L;
                check(publishOutlinedPair(owner, revision, root, part, color, null, null),
                        "outline stress frame was rejected");
                check(compiler.preparedDelta().meshCount() == 0
                                && compiler.preparedDelta().instanceCount() == 2,
                        "outline stress rebuilt mesh/BLAS input");
                check(compiler.acceptPrepared(revision),
                        "outline stress frame was not accepted");
            }
            long elapsed = System.nanoTime() - started;
            long disableRevision = frames + 3L;
            check(publishOutlinedPair(owner, disableRevision, root, part, 0, null, null),
                    "outline disable update was rejected");
            RtActorSceneDelta disabled = compiler.preparedDelta();
            check(disabled.meshCount() == 0 && disabled.instanceCount() == 2
                            && !disabled.instance(0).renderState().outline().enabled()
                            && disabled.instance(0).renderState().objectMask() == 0,
                    "outline disable retained stale instance state");
            check(compiler.acceptPrepared(disableRevision),
                    "outline disable update was not accepted");
            RtActorSceneCompilerSnapshot snapshot = compiler.snapshot();
            check(snapshot.meshUpserts() == 2L
                            && snapshot.instanceUpserts() == frames * 2L + 6L
                            && snapshot.outlineOnlyUpdates() == frames * 2L + 4L
                            && snapshot.retainedObjectMaskOwnerCount() == 1,
                    "outline stress amplified scene ownership: " + snapshot);

            check(compiler.retireOwner(RtActorModelOwnerKind.ENTITY, OWNER_KEY, 2L),
                    "outlined owner retirement was not queued");
            publishEmpty(owner, disableRevision + 1L);
            check(compiler.preparedDelta().removedInstanceCount() == 2
                            && compiler.acceptPrepared(disableRevision + 1L)
                            && compiler.snapshot().retainedObjectMaskOwnerCount() == 0,
                    "accepted outline retirement retained mask ownership");
            long framesPerSecond = frames * 1_000_000_000L / elapsed;
            check(framesPerSecond >= 20_000L,
                    "outline instance-update throughput regressed: " + framesPerSecond);
            return new OutlinePerformance(framesPerSecond);
        }
    }

    private static void exactPoseInstanceAndRemovalOracle() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            RtActorRenderTypeDefinition supported = renderType(0, true, false);
            RtActorModelAssetDefinition asset = modelAsset();
            Matrix4f localPose = new Matrix4f().translation(2.0F, 3.0F, 4.0F)
                    .scale(2.0F, 1.0F, 0.5F);
            Matrix4f root = new Matrix4f().translation(10.0F, 20.0F, 30.0F)
                    .rotateY(0.35F);
            publish(owner, 11L, 100.0, 50.0, -25.0, root,
                    new Matrix4f(root).mul(localPose), 0x00F000F0, supported, asset);
            RtActorSceneCompileResult first = compiler.lastResult();
            check(first.status() == RtActorSceneCompilerStatus.READY, "first actor delta not ready");
            RtActorSceneDelta firstDelta = first.delta();
            check(firstDelta.meshCount() == 1 && firstDelta.instanceCount() == 1
                            && firstDelta.materialCount() == 1,
                    "first actor dependency closure diverged");
            assertMesh(firstDelta.mesh(0));
            SceneInstance firstInstance = firstDelta.instance(0);
            near(firstInstance.transform().element(3), 110.0F, "world root x");
            near(firstInstance.transform().element(7), 70.0F, "world root y");
            near(firstInstance.transform().element(11), 5.0F, "world root z");
            check(compiler.acceptPrepared(11L), "first actor delta was not accepted");

            // Changing only the camera-relative root must preserve the local mesh exactly.
            Matrix4f movedRoot = new Matrix4f().translation(14.0F, 21.0F, 27.0F)
                    .rotateY(-0.7F);
            publish(owner, 12L, 100.0, 50.0, -25.0, movedRoot,
                    new Matrix4f(movedRoot).mul(localPose), 0x00F000F0, null, null);
            RtActorSceneDelta moved = compiler.lastResult().delta();
            check(moved.meshCount() == 0 && moved.instanceCount() == 1,
                    "root-only actor motion rewrote mesh/BLAS input");
            check(compiler.acceptPrepared(12L), "root-only delta was not accepted");

            publish(owner, 13L, 100.0, 50.0, -25.0, movedRoot,
                    new Matrix4f(movedRoot).mul(localPose), 0x00A000B0, null, null);
            RtActorSceneDelta relit = compiler.lastResult().delta();
            check(relit.meshCount() == 0 && relit.instanceCount() == 1
                            && relit.instance(0).packedLight() == 0x00A000B0,
                    "packed-light-only actor update rewrote mesh or lost light");
            check(compiler.acceptPrepared(13L), "light-only delta was not accepted");

            // A visibility miss is not a tracking retirement.
            publishEmpty(owner, 14L);
            RtActorSceneCompileResult invisible = compiler.lastResult();
            check(invisible.status() == RtActorSceneCompilerStatus.NO_CHANGES
                            && invisible.delta().removedInstanceCount() == 0
                            && compiler.snapshot().activeIdentityCount() == 1,
                    "visible-list absence incorrectly removed a tracked actor");

            Matrix4f changedLocalPose = new Matrix4f().translation(3.0F, 3.0F, 4.0F)
                    .scale(2.0F, 1.0F, 0.5F);
            publish(owner, 15L, 100.0, 50.0, -25.0, movedRoot,
                    new Matrix4f(movedRoot).mul(changedLocalPose), 0x00A000B0, null, null);
            RtActorSceneDelta posed = compiler.lastResult().delta();
            check(posed.meshCount() == 1 && posed.instanceCount() == 1,
                    "local pose change did not rewrite its exact mesh generation");
            check(compiler.acceptPrepared(15L), "pose delta was not accepted");

            check(compiler.retireOwner(RtActorModelOwnerKind.ENTITY, OWNER_KEY, 2L),
                    "actor retirement was not queued");
            publishEmpty(owner, 16L);
            RtActorSceneDelta removed = compiler.lastResult().delta();
            check(removed.removedMeshCount() == 1 && removed.removedInstanceCount() == 1
                            && compiler.snapshot().activeIdentityCount() == 1,
                    "retirement was not frozen until transaction acceptance");
            check(compiler.acceptPrepared(16L)
                            && compiler.snapshot().activeIdentityCount() == 0,
                    "accepted retirement retained actor scene ownership debt");

            owner.generationSuperseded(
                    RtAuthorityRecordKind.ENTITY, OWNER_KEY, 1L, 2L
            );
            owner.reconcileMembership(entityView(3L, RtAuthorityRecordState.ACTIVE));
            publish(owner, 17L, 100.0, 50.0, -25.0, root,
                    new Matrix4f(root).mul(localPose), 0x00F000F0, null, null);
            check(compiler.lastResult().status() == RtActorSceneCompilerStatus.READY
                            && compiler.lastResult().delta().meshCount() == 1,
                    "replacement owner generation inherited stale actor state");
            check(compiler.acceptPrepared(17L), "replacement actor was not accepted");
            RtActorSceneCompilerSnapshot snapshot = compiler.snapshot();
            check(snapshot.meshUpserts() == 3 && snapshot.instanceUpserts() == 5
                            && snapshot.transformOnlyUpdates() == 1
                            && snapshot.lightOnlyUpdates() == 1
                            && snapshot.uvOnlyUpdates() == 0
                            && snapshot.meshRemovals() == 1
                            && snapshot.instanceRemovals() == 1
                            && !snapshot.preparedBatch(),
                    "actor scene observability diverged: " + snapshot);
            check(snapshot.activeIdentityCount() == 1
                            && compiler.resetAfterAcceptedSceneReset(RESOURCE_GENERATION)
                            && compiler.snapshot().identityCount() == 0
                            && compiler.snapshot().activeIdentityCount() == 0
                            && compiler.snapshot().pendingRetirements() == 0,
                    "accepted reset did not clear actor identity/count ownership");
        }
    }

    private static void directionalAndSpecialPassesFailClosed() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            RtActorRenderTypeDefinition renderType = renderType(1, false, false);
            check(publishRaw(
                    owner, 21L, new Matrix4f(), new Matrix4f(), 0x00F000F0,
                    renderType, modelAsset(), 0, null
            ), "directional actor frame was rejected");
            check(compiler.lastStatus() == RtActorSceneCompilerStatus.READY
                            && compiler.lastResult().delta().instanceCount() == 1,
                    "continuous directional actor lighting did not reach READY");
            var state = compiler.lastResult().delta().instance(0).renderState();
            DirectionalDiffuseState diffuse = state.directionalDiffuse();
            check(diffuse.enabled()
                            && diffuse.coordinateSpace()
                            == DirectionalDiffuseState.CoordinateSpace.WORLD
                            && diffuse.firstIntensity() == 0.6F
                            && diffuse.secondIntensity() == 0.6F
                            && diffuse.ambient() == 0.4F,
                    "actor directional diffuse state was not published exactly");
            check(compiler.acceptPrepared(21L), "directional actor delta was not accepted");
        }
        assertBlocked(renderType(2, true, false), MinecraftActorModelCapture.FLAG_DECAL,
                RtActorSceneCompilerStatus.BLOCKED_DECAL_TRANSFORM);
        assertBlocked(renderType(3, true, false), MinecraftActorModelCapture.FLAG_OUTLINE,
                RtActorSceneCompilerStatus.BLOCKED_OUTLINE);
    }

    private static void dimensionLightingTransitionIsInstanceOnly() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            RtActorRenderTypeDefinition renderType = renderType(41, false, false);
            RtActorModelAssetDefinition asset = modelAsset();
            check(publishRaw(
                    owner, 41L, new Matrix4f(), new Matrix4f(), 0x00F000F0,
                    renderType, asset, 0, null
            ), "default lighting fixture was rejected");
            check(compiler.acceptPrepared(41L), "default lighting fixture was not accepted");

            check(publishRawWithProfile(
                    owner, RtActorDirectionalLightingProfile.NETHER,
                    42L, new Matrix4f(), new Matrix4f(), 0x00F000F0,
                    renderType, asset
            ), "nether lighting fixture was rejected");
            RtActorSceneDelta delta = compiler.lastResult().delta();
            check(delta.meshCount() == 0 && delta.instanceCount() == 1,
                    "dimension lighting transition rebuilt actor geometry");
            var diffuse = delta.instance(0).renderState().directionalDiffuse();
            check(diffuse.secondDirectionY() < 0.0F,
                    "nether lighting did not publish the inverted second direction");
            check(compiler.acceptPrepared(42L), "nether lighting fixture was not accepted");
        }
    }

    private static void directionalLightingOracleRejectsDominantAxisApproximation() {
        float[] light0 = normalized(0.2F, 1.0F, -0.7F);
        float[] light1 = normalized(-0.2F, 1.0F, 0.7F);
        CardinalLightingState dominantAxis = CardinalLightingState.worldSpace(
                vanillaDirectionalLight(light0, light1, -1.0F, 0.0F, 0.0F),
                vanillaDirectionalLight(light0, light1, 1.0F, 0.0F, 0.0F),
                vanillaDirectionalLight(light0, light1, 0.0F, -1.0F, 0.0F),
                vanillaDirectionalLight(light0, light1, 0.0F, 1.0F, 0.0F),
                vanillaDirectionalLight(light0, light1, 0.0F, 0.0F, -1.0F),
                vanillaDirectionalLight(light0, light1, 0.0F, 0.0F, 1.0F)
        );

        // A posed model part produces this valid unit normal. Vanilla evaluates both continuous
        // dot products; a dominant-axis approximation collapses it to the dominant +X bucket.
        float nx = 0.8F;
        float ny = 0.6F;
        float vanilla = vanillaDirectionalLight(light0, light1, nx, ny, 0.0F);
        float cardinal = dominantAxisLight(dominantAxis, nx, ny, 0.0F);
        check(vanilla > 0.98F && cardinal < 0.50F && vanilla - cardinal > 0.48F,
                "dominant-axis state unexpectedly matched continuous actor lighting");

        // PER_FACE_LIGHTING applies the opposite normal to a back face. The Provider state selects
        // from the unflipped geometric normal, so one six-value state cannot represent both sides.
        float front = vanillaDirectionalLight(light0, light1, 0.0F, 1.0F, 0.0F);
        float back = vanillaDirectionalLight(light0, light1, 0.0F, -1.0F, 0.0F);
        float providerBothFaces = dominantAxisLight(dominantAxis, 0.0F, 1.0F, 0.0F);
        check(front == providerBothFaces && back == 0.4F && front != back,
                "PER_FACE_LIGHTING counterexample no longer distinguishes front and back");
    }

    private static float vanillaDirectionalLight(
            float[] light0,
            float[] light1,
            float nx,
            float ny,
            float nz
    ) {
        float dot0 = Math.max(0.0F, light0[0] * nx + light0[1] * ny + light0[2] * nz);
        float dot1 = Math.max(0.0F, light1[0] * nx + light1[1] * ny + light1[2] * nz);
        return Math.min(1.0F, (dot0 + dot1) * 0.6F + 0.4F);
    }

    private static float dominantAxisLight(
            CardinalLightingState state,
            float nx,
            float ny,
            float nz
    ) {
        float ax = Math.abs(nx);
        float ay = Math.abs(ny);
        float az = Math.abs(nz);
        if (ax >= ay && ax >= az) return nx >= 0.0F ? state.positiveX() : state.negativeX();
        if (ay >= az) return ny >= 0.0F ? state.positiveY() : state.negativeY();
        return nz >= 0.0F ? state.positiveZ() : state.negativeZ();
    }

    private static float[] normalized(float x, float y, float z) {
        float inverseLength = (float) (1.0 / Math.sqrt(x * x + y * y + z * z));
        return new float[]{x * inverseLength, y * inverseLength, z * inverseLength};
    }

    private static void assertBlocked(
            RtActorRenderTypeDefinition renderType,
            int flags,
            RtActorSceneCompilerStatus expected
    ) {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            Matrix4f root = new Matrix4f();
            publishRaw(
                    owner, 31L + renderType.renderTypeId(), root, root,
                    0x00F000F0, renderType, modelAsset(), flags,
                    flags == MinecraftActorModelCapture.FLAG_DECAL ? new Matrix4f() : null
            );
            check(compiler.lastResult().status() == expected
                            && compiler.preparedDelta() == null
                            && compiler.snapshot().identityCount() == 0,
                    "unsupported actor pass did not fail before scene mutation: " + expected);
        }
    }

    private static void publish(
            RtActorRenderStateOwner owner,
            long environmentRevision,
            double cameraX,
            double cameraY,
            double cameraZ,
            Matrix4f root,
            Matrix4f part,
            int packedLight,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset
    ) {
        check(publishRaw(
                owner, environmentRevision, cameraX, cameraY, cameraZ,
                root, part, packedLight, renderType, asset, 0, null
        ), "actor frame was rejected at environment revision " + environmentRevision);
    }

    private static boolean publishRaw(
            RtActorRenderStateOwner owner,
            long environmentRevision,
            Matrix4f root,
            Matrix4f part,
            int packedLight,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset,
            int flags,
            Matrix4f decal
    ) {
        return publishRaw(
                owner, environmentRevision, 0.0, 0.0, 0.0,
                root, part, packedLight, renderType, asset, flags, decal
        );
    }

    private static boolean publishRawWithProfile(
            RtActorRenderStateOwner owner,
            RtActorDirectionalLightingProfile profile,
            long environmentRevision,
            Matrix4f root,
            Matrix4f part,
            int packedLight,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset
    ) {
        check(owner.beginFrame(profile)
                        && owner.bindFrameResourceGeneration(RESOURCE_GENERATION)
                        && owner.bindFrameEnvironment(
                        environmentRevision, 1L, 0.0, 0.0, 0.0
                ), "actor profile fixture could not open");
        check(owner.registerRenderType(renderType), "profile render type rejected");
        check(owner.registerModelAsset(asset), "profile model asset rejected");
        int submission = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, OWNER_KEY, RESOURCE_GENERATION,
                0, renderType.renderTypeId(), -1, 0,
                packedLight, 0, -1, 0, 0, root, null, null
        );
        check(submission == 0, "profile actor submission was not admitted");
        owner.captureModelPart(submission, RESOURCE_GENERATION, 0, part);
        return owner.endFrame();
    }

    private static boolean publishRaw(
            RtActorRenderStateOwner owner,
            long environmentRevision,
            double cameraX,
            double cameraY,
            double cameraZ,
            Matrix4f root,
            Matrix4f part,
            int packedLight,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset,
            int flags,
            Matrix4f decal
    ) {
        check(owner.beginFrame()
                        && owner.bindFrameResourceGeneration(RESOURCE_GENERATION)
                        && owner.bindFrameEnvironment(
                        environmentRevision, 1L, cameraX, cameraY, cameraZ
                ), "actor scene fixture could not open");
        if (renderType != null) check(owner.registerRenderType(renderType), "render type rejected");
        if (asset != null) check(owner.registerModelAsset(asset), "model asset rejected");
        int submission = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, OWNER_KEY, RESOURCE_GENERATION,
                0, renderType == null ? 0 : renderType.renderTypeId(), -1, 0,
                packedLight, 0, -1, flags, root, decal
        );
        check(submission == 0, "actor scene submission was not admitted");
        owner.captureModelPart(submission, RESOURCE_GENERATION, 0, part);
        return owner.endFrame();
    }

    private static boolean publishRawWithUv(
            RtActorRenderStateOwner owner,
            long environmentRevision,
            Matrix4f root,
            Matrix4f part,
            Matrix4f textureTransform,
            int packedLight,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset,
            int flags,
            Matrix4f decal
    ) {
        check(owner.beginFrame()
                        && owner.bindFrameResourceGeneration(RESOURCE_GENERATION)
                        && owner.bindFrameEnvironment(
                        environmentRevision, 1L, 0.0, 0.0, 0.0
                ), "actor UV fixture could not open");
        if (renderType != null) check(owner.registerRenderType(renderType), "render type rejected");
        if (asset != null) check(owner.registerModelAsset(asset), "model asset rejected");
        int submission = owner.beginModelSubmission(
                RtActorModelOwnerKind.ENTITY, OWNER_KEY, RESOURCE_GENERATION,
                0, renderType == null ? 0 : renderType.renderTypeId(), -1, 0,
                packedLight, 0, -1, 0, flags, root, textureTransform, decal
        );
        check(submission == 0, "actor UV submission was not admitted");
        owner.captureModelPart(submission, RESOURCE_GENERATION, 0, part);
        return owner.endFrame();
    }

    private static boolean publishOutlinedPair(
            RtActorRenderStateOwner owner,
            long environmentRevision,
            Matrix4f root,
            Matrix4f part,
            int outlineColor,
            RtActorRenderTypeDefinition renderType,
            RtActorModelAssetDefinition asset
    ) {
        check(owner.beginFrame()
                        && owner.bindFrameResourceGeneration(RESOURCE_GENERATION)
                        && owner.bindFrameEnvironment(
                        environmentRevision, 1L, 0.0, 0.0, 0.0
                ), "actor outline fixture could not open");
        if (renderType != null) check(owner.registerRenderType(renderType), "render type rejected");
        if (asset != null) check(owner.registerModelAsset(asset), "model asset rejected");
        for (int occurrence = 0; occurrence < 2; occurrence++) {
            int submission = owner.beginModelSubmission(
                    RtActorModelOwnerKind.ENTITY, OWNER_KEY, RESOURCE_GENERATION,
                    0, renderType == null ? 0 : renderType.renderTypeId(), -1, occurrence,
                    0x00F000F0, 0, -1, outlineColor, 0,
                    root, null, null
            );
            check(submission == occurrence, "actor outline submission was not admitted");
            owner.captureModelPart(submission, RESOURCE_GENERATION, 0, part);
        }
        return owner.endFrame();
    }

    private static void publishEmpty(RtActorRenderStateOwner owner, long environmentRevision) {
        check(owner.beginFrame()
                        && owner.bindFrameResourceGeneration(RESOURCE_GENERATION)
                        && owner.bindFrameEnvironment(environmentRevision, 1L, 0.0, 0.0, 0.0)
                        && owner.endFrame(),
                "empty actor frame was rejected");
    }

    private static RtActorRenderStateOwner activeOwner(long generation) {
        RtActorRenderStateOwner owner = new RtActorRenderStateOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        owner.reconcileMembership(entityView(generation, RtAuthorityRecordState.ACTIVE));
        return owner;
    }

    private static RtAuthorityRecordView entityView(
            long generation, RtAuthorityRecordState state
    ) {
        return new RtAuthorityRecordView(
                RtAuthorityRecordKind.ENTITY, OWNER_KEY, 1L, generation, state,
                0L, SECTION_KEY, 4, 9L, 11L, false, generation
        );
    }

    private static RtActorRenderTypeDefinition renderType(
            int id, boolean noCardinalLighting, boolean textureMatrix
    ) {
        return new RtActorRenderTypeDefinition(
                RESOURCE_GENERATION, id, "oracle-" + id, "minecraft:oracle", null,
                RtActorBlendMode.OPAQUE, RtActorSamplerDefinition.SOURCE_DEFAULT,
                -1.0F, false, false, true, false, true,
                false, noCardinalLighting, textureMatrix, 0,
                true, true, 0, 15, 0.0F, 0.0F
        );
    }

    private static RtActorModelAssetDefinition modelAsset() {
        float n = (float) (1.0 / Math.sqrt(3.0));
        return new RtActorModelAssetDefinition(
                RESOURCE_GENERATION, 0,
                new float[]{0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F},
                new float[]{0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 1.0F},
                new float[]{n, n, n, n, n, n, n, n, n},
                new int[]{0, 1, 2}
        );
    }

    private static void assertMesh(MeshAsset mesh) {
        FloatBuffer positions = mesh.positions();
        near(positions.get(0), 2.0F, "local vertex 0 x");
        near(positions.get(1), 3.0F, "local vertex 0 y");
        near(positions.get(2), 4.0F, "local vertex 0 z");
        near(positions.get(3), 4.0F, "local vertex 1 x");
        FloatBuffer uvs = mesh.textureCoordinates();
        near(uvs.get(0), 0.0F, "source u0");
        near(uvs.get(1), 0.0F, "source v0");
        near(uvs.get(2), 1.0F, "source u1");
        FloatBuffer normals = mesh.normals();
        near(normals.get(0), 0.2182179F, "inverse-transpose normal x");
        near(normals.get(1), 0.4364358F, "inverse-transpose normal y");
        near(normals.get(2), 0.8728716F, "inverse-transpose normal z");
    }

    private static void assertSourceUvs(MeshAsset mesh) {
        FloatBuffer uvs = mesh.textureCoordinates();
        near(uvs.get(0), 0.0F, "source u0");
        near(uvs.get(1), 0.0F, "source v0");
        near(uvs.get(2), 1.0F, "source u1");
    }

    private static void near(float actual, float expected, String field) {
        if (Math.abs(actual - expected) > 1.0E-4F) {
            throw new AssertionError(field + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
