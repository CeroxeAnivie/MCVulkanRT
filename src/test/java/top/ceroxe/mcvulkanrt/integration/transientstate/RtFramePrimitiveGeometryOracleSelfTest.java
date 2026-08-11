package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtRgba8;

import java.nio.FloatBuffer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.SurfaceOverlayState;
import top.ceroxe.rt.renderer.api.UvTransform;

import static top.ceroxe.mcvulkanrt.integration.transientstate.RtFramePrimitiveTestFixtures.*;

/** CFR-derived final mesh/instance Oracle for breaking, shadow and moving-block primitives. */
public final class RtFramePrimitiveGeometryOracleSelfTest {
    private RtFramePrimitiveGeometryOracleSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        breakingStagesOffsetsAndSheetedDecalUvMatchCfr();
        shadowCanonicalQuadMatchesCfrAfterInstanceTransform();
        movingLocalMeshAndWorldTransformMatchCapturedFinalVertices();
        System.out.println("G12_FRAME_PRIMITIVE_GEOMETRY_ORACLE_PASS");
    }

    private static void breakingStagesOffsetsAndSheetedDecalUvMatchCfr() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKeys(
                GENERATION, BREAKING_0, BREAKING_9
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> null
        )) {
            beginFrame(owner, GENERATION, 101L, 100.0D, 50.0D, -25.0D);
            owner.recordBlockBreaking(
                    position(7, 11, -13), 0x1122334455667788L, stoneStateId(), 0,
                    0.25F, -0.125F, 0.5F
            );
            owner.recordBlockBreaking(
                    position(-3, 19, 23), 0x8877665544332211L, stoneStateId(), 9,
                    -0.375F, 0.75F, -0.25F
            );
            owner.endFrame();

            check(compiler.publish(owner, owner.snapshot())
                            && compiler.lastStatus() == RtTransientSceneCompilerStatus.READY,
                    "breaking stages did not produce an atomic residency delta");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.meshCount() == 2 && delta.materialCount() == 2,
                    "breaking stages lost mesh/material cardinality");
            check(delta.material(0).baseColorTextureId() == resources.breakingTexture(0).id()
                            && delta.material(1).baseColorTextureId()
                            == resources.breakingTexture(9).id(),
                    "breaking stage texture selection diverged");
            check(delta.material(0).surfaceOverlay().compositionMode()
                            == SurfaceOverlayState.CompositionMode.MULTIPLY
                            && delta.material(1).surfaceOverlay().compositionMode()
                            == SurfaceOverlayState.CompositionMode.MULTIPLY,
                    "breaking overlay lost vanilla receiver-multiply composition");
            check(compiler.acceptPrepared(101L), "breaking residency was not accepted");
            RtFramePrimitivePublication publication = compiler.framePrimitivePublication(101L);
            check(publication != null && publication.batch().size() == 2,
                    "breaking publication cardinality diverged");

            PrimitiveInstance stage0 = publication.batch().primitives().get(0);
            PrimitiveInstance stage9 = publication.batch().primitives().get(1);
            assertTranslation(stage0, 7.25F, 10.875F, -12.5F, "stage 0");
            assertTranslation(stage9, -3.375F, 19.75F, 22.75F, "stage 9");
            assertSheetedDecalUv(mesh(delta, stage0.meshAssetId()));
            assertSheetedDecalUv(mesh(delta, stage9.meshAssetId()));
        } finally {
            owner.close();
        }
    }

    private static void shadowCanonicalQuadMatchesCfrAfterInstanceTransform() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SHADOW_KEY
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> null
        )) {
            Matrix4f pose = new Matrix4f().translation(4.0F, 5.0F, 6.0F)
                    .rotateY(0.37F).scale(1.5F, 0.75F, 2.0F);
            beginFrame(owner, GENERATION, 201L, 30.0D, -10.0D, 100.0D);
            owner.recordShadowPiece(
                    pose, 3.0F, 0.5F, 0.25F, -1.0F,
                    -1.0D, 0.125D, -2.0D, 2.0D, 1.0D, 1.0D, 0.625F
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "shadow did not compile");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.meshCount() == 1
                            && compiler.acceptPrepared(201L),
                    "shadow residency was not accepted");
            PrimitiveInstance primitive = compiler.framePrimitivePublication(201L)
                    .batch().primitives().get(0);
            MeshAsset mesh = mesh(delta, primitive.meshAssetId());

            RtShadowPayloadBuffer source = owner.shadowBuffer();
            float x0 = source.relativeX(0) + source.minX(0);
            float x1 = source.relativeX(0) + source.maxX(0);
            float y = source.relativeY(0) + source.minY(0);
            float z0 = source.relativeZ(0) + source.minZ(0);
            float z1 = source.relativeZ(0) + source.maxZ(0);
            float[][] local = {{x0, y, z0}, {x0, y, z1}, {x1, y, z1}, {x1, y, z0}};
            float radius = source.radius(0);
            float[][] expectedUv = {
                    {-x0 / (2.0F * radius) + 0.5F, -z0 / (2.0F * radius) + 0.5F},
                    {-x0 / (2.0F * radius) + 0.5F, -z1 / (2.0F * radius) + 0.5F},
                    {-x1 / (2.0F * radius) + 0.5F, -z1 / (2.0F * radius) + 0.5F},
                    {-x1 / (2.0F * radius) + 0.5F, -z0 / (2.0F * radius) + 0.5F}
            };
            UvTransform uv = primitive.renderState().uvTransform();
            FloatBuffer canonicalUv = mesh.textureCoordinates();
            for (int vertex = 0; vertex < 4; vertex++) {
                float expectedX = RtShadowCpuOracle.transformedX(
                        source, 0, local[vertex][0], local[vertex][1], local[vertex][2]
                ) + 30.0F;
                float expectedY = RtShadowCpuOracle.transformedY(
                        source, 0, local[vertex][0], local[vertex][1], local[vertex][2]
                ) - 10.0F;
                float expectedZ = RtShadowCpuOracle.transformedZ(
                        source, 0, local[vertex][0], local[vertex][1], local[vertex][2]
                ) + 100.0F;
                near(transformX(primitive, mesh, vertex), expectedX, "shadow x" + vertex);
                near(transformY(primitive, mesh, vertex), expectedY, "shadow y" + vertex);
                near(transformZ(primitive, mesh, vertex), expectedZ, "shadow z" + vertex);
                float u = canonicalUv.get(vertex * 2);
                float v = canonicalUv.get(vertex * 2 + 1);
                near(uv.transformU(u, v), expectedUv[vertex][0], "shadow u" + vertex);
                near(uv.transformV(u, v), expectedUv[vertex][1], "shadow v" + vertex);
            }
            near(primitive.surfaceVisibility(), 0.625F, "shadow alpha");
            check(!primitive.castsShadow(), "shadow receiver incorrectly casts another shadow");
        } finally {
            owner.close();
        }
    }

    private static void movingLocalMeshAndWorldTransformMatchCapturedFinalVertices() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithTextureLogicalKey(
                GENERATION, SPRITE_KEY_A
        );
        RtTransientFrameOwner owner = activeOwner();
        try (RtTransientSceneCompiler compiler = new RtTransientSceneCompiler(
                () -> resources, id -> sprite(GENERATION, id)
        )) {
            Matrix4f pose = new Matrix4f().translation(-8.0F, 6.0F, 12.0F)
                    .rotateZ(0.25F).scale(2.0F, 0.5F, 1.25F);
            beginFrame(owner, GENERATION, 301L, 100.0D, 50.0D, -25.0D);
            addMovingBlock(
                    owner, position(8, 9, 10), position(11, 12, 13), pose, SPRITE_A
            );
            owner.endFrame();
            check(compiler.publish(owner, owner.snapshot()), "moving block did not compile");
            RtTransientSceneDelta delta = compiler.preparedDelta();
            check(delta != null && delta.meshCount() == 1
                            && compiler.acceptPrepared(301L),
                    "moving-block residency was not accepted");
            PrimitiveInstance primitive = compiler.framePrimitivePublication(301L)
                    .batch().primitives().get(0);
            MeshAsset mesh = mesh(delta, primitive.meshAssetId());
            RtMovingBlockQuadScratch expected = quad(SPRITE_A);
            for (int vertex = 0; vertex < 4; vertex++) {
                int p = vertex * 3;
                near(mesh.positions().get(p), expected.positions[p], "moving local x" + vertex);
                near(mesh.positions().get(p + 1), expected.positions[p + 1],
                        "moving local y" + vertex);
                near(mesh.positions().get(p + 2), expected.positions[p + 2],
                        "moving local z" + vertex);
                Vector3f world = pose.transformPosition(
                        expected.positions[p], expected.positions[p + 1], expected.positions[p + 2],
                        new Vector3f()
                ).add(100.0F, 50.0F, -25.0F);
                near(transformX(primitive, mesh, vertex), world.x, "moving world x" + vertex);
                near(transformY(primitive, mesh, vertex), world.y, "moving world y" + vertex);
                near(transformZ(primitive, mesh, vertex), world.z, "moving world z" + vertex);
                check(mesh.vertexColorsRgba8().get(vertex)
                                == RtRgba8.fromArgb(expected.colors[vertex]),
                        "moving ARGB-to-RGBA conversion diverged");
            }
        } finally {
            owner.close();
        }
    }

    private static void assertSheetedDecalUv(MeshAsset mesh) {
        FloatBuffer positions = mesh.positions();
        FloatBuffer normals = mesh.normals();
        FloatBuffer uvs = mesh.textureCoordinates();
        for (int vertex = 0; vertex < mesh.vertexCount(); vertex++) {
            int p = vertex * 3;
            Vector3f projected = new Vector3f(
                    positions.get(p), positions.get(p + 1), positions.get(p + 2)
            );
            Direction face = Direction.getApproximateNearest(
                    normals.get(p), normals.get(p + 1), normals.get(p + 2)
            );
            projected.rotateY((float) Math.PI)
                    .rotateX(-(float) Math.PI * 0.5F)
                    .rotate(face.getRotation());
            near(uvs.get(vertex * 2), -projected.x, "breaking u" + vertex);
            near(uvs.get(vertex * 2 + 1), -projected.y, "breaking v" + vertex);
        }
    }

    private static void assertTranslation(
            PrimitiveInstance primitive, float x, float y, float z, String label
    ) {
        near(primitive.transform().element(3), x, label + " translation x");
        near(primitive.transform().element(7), y, label + " translation y");
        near(primitive.transform().element(11), z, label + " translation z");
    }

    private static MeshAsset mesh(RtTransientSceneDelta delta, long id) {
        for (int index = 0; index < delta.meshCount(); index++) {
            if (delta.mesh(index).id() == id) return delta.mesh(index);
        }
        throw new AssertionError("publication referenced an absent mesh " + id);
    }

    private static float transformX(PrimitiveInstance primitive, MeshAsset mesh, int vertex) {
        int p = vertex * 3;
        return primitive.transform().element(0) * mesh.positions().get(p)
                + primitive.transform().element(1) * mesh.positions().get(p + 1)
                + primitive.transform().element(2) * mesh.positions().get(p + 2)
                + primitive.transform().element(3);
    }

    private static float transformY(PrimitiveInstance primitive, MeshAsset mesh, int vertex) {
        int p = vertex * 3;
        return primitive.transform().element(4) * mesh.positions().get(p)
                + primitive.transform().element(5) * mesh.positions().get(p + 1)
                + primitive.transform().element(6) * mesh.positions().get(p + 2)
                + primitive.transform().element(7);
    }

    private static float transformZ(PrimitiveInstance primitive, MeshAsset mesh, int vertex) {
        int p = vertex * 3;
        return primitive.transform().element(8) * mesh.positions().get(p)
                + primitive.transform().element(9) * mesh.positions().get(p + 1)
                + primitive.transform().element(10) * mesh.positions().get(p + 2)
                + primitive.transform().element(11);
    }
}
