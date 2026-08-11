package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;

import static top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitiveTestFixtures.*;

/** Failure-injection and ownership gate for frame-primitive publication and residency. */
public final class RtFramePrimitiveTransactionSelfTest {
    private RtFramePrimitiveTransactionSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        failedMappedMaterialDoesNotConsumeIdentity();
        mixedFramePrimitiveFailureLeavesNoPartialState();
        movingHistoryAdvancesOnlyAfterSubmission();
        atomicSceneAcceptancePinsExactPublication();
        acceptedPublicationSurvivesNewerActiveFrame();
        changedMovingPayloadInvalidatesExactReuse();
        movingIdentitySurvivesCrossBlockMotionAndSubmissionReordering();
        emptyFrameRemovesResidencyAndResetRejectsStaleGeneration();
        System.out.println("G12_FRAME_PRIMITIVE_TRANSACTION_PASS");
    }

    private static void atomicSceneAcceptancePinsExactPublication() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            beginFrame(owner, GENERATION, 331L);
            addMovingBlock(
                    owner, position(8, 9, 10), position(11, 12, 13),
                    new Matrix4f().translation(1.0F, 2.0F, 3.0F), SPRITE_A
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.canAcceptPreparedAndPinFramePrimitivePublication(331L),
                    "atomic dynamic acceptance preflight rejected an exact prepared revision");
            check(compiler.acceptPreparedAndPinFramePrimitivePublication(331L),
                    "atomic dynamic acceptance did not commit and pin");
            RtFramePrimitivePublication publication = compiler.framePrimitivePublication(331L);
            check(publication != null && publication.environmentRevision() == 331L
                            && publication.batch().size() == 1,
                    "atomic dynamic acceptance lost its primitive publication");
            check(!compiler.acceptPreparedAndPinFramePrimitivePublication(331L),
                    "accepted dynamic revision could be committed twice");
        } finally {
            owner.close();
        }
    }

    private static void failedMappedMaterialDoesNotConsumeIdentity() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, SPRITE_KEY_A, SPRITE_KEY_B
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            beginFrame(owner, GENERATION, 101L);
            recordParticle(owner, SPRITE_A);
            owner.recordFire(
                    new Matrix4f(), new Matrix3f(), new Quaternionf(),
                    1.0F, 1.0F, 0x00f000f0
            );
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.BLOCKED_TEXTURE
                            && compiler.preparedDelta() == null,
                    "failed mixed mapping published a partial scene delta");

            beginFrame(owner, GENERATION, 102L);
            recordParticle(owner, SPRITE_B);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()),
                    "valid frame after mapped failure did not compile");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.materialCount() == 1
                            && delta.material(0).id() == RtStableAssetIdLedger.transientMaterial(1),
                    "failed frame consumed a material ordinal or retained staged state");
            check(compiler.acceptPrepared(102L),
                    "valid frame after mapped failure was not accepted");
        } finally {
            owner.close();
        }
    }

    private static void mixedFramePrimitiveFailureLeavesNoPartialState() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, SPRITE_KEY_A, BREAKING_0
        );
        AtomicInteger resolutions = new AtomicInteger();
        RtActorSpriteDefinition valid = sprite(GENERATION, SPRITE_A);
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources,
                id -> {
                    if (resolutions.incrementAndGet() == 1) return valid;
                    throw new IllegalStateException("injected compiler-stage sprite failure");
                }
        )) {
            beginFrame(owner, GENERATION, 201L);
            owner.recordBlockBreaking(position(1, 2, 3), stoneStateId(), 0);
            addMovingBlock(
                    owner, position(4, 5, 6), position(7, 8, 9), new Matrix4f(), SPRITE_A
            );
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.INVALID_FRAME
                            && compiler.preparedDelta() == null,
                    "mixed frame-primitive failure retained a partial transaction");

            beginFrame(owner, GENERATION, 202L);
            owner.recordBlockBreaking(position(10, 11, 12), stoneStateId(), 0);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()),
                    "frame after primitive rollback did not compile");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.meshCount() == 1
                            && delta.mesh(0).id()
                            == RtStableAssetIdLedger.transientMesh(4_096),
                    "failed primitive frame consumed a resident mesh identity");
            check(compiler.acceptPrepared(202L),
                    "frame after primitive rollback was not accepted");
            RtFramePrimitivePublication publication = compiler.framePrimitivePublication(202L);
            check(publication != null && publication.publicationId() == 1L,
                    "failed primitive frame consumed a publication identity");
        } finally {
            owner.close();
        }
    }

    private static void movingHistoryAdvancesOnlyAfterSubmission() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            RtFramePrimitivePublication first = publishMoving(
                    compiler, owner, 301L, new Matrix4f().translation(1.0F, 2.0F, 3.0F)
            );
            RtFramePrimitivePublication second = publishMoving(
                    compiler, owner, 302L, new Matrix4f().translation(4.0F, 5.0F, 6.0F)
            );
            PrimitiveInstance secondPrimitive = second.batch().primitives().get(0);
            assertTranslation(secondPrimitive.previousTransform(), 4.0F, 5.0F, 6.0F,
                    "deferred previous transform");
            check(compiler.preparedDelta() == null
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.NO_CHANGES,
                    "identical moving geometry was uploaded instead of reusing residency");
            compiler.framePrimitiveDiscarded(first.publicationId());
            compiler.framePrimitiveSubmitted(second.publicationId());
            check(compiler.snapshot().framePrimitives().offeredHistoryCount() == 0
                            && compiler.snapshot().framePrimitives()
                            .submittedMovingHistoryCount() == 1,
                    "publication callbacks left unowned moving-history debt");

            RtFramePrimitivePublication third = publishMoving(
                    compiler, owner, 303L, new Matrix4f().translation(7.0F, 8.0F, 9.0F)
            );
            assertTranslation(third.batch().primitives().get(0).previousTransform(),
                    4.0F, 5.0F, 6.0F, "submitted previous transform");
        } finally {
            owner.close();
        }
    }

    private static void changedMovingPayloadInvalidatesExactReuse() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, SPRITE_KEY_A, SPRITE_KEY_B
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            long blockPosition = position(8, 9, 10);
            long seedPosition = position(11, 12, 13);
            beginFrame(owner, GENERATION, 321L);
            addMovingBlock(owner, blockPosition, seedPosition, new Matrix4f(), SPRITE_A);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()),
                    "initial moving payload did not publish");
            RtTransientSceneDelta first = compiler.preparedDelta();
            check(first != null && first.meshCount() == 1,
                    "initial moving payload did not create residency");
            long firstMeshId = first.mesh(0).id();
            check(compiler.acceptPrepared(321L),
                    "initial moving payload was not accepted");

            beginFrame(owner, GENERATION, 322L);
            addMovingBlock(owner, blockPosition, seedPosition, new Matrix4f(), SPRITE_B);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.READY,
                    "changed moving material was incorrectly treated as reusable geometry");
            RtTransientSceneDelta changed = compiler.preparedDelta();
            check(changed != null && changed.meshCount() == 1
                            && changed.removedMeshCount() == 1
                            && changed.mesh(0).id() != firstMeshId,
                    "changed moving material aliased the previously resident mesh");
        } finally {
            owner.close();
        }
    }

    private static void emptyFrameRemovesResidencyAndResetRejectsStaleGeneration() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            RtFramePrimitivePublication active = publishMoving(
                    compiler, owner, 401L, new Matrix4f().translation(1.0F, 0.0F, 0.0F)
            );
            compiler.framePrimitiveSubmitted(active.publicationId());

            beginFrame(owner, GENERATION, 402L);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.READY,
                    "empty frame did not prepare the active residency removal");
            RtTransientSceneDelta removal = compiler.preparedDelta();
            check(removal != null && removal.removedMeshCount() == 1,
                    "empty frame left the moving mesh resident");
            check(compiler.acceptPrepared(402L)
                            && compiler.framePrimitivePublication(402L).batch().isEmpty(),
                    "empty publication did not atomically remove the moving primitive");

            check(compiler.resetAfterAcceptedSceneReset(GENERATION + 1L),
                    "accepted generation reset was rejected");
            RtFramePrimitiveCompilerSnapshot reset = compiler.snapshot().framePrimitives();
            check(reset.activeMeshCount() == 0 && reset.activeMeshBytes() == 0L
                            && reset.movingMaterialCount() == 0
                            && reset.submittedMovingHistoryCount() == 0
                            && reset.offeredHistoryCount() == 0
                            && reset.activePublicationId() == 0L,
                    "generation reset retained frame-primitive ownership debt");
            beginFrame(owner, GENERATION, 403L);
            owner.endFrame();
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.STALE_GENERATION
                            && compiler.preparedDelta() == null,
                    "stale generation crossed the accepted reset boundary");
        } finally {
            owner.close();
        }
    }

    private static void movingIdentitySurvivesCrossBlockMotionAndSubmissionReordering() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            beginFrame(owner, GENERATION, 351L);
            addMovingBlock(
                    owner, RtMovingBlockOwnerKind.ENTITY, 1_001L,
                    position(1, 20, 1), position(1, 30, 1),
                    new Matrix4f().translation(1.0F, 2.0F, 3.0F), SPRITE_A
            );
            addMovingBlock(
                    owner, RtMovingBlockOwnerKind.ENTITY, 1_002L,
                    position(1, 20, 1), position(1, 30, 1),
                    new Matrix4f().translation(10.0F, 20.0F, 30.0F), SPRITE_A
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.acceptPrepared(351L),
                    "same-seed moving entities were conflated");
            RtFramePrimitivePublication first = compiler.framePrimitivePublication(351L);
            check(first != null && first.batch().size() == 2,
                    "same-seed moving entities lost an instance");
            compiler.framePrimitiveSubmitted(first.publicationId());

            beginFrame(owner, GENERATION, 352L);
            // Reverse submission order and cross block boundaries. Entity ID, not traversal order
            // or current BlockPos, must select the prior transform.
            addMovingBlock(
                    owner, RtMovingBlockOwnerKind.ENTITY, 1_002L,
                    position(2, 19, 1), position(1, 30, 1),
                    new Matrix4f().translation(11.0F, 19.0F, 31.0F), SPRITE_A
            );
            addMovingBlock(
                    owner, RtMovingBlockOwnerKind.ENTITY, 1_001L,
                    position(0, 18, 2), position(1, 30, 1),
                    new Matrix4f().translation(2.0F, 1.0F, 4.0F), SPRITE_A
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.NO_CHANGES,
                    "cross-block moving frame rebuilt identical geometry");
            RtFramePrimitivePublication second = compiler.framePrimitivePublication(352L);
            check(second != null && second.batch().size() == 2,
                    "reordered moving publication is incomplete");
            assertTranslation(second.batch().primitives().get(0).previousTransform(),
                    10.0F, 20.0F, 30.0F, "entity 1002 previous transform");
            assertTranslation(second.batch().primitives().get(1).previousTransform(),
                    1.0F, 2.0F, 3.0F, "entity 1001 previous transform");
        } finally {
            owner.close();
        }
    }

    private static void acceptedPublicationSurvivesNewerActiveFrame() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            RtFramePrimitivePublication accepted = publishMoving(
                    compiler, owner, 341L, new Matrix4f().translation(1.0F, 2.0F, 3.0F)
            );
            check(compiler.pinAcceptedFramePrimitivePublication(341L),
                    "accepted dynamic revision could not pin its primitive publication");

            RtFramePrimitivePublication newer = publishMoving(
                    compiler, owner, 342L, new Matrix4f().translation(2.0F, 3.0F, 4.0F)
            );
            check(newer.environmentRevision() == 342L
                            && compiler.framePrimitivePublication(341L) == accepted,
                    "newer active frame erased the exact accepted primitive publication");
            check(!compiler.pinAcceptedFramePrimitivePublication(340L),
                    "non-active revision was pinned without exact publication evidence");
        } finally {
            owner.close();
        }
    }

    private static RtFramePrimitivePublication publishMoving(
            RtTransientSceneCompiler compiler,
            RtTransientFrameOwner owner,
            long revision,
            Matrix4f transform
    ) {
        beginFrame(owner, GENERATION, revision);
        addMovingBlock(
                owner, position(8, 9, 10), position(11, 12, 13), transform, SPRITE_A
        );
        owner.endFrame();
        check(compiler.publish(owner, owner.snapshot()), "moving frame did not publish");
        if (compiler.lastStatus() == RtTransientSceneCompilerStatus.READY) {
            check(compiler.acceptPrepared(revision), "moving residency was not accepted");
        }
        RtFramePrimitivePublication publication = compiler.framePrimitivePublication(revision);
        check(publication != null && publication.batch().size() == 1,
                "moving frame publication is incomplete");
        return publication;
    }

    private static void recordParticle(RtTransientFrameOwner owner, int spriteId) {
        owner.recordParticle(false, spriteId, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F, 1.0F,
                0.0F, 1.0F, 0.0F, 1.0F, 0xffff_ffff, 0x00f000f0);
    }

    private static void assertTranslation(
            top.ceroxe.rt.renderer.api.AffineTransform transform,
            float x,
            float y,
            float z,
            String label
    ) {
        near(transform.element(3), x, label + " x");
        near(transform.element(7), y, label + " y");
        near(transform.element(11), z, label + " z");
    }
}
