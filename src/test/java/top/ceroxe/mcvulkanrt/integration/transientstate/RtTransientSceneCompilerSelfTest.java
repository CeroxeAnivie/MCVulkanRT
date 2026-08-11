package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSpriteDefinition;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.mcvulkanrt.integration.asset.RtStableAssetIdLedger;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureDetail;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtProviderStatus;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** CPU geometry Oracle and atomic scene-acceptance gate for the first G12 transient mapping. */
public final class RtTransientSceneCompilerSelfTest {
    private static final long GENERATION = 71L;
    private static final int SPRITE_ID = 7;
    private static final String ATLAS = "minecraft:textures/atlas/particles.png";
    private static final String CONTENTS = "minecraft:particle/oracle";
    private static final String LOGICAL_KEY = ATLAS + '\0' + CONTENTS;
    private static final String FIRE0_KEY =
            "minecraft:textures/atlas/blocks.png\0minecraft:block/fire_0";
    private static final String FIRE1_KEY =
            "minecraft:textures/atlas/blocks.png\0minecraft:block/fire_1";
    private static final String RAIN_KEY = "minecraft:textures/environment/rain.png";
    private static final String SNOW_KEY = "minecraft:textures/environment/snow.png";
    private static final String WORLD_BORDER_KEY = "minecraft:textures/misc/forcefield.png";
    private static final String SHADOW_KEY = "minecraft:textures/misc/shadow.png";

    private RtTransientSceneCompilerSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        geometryAndAcceptanceOracle();
        particleMaterialScratchPrefixOracle();
        fireGeometryAndOwnerHandoffOracle();
        weatherGeometryAndOwnerHandoffOracle();
        worldBorderGeometryAndOwnerHandoffOracle();
        leashGeometryAndOwnerHandoffOracle();
        presentationKindsDoNotEnterSceneTransactions();
        framePrimitiveKindsPublishWithAtomicResidency();
        System.out.println("G12_TRANSIENT_SCENE_COMPILER_PASS");
    }

    private static void geometryAndAcceptanceOracle() {
        AtomicReference<RtAssetResourceGeneration> resources = new AtomicReference<>(
                RtAssetTestResources.cubeWithTextureLogicalKeys(
                        GENERATION, LOGICAL_KEY, FIRE0_KEY, FIRE1_KEY
                )
        );
        RtActorSpriteDefinition sprite = new RtActorSpriteDefinition(
                GENERATION, SPRITE_ID, ATLAS, CONTENTS, 1, 1, 1, false, 0
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                resources::get, id -> id == SPRITE_ID ? sprite : null
        )) {
            publishParticleFrame(owner, 11L);
            check(compiler.publish(owner, owner.snapshot()), "particle frame did not compile");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.textureCount() == 1 && delta.materialCount() == 2
                            && delta.meshCount() == 1 && delta.instanceCount() == 1,
                    "particle dependency closure was incomplete");
            assertGeometry(delta.mesh(0));

            // A newer frame cannot replace the exact immutable batch retained for Provider retry.
            publishEmptyFrame(owner, 12L);
            check(!compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus()
                            == RtTransientSceneCompilerStatus.PENDING_ACCEPTANCE
                            && compiler.preparedDelta() == delta,
                    "prepared transient batch was rebuilt before acceptance");

            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    gateway, stamp -> true
            );
            try {
                scene.installTransientCompiler(compiler);
                scene.tick(false);
                check(gateway.transaction != null && compiler.preparedDelta() == delta
                                && scene.acceptedSceneRevision() == -1L,
                        "apply admission advanced transient acceptance");
                check(gateway.transaction.upserts().textures().size() == 1
                                && gateway.transaction.upserts().materials().size() == 2
                                && gateway.transaction.upserts().meshes().size() == 1
                                && gateway.transaction.upserts().instances().size() == 1,
                        "scene transaction omitted transient dependency order");
                gateway.ticket.acceptExact();
                scene.tick(false);
                check(scene.acceptedSceneRevision() == 0L
                                && compiler.preparedDelta() == null,
                        "exact Provider acceptance did not commit transient ownership");

                publishEmptyFrame(owner, 13L);
                check(compiler.publish(owner, owner.snapshot())
                                && compiler.preparedDelta().removedInstanceCount() == 1
                                && compiler.preparedDelta().removedMeshCount() == 1,
                        "empty frame did not retire the accepted particle batch");
                scene.tick(false);
                gateway.ticket.acceptExact();
                scene.tick(false);
                check(compiler.preparedDelta() == null,
                        "accepted particle removal retained prepared ownership");

                scene.requestReset(GENERATION + 1L);
                scene.tick(false);
                gateway.ticket.acceptExact();
                scene.tick(false);
                check(compiler.resetAfterAcceptedSceneReset(GENERATION + 1L),
                        "idempotent accepted-generation reset was rejected");
            } finally {
                scene.close();
            }
        }
        owner.close();
    }

    private static void particleMaterialScratchPrefixOracle() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, LOGICAL_KEY
        );
        RtActorSpriteDefinition sprite = new RtActorSpriteDefinition(
                GENERATION, SPRITE_ID, ATLAS, CONTENTS, 1, 1, 1, false, 0
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> id == SPRITE_ID ? sprite : null
        )) {
            publishParticleFrame(owner, 14L);
            check(compiler.publish(owner, owner.snapshot()) && compiler.acceptPrepared(14L),
                    "particle scratch setup frame was not accepted");

            // The compiler retains a capacity-sized material-id scratch. A smaller following frame
            // must consume only the live prefix, never stale entries left by the larger predecessor.
            beginFrame(owner, 15L);
            owner.recordParticle(false, SPRITE_ID, 2.0F, 2.0F, 3.0F,
                    0.0F, 0.0F, 0.0F, 1.0F, 0.0F,
                    0.0F, 1.0F, 0.0F, 1.0F, 0x80402010, 0x00e00070);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.preparedDelta() != null
                            && compiler.preparedDelta().meshCount() == 1
                            && compiler.preparedDelta().instanceCount() == 1
                            && compiler.preparedDelta().mesh(0).vertexCount() == 4
                            && compiler.preparedDelta().mesh(0).triangleCount() == 2,
                    "particle material scratch leaked stale cardinality");
        } finally {
            owner.close();
        }
    }

    private static void presentationKindsDoNotEnterSceneTransactions() {
        RtAssetResourceGeneration resources =
                RtAssetTestResources.cubeWithTextureLogicalKey(GENERATION, LOGICAL_KEY);
        RtActorSpriteDefinition sprite = new RtActorSpriteDefinition(
                GENERATION, SPRITE_ID, ATLAS, CONTENTS, 1, 1, 1, false, 0
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> id == SPRITE_ID ? sprite : null
        )) {
            beginFrame(owner, 20L);
            owner.recordParticle(false, SPRITE_ID, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F, 1.0F,
                    0.0F, 1.0F, 0.0F, 1.0F, 0xffff_ffff, 0x00f000f0);
            owner.recordBlockOutlineEdge(
                    new org.joml.Matrix4f(), 0.0D, 0.0D, 0.0D,
                    1.0D, 0.0D, 0.0D, 0xff00ffff, 2.0F,
                    RtOutlineRenderStyle.STANDARD, false
            );
            owner.recordEntityOutline(7, 0xff00ffff);
            check(owner.beginDebugGizmo(
                            RtDebugGizmoPrimitiveKind.POINT, true, false,
                            0xffffffff, 2.0F, false, 0.0D, 1, 0
                    ) && owner.recordDebugGizmoVertex(1.0D, 2.0D, 3.0D),
                    "presentation gizmo did not enter its bounded owner");
            owner.endDebugGizmo(true);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()),
                    "presentation-owned kinds incorrectly blocked RT scene mapping");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            long particleMask = 1L << RtTransientKind.PARTICLE_QUAD.ordinal();
            check(delta != null && delta.mappedKindMask() == particleMask
                            && compiler.blockerKindMask() == 0L,
                    "presentation-owned kinds leaked into the scene transaction mask");
            long expectedPresentation = (1L << RtTransientKind.ENTITY_NAME_TAG.ordinal())
                    | (1L << RtTransientKind.BLOCK_OUTLINE.ordinal())
                    | (1L << RtTransientKind.ENTITY_OUTLINE.ordinal())
                    | (1L << RtTransientKind.DEBUG_GIZMO.ordinal());
            check(RtTransientKind.presentationKindMask() == expectedPresentation
                            && (RtTransientKind.presentationKindMask()
                            & RtTransientKind.replacementKindMask()) == 0L
                            && (RtTransientKind.presentationKindMask()
                            | RtTransientKind.replacementKindMask())
                            == RtTransientKind.allKindMask(),
                    "transient presentation/replacement partition is not closed");
        } finally {
            owner.close();
        }
    }

    private static void framePrimitiveKindsPublishWithAtomicResidency() {
        RtAssetResourceGeneration resources =
                RtAssetTestResources.cubeWithTextureLogicalKeys(
                        GENERATION, LOGICAL_KEY, SHADOW_KEY
                );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources,
                id -> new RtActorSpriteDefinition(
                        GENERATION, id, ATLAS, CONTENTS, 1, 1, 1, false, 0
                )
        )) {
            beginFrame(owner, 21L);
            owner.recordParticle(false, SPRITE_ID, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F, 1.0F,
                    0.0F, 1.0F, 0.0F, 1.0F, 0xffff_ffff, 0x00f000f0);
            owner.recordShadowPiece(
                    new org.joml.Matrix4f(),
                    1.0F, 0.0F, 0.0F, 0.0F,
                    0.0D, 0.0D, 0.0D,
                    1.0D, 1.0D, 1.0D, 0.5F
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.READY
                    && compiler.preparedDelta() != null
                    && compiler.preparedDelta().meshCount() == 2
                    && compiler.preparedDelta().instanceCount() == 1
                    && compiler.blockerKindMask() == 0L
                    && compiler.snapshot().hostPreparation().hostPreparedKindMask()
                    == 1L << RtTransientKind.ENTITY_SHADOW.ordinal(),
                    "frame primitive residency did not join the particle transaction atomically");
            check(compiler.framePrimitivePublication(21L) == null
                            && compiler.acceptPrepared(21L)
                            && compiler.framePrimitivePublication(21L).batch().size() == 1,
                    "frame primitive became visible before residency acceptance");
        }
        owner.close();
    }

    private static void fireGeometryAndOwnerHandoffOracle() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, LOGICAL_KEY, FIRE0_KEY, FIRE1_KEY
        );
        RtActorSpriteDefinition sprite = new RtActorSpriteDefinition(
                GENERATION, SPRITE_ID, ATLAS, CONTENTS, 1, 1, 1, false, 0
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> id == SPRITE_ID ? sprite : null
        )) {
            beginFrame(owner, 41L);
            owner.recordFire(
                    new org.joml.Matrix4f(), new org.joml.Matrix3f(),
                    new org.joml.Quaternionf(), 1.0F, 1.4F, 0x00300020
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "fire frame did not compile");
            RtTransientSceneDelta fire = compiler.preparedDelta();
            check(fire != null && fire.textureCount() == 2 && fire.materialCount() == 2
                            && fire.meshCount() == 1 && fire.mesh(0).triangleCount() == 6,
                    "fire dependency closure or layer count diverged");
            MeshAsset mesh = fire.mesh(0);
            check(mesh.vertexCount() == 12, "fire vertex count diverged");
            near(mesh.positions().get(0), -0.7F, "fire first x");
            near(mesh.positions().get(1), 0.0F, "fire first y");
            near(mesh.positions().get(2), 0.392F, "fire first z");
            near(mesh.normals().get(1), 1.0F, "fire normal y");
            check(mesh.vertexColorsRgba8().get(0) == 0xffff_ffff,
                    "fire vertex color diverged");
            check(compiler.acceptPrepared(41L), "fire batch was not accepted");

            publishParticleFrame(owner, 42L);
            check(compiler.publish(owner, owner.snapshot()), "particle handoff frame did not compile");
            RtTransientSceneDelta handoff = compiler.preparedDelta();
            check(handoff.removedMeshCount() == 1 && handoff.removedMeshId(0)
                            == RtStableAssetIdLedger.transientMesh(2)
                            && handoff.meshCount() == 1,
                    "fire to particle owner handoff left a duplicate or a hole");
            check(compiler.acceptPrepared(42L), "particle handoff was not accepted");
        } finally {
            owner.close();
        }
    }

    private static void weatherGeometryAndOwnerHandoffOracle() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, RAIN_KEY, SNOW_KEY
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> null
        )) {
            beginFrame(owner, 51L);
            owner.recordWeatherColumn(false, 101, -24, 60, 70,
                    0.25F, -0.5F, 0x00e00070, 0.8F, 8);
            owner.recordWeatherColumn(true, 99, -26, 61, 71,
                    -0.25F, 0.75F, 0x00f000f0, 0.8F, 8);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "weather frame did not compile");
            RtTransientSceneDelta weather = compiler.preparedDelta();
            check(weather != null && weather.textureCount() == 2
                            && weather.materialCount() == 2 && weather.meshCount() == 1
                            && weather.instanceCount() == 1,
                    "weather dependency closure was incomplete");
            MeshAsset mesh = weather.mesh(0);
            check(mesh.vertexCount() == 8 && mesh.triangleCount() == 4,
                    "weather column cardinality diverged");
            near(mesh.positions().get(0), 101.85355F, "rain x0");
            near(mesh.positions().get(1), 70.0F, "rain y1");
            near(mesh.positions().get(2), -23.85355F, "rain z0");
            near(mesh.textureCoordinates().get(0), 0.25F, "rain u0");
            near(mesh.textureCoordinates().get(1), 14.5F, "rain v0");
            near(mesh.lightmapCoordinates().get(0), 0x70, "rain block light");
            near(mesh.lightmapCoordinates().get(1), 0xe0, "rain sky light");
            check(mesh.vertexColorsRgba8().get(0) == 0xc4ff_ffff,
                    "rain distance alpha diverged");
            check(compiler.acceptPrepared(51L)
                            && compiler.snapshot().activeWeatherMesh(),
                    "weather batch was not accepted");

            // Vanilla's center orientation is 0/0 and contributes no rasterizable quad. The
            // finite RT mapping must remove the previously accepted weather mesh atomically.
            beginFrame(owner, 52L);
            owner.recordWeatherColumn(false, 100, -25, 60, 70,
                    0.0F, 0.0F, 0x00f000f0, 1.0F, 8);
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.preparedDelta().removedMeshCount() == 1
                            && compiler.preparedDelta().removedMeshId(0)
                            == RtStableAssetIdLedger.transientMesh(3),
                    "undefined center weather column left stale geometry active");
        } finally {
            owner.close();
        }
    }

    private static void worldBorderGeometryAndOwnerHandoffOracle() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, WORLD_BORDER_KEY
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> null
        )) {
            beginFrame(owner, 61L);
            owner.recordWorldBorder(
                    90.0D, 110.0D, -35.0D, -15.0D, 0x00112233, 0.5D,
                    16.0D, 32.0F, 0.25F
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "world border did not compile");
            RtTransientSceneDelta border = compiler.preparedDelta();
            check(border != null && border.textureCount() == 1
                            && border.materialCount() == 1 && border.meshCount() == 1
                            && border.instanceCount() == 1,
                    "world-border dependency closure was incomplete");
            MeshAsset mesh = border.mesh(0);
            check(mesh.vertexCount() == 16 && mesh.triangleCount() == 8,
                    "world-border visible side count diverged");
            near(mesh.positions().get(0), 110.0F, "world-border north x0");
            near(mesh.positions().get(1), 18.0F, "world-border bottom y");
            near(mesh.positions().get(2), -35.0F, "world-border north z");
            near(mesh.textureCoordinates().get(0), 0.25F, "world-border u0");
            near(mesh.textureCoordinates().get(1), 32.25F, "world-border v1");
            near(mesh.lightmapCoordinates().get(0), 0xf0, "world-border full block light");
            near(mesh.lightmapCoordinates().get(1), 0xf0, "world-border full sky light");
            check(mesh.vertexColorsRgba8().get(0) == 0x7f33_2211,
                    "world-border tint or alpha diverged");
            check(compiler.acceptPrepared(61L)
                            && compiler.snapshot().activeWorldBorderMesh(),
                    "world-border batch was not accepted");

            publishEmptyFrame(owner, 62L);
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.preparedDelta().removedMeshCount() == 1
                            && compiler.preparedDelta().removedMeshId(0)
                            == RtStableAssetIdLedger.transientMesh(4),
                    "world-border disappearance left stale geometry active");
        } finally {
            owner.close();
        }
    }

    private static void leashGeometryAndOwnerHandoffOracle() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(
                GENERATION, false, false
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> null
        )) {
            beginFrame(owner, 71L);
            owner.recordLeash(
                    new org.joml.Matrix4f(),
                    1.0D, 2.0D, 3.0D,
                    0.0D, 0.0D, 0.0D,
                    24.0D, 12.0D, 0.0D,
                    0, 12, 4, 15, true
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "leash frame did not compile");
            RtTransientSceneDelta leash = compiler.preparedDelta();
            check(leash != null && leash.textureCount() == 0
                            && leash.materialCount() == 1 && leash.meshCount() == 1
                            && leash.instanceCount() == 1,
                    "leash dependency closure was incomplete");
            MeshAsset mesh = leash.mesh(0);
            check(mesh.vertexCount() == 100 && mesh.triangleCount() == 96,
                    "leash strip cardinality diverged");
            near(mesh.positions().get(0), 1.0F, "leash first x");
            near(mesh.positions().get(1), 2.05F, "leash first y");
            near(mesh.positions().get(2), 3.025F, "leash first z");
            near(mesh.lightmapCoordinates().get(0), 0.0F, "leash first block light");
            near(mesh.lightmapCoordinates().get(1), 64.0F, "leash first sky light");
            check(mesh.vertexColorsRgba8().get(0) == 0xff35_4759,
                    "leash alternating color diverged");
            check(compiler.acceptPrepared(71L) && compiler.snapshot().activeLeashMesh(),
                    "leash batch was not accepted");

            publishEmptyFrame(owner, 72L);
            check(compiler.publish(owner, owner.snapshot())
                            && compiler.preparedDelta().removedMeshCount() == 1
                            && compiler.preparedDelta().removedMeshId(0)
                            == RtStableAssetIdLedger.transientMesh(5),
                    "leash disappearance left stale geometry active");
        } finally {
            owner.close();
        }
    }

    private static RtTransientFrameOwner activeOwner() {
        RtTransientFrameOwner owner = new RtTransientFrameOwner();
        owner.observeLevelTransition(1L);
        owner.applyLevelTransition(1L, 1L, true);
        return owner;
    }

    private static void publishParticleFrame(RtTransientFrameOwner owner, long revision) {
        beginFrame(owner, revision);
        owner.recordParticle(false, SPRITE_ID, 1.0F, 2.0F, 3.0F,
                0.0F, 0.0F, 0.0F, 1.0F, 0.0F,
                0.0F, 1.0F, 0.0F, 1.0F, 0x80402010, 0x00e00070);
        owner.recordParticle(true, SPRITE_ID, 5.0F, 6.0F, 7.0F,
                0.0F, 0.0F, 0.0F, 1.0F, -2.0F,
                0.25F, 0.75F, 0.125F, 0.875F, 0xff102030, 0x00f00050);
        owner.endFrame();
    }

    private static void publishEmptyFrame(RtTransientFrameOwner owner, long revision) {
        beginFrame(owner, revision);
        owner.endFrame();
    }

    private static void beginFrame(RtTransientFrameOwner owner, long revision) {
        check(owner.beginFrame(), "transient frame did not open");
        owner.beginFramePayload(100.0, 50.0, -25.0);
        check(owner.bindFrameResourceGeneration(GENERATION)
                        && owner.bindFrameEnvironment(revision, 1L, 100.0, 50.0, -25.0),
                "transient frame causality did not bind");
    }

    private static void assertGeometry(MeshAsset mesh) {
        check(mesh.vertexCount() == 8 && mesh.triangleCount() == 4,
                "particle mesh cardinality diverged");
        FloatBuffer positions = mesh.positions();
        for (int vertex = 0; vertex < 4; vertex++) {
            near(positions.get(vertex * 3), 101.0F, "zero-scale x");
            near(positions.get(vertex * 3 + 1), 52.0F, "zero-scale y");
            near(positions.get(vertex * 3 + 2), -22.0F, "zero-scale z");
        }
        near(positions.get(12), 103.0F, "negative-scale first x");
        near(positions.get(13), 58.0F, "negative-scale first y");
        near(positions.get(14), -18.0F, "negative-scale first z");
        check(mesh.vertexColorsRgba8().get(0) == 0x8010_2040,
                "ARGB to RGBA8 conversion diverged");
    }

    private static void near(float actual, float expected, String field) {
        if (Math.abs(actual - expected) > 1.0e-5F) {
            throw new AssertionError(field + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class ControlledGateway implements RtSceneApplyGateway {
        private SceneTransaction transaction;
        private ControlledTicket ticket;

        @Override
        public ApplyTicket apply(SceneTransaction transaction) {
            this.transaction = transaction;
            ticket = new ControlledTicket(transaction.revision());
            return ticket;
        }

        @Override
        public RtLifecycleSnapshot lifecycleSnapshot() {
            return new RtLifecycleSnapshot(
                    1L, RtLifecycleState.READY, RtProviderStatus.READY,
                    new RtLifecycleFailureDetail(RtLifecycleFailureCode.NONE, "", ""),
                    0, 1 << 10, 0, 0L, 0L, 0L, 0L, 0L, 0L,
                    0, false, false, true, true, false, 0L, 0L
            );
        }
    }

    private static final class ControlledTicket implements RtSceneApplyGateway.ApplyTicket {
        private final long revision;
        private RayTracingRenderer.SceneUpdateResult result;

        private ControlledTicket(long revision) {
            this.revision = revision;
        }

        void acceptExact() {
            result = new RayTracingRenderer.SceneUpdateResult(revision);
        }

        @Override public boolean accepted() { return true; }
        @Override public RtLifecycleFailureCode rejection() {
            return RtLifecycleFailureCode.NONE;
        }
        @Override public boolean isDone() { return result != null; }
        @Override public RayTracingRenderer.SceneUpdateResult resultNow() { return result; }
        @Override public Throwable failureNow() { return null; }
        @Override public RtLifecycleFailureCode completionFailureCode() {
            return RtLifecycleFailureCode.NONE;
        }
    }
}
