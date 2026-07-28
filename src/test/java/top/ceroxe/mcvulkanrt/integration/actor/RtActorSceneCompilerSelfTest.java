package top.ceroxe.mcvulkanrt.integration.actor;

import com.sun.management.ThreadMXBean;
import org.joml.Matrix4f;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordState;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;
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
        exactPoseInstanceAndRemovalOracle();
        cardinalAndSpecialPassesFailClosed();
        preparedBatchIsRetriedVerbatim();
        long snapshotsPerSecond = snapshotPerformance();
        Performance performance = unchangedPerformance();
        System.out.printf(
                "G11_ACTOR_SCENE_COMPILER_PASS unchangedFramesPerSecond=%d "
                        + "unchangedAllocatedBytesPerFrame=%d snapshotsPerSecond=%d%n",
                performance.framesPerSecond(), performance.allocatedBytesPerFrame(),
                snapshotsPerSecond
        );
    }

    /** Guards the diagnostic façade against accidentally scanning the fixed 131,072-slot table. */
    private static long snapshotPerformance() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        Matrix4f transform = new Matrix4f();
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            check(publishRaw(owner, 1L, transform, transform, 0x00F000F0,
                    renderType(0, true, true), modelAsset(), 0, null),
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
                    renderType(0, true, true), modelAsset(), 0, null),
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
                    renderType(0, true, true), modelAsset(), 0, null),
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

    private static void exactPoseInstanceAndRemovalOracle() {
        RtActorRenderStateOwner owner = activeOwner(2L);
        try (RtActorSceneCompiler compiler = new RtActorSceneCompiler()) {
            owner.installFrameSink(compiler);
            RtActorRenderTypeDefinition supported = renderType(0, true, true);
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

    private static void cardinalAndSpecialPassesFailClosed() {
        assertBlocked(renderType(1, false, false), 0,
                RtActorSceneCompilerStatus.BLOCKED_CARDINAL_LIGHTING);
        assertBlocked(renderType(2, true, false), MinecraftActorModelCapture.FLAG_DECAL,
                RtActorSceneCompilerStatus.BLOCKED_DECAL_TRANSFORM);
        assertBlocked(renderType(3, true, false), MinecraftActorModelCapture.FLAG_OUTLINE,
                RtActorSceneCompilerStatus.BLOCKED_OUTLINE);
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
                true, true, 0, 15, 0.0F, 0.0F,
                2.0F, 0.0F, 0.25F, 0.0F, 3.0F, 0.5F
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
        near(uvs.get(0), 0.25F, "texture matrix u0");
        near(uvs.get(1), 0.5F, "texture matrix v0");
        near(uvs.get(2), 2.25F, "texture matrix u1");
        FloatBuffer normals = mesh.normals();
        near(normals.get(0), 0.2182179F, "inverse-transpose normal x");
        near(normals.get(1), 0.4364358F, "inverse-transpose normal y");
        near(normals.get(2), 0.8728716F, "inverse-transpose normal z");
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
