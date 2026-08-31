package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import top.ceroxe.rt.renderer.api.AccelerationStructureInstance;
import top.ceroxe.rt.renderer.api.AffineTransform3x4;

/** Stage 2/3 gate: stable BLAS identities and TLAS-only transform updates. */
public final class G3RetainedSceneSelfTest {
    private G3RetainedSceneSelfTest() {}

    public static void main(String[] args) {
        ByteBuffer vertices = ByteBuffer.allocate(G3Stage1SingleTriangle.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(-1).putFloat(-1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0)
                .putFloat(0).putFloat(1).putFloat(0).flip();
        G3Stage1SingleTriangle.Scene fixture = G3Stage1SingleTriangle.project(
                G3Stage1SingleTriangle.input(1, 7, vertices, 320, 200));
        try (G3RetainedScene scene = new G3RetainedScene(4, 0x5306_0000L)) {
            scene.begin();
            G3RetainedScene.GeometryPlan first = scene.geometry(fixture.contentIdentity(), fixture.geometry());
            require(first.changed() && first.build() != null, "first geometry did not stage BLAS build");
            AccelerationStructureInstance a = new AccelerationStructureInstance(first.resource(),
                    AffineTransform3x4.identity(), 0, 0xff, 0, false, false);
            G3RetainedScene.TlasPlan tlas = scene.instances(List.of(a));
            require(tlas.changed() && tlas.build() != null, "first scene did not stage TLAS build");
            scene.commit();
            require(scene.blasCount() == 1 && scene.tlasInstanceCount() == 1, "first scene was not retained");

            scene.begin();
            G3RetainedScene.GeometryPlan reused = scene.geometry(fixture.contentIdentity(), fixture.geometry());
            require(!reused.changed() && reused.resource().equals(first.resource()), "unchanged geometry rebuilt BLAS");
            AccelerationStructureInstance moved = new AccelerationStructureInstance(reused.resource(),
                    new AffineTransform3x4(1, 0, 0, 2, 0, 1, 0, 0, 0, 0, 1, 0), 0, 0xff, 0, false, false);
            G3RetainedScene.TlasPlan movedTlas = scene.instances(List.of(moved));
            require(movedTlas.changed() && movedTlas.build() != null, "transform change did not update TLAS");
            scene.commit();
            require(scene.blasCount() == 1 && scene.tlasInstanceCount() == 1, "transform update rebuilt geometry");

            scene.begin();
            G3RetainedScene.GeometryPlan sameGeometry = scene.geometry(fixture.contentIdentity(), fixture.geometry());
            AccelerationStructureInstance second = new AccelerationStructureInstance(sameGeometry.resource(),
                    new AffineTransform3x4(1, 0, 0, -2, 0, 1, 0, 0, 0, 0, 1, 0), 1, 0xff, 0, false, false);
            G3RetainedScene.TlasPlan two = scene.instances(List.of(moved, second));
            require(two.changed() && two.build() != null && two.build().instances().size() == 2,
                    "second transform did not produce two TLAS instances");
            scene.commit();
            require(scene.blasCount() == 1 && scene.tlasInstanceCount() == 2,
                    "two instances caused an unnecessary BLAS build");

            scene.begin();
            G3RetainedScene.GeometryPlan missingTlas = scene.geometry(fixture.contentIdentity(), fixture.geometry());
            expectFailure(scene::commit, "scene committed without a TLAS plan");
            scene.rollback();

            scene.begin();
            AccelerationStructureInstance overCapacity = new AccelerationStructureInstance(missingTlas.resource(),
                    AffineTransform3x4.identity(), 2, 0xff, 0, false, false);
            AccelerationStructureInstance overCapacity2 = new AccelerationStructureInstance(missingTlas.resource(),
                    AffineTransform3x4.identity(), 3, 0xff, 0, false, false);
            AccelerationStructureInstance overCapacity3 = new AccelerationStructureInstance(missingTlas.resource(),
                    AffineTransform3x4.identity(), 4, 0xff, 0, false, false);
            expectFailure(() -> scene.instances(List.of(moved, second, overCapacity, overCapacity2, overCapacity3)),
                    "instance list exceeded retained scene bound");
            scene.rollback();

            ByteBuffer changedBytes = ByteBuffer.allocate(G3Stage1SingleTriangle.VERTEX_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putFloat(-0.5f).putFloat(-1).putFloat(0).putFloat(1).putFloat(-1).putFloat(0)
                    .putFloat(0).putFloat(1).putFloat(0).flip();
            G3Stage1SingleTriangle.Scene changedFixture = G3Stage1SingleTriangle.project(
                    G3Stage1SingleTriangle.input(2, 7, changedBytes, 320, 200));
            scene.begin();
            G3RetainedScene.GeometryPlan changedGeometry = scene.geometry(fixture.contentIdentity(), changedFixture.geometry());
            require(changedGeometry.changed(), "changed geometry bytes reused the accepted BLAS");
            require(scene.retirements().size() == 1, "content replacement did not stage old BLAS retirement");
            scene.rollback();
            require(scene.blasCount() == 1 && scene.hasCommittedOutcome(), "rollback changed accepted scene");
        }
        System.out.println("G3_RETAINED_SCENE_OK stableBlas=true tlasTransformOnly=true rollback=true");
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static void expectFailure(Runnable action, String message) {
        try { action.run(); } catch (RuntimeException expected) { return; }
        throw new AssertionError(message);
    }
}
