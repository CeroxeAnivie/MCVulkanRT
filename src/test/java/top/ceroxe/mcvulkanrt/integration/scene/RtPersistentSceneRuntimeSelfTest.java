package top.ceroxe.mcvulkanrt.integration.scene;

import java.nio.ByteBuffer;
import java.util.List;
import top.ceroxe.mcvulkanrt.integration.capture.RtMaterialBinding;
import top.ceroxe.mcvulkanrt.integration.capture.RtRasterSemantic;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrCamera;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrSection;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrTransform;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtVertexLayout;

/** Verifies that eager G2 retirements cannot leak a partial scene closure into G4. */
public final class RtPersistentSceneRuntimeSelfTest {
    private static final long SECTION_NODE = 41L;
    private static final long GEOMETRY_ID = RtTerrainCaptureRuntime.geometryIdentity(
            SECTION_NODE, RtTerrainCaptureRuntime.SOLID_LAYER);
    private static final RtVertexLayout LAYOUT =
            new RtVertexLayout(12, 0, -1, -1, -1, -1);
    private static final RtMaterialBinding MATERIAL =
            new RtMaterialBinding(1L, 7L, 0, 0.0F);

    private RtPersistentSceneRuntimeSelfTest() {
    }

    public static void main(String[] args) {
        check(RtPersistentSceneRuntime.enabled(),
                "runtime self-test requires the scene compiler profile");
        RtPersistentSceneRuntime.reset();

        RtPersistentSceneRuntime.submit(frame(1L, 1L, 1L, 1));
        RtPersistentSceneSnapshot accepted = RtPersistentSceneRuntime.snapshot();
        check(accepted != null && accepted.meshes().containsKey(GEOMETRY_ID),
                "complete stable IR was not published");

        RtPersistentSceneRuntime.reconcileSection(SECTION_NODE, 0);
        RtPersistentSceneSnapshot duringRebuild = RtPersistentSceneRuntime.snapshot();
        check(duringRebuild == accepted
                        && duringRebuild.meshes().containsKey(GEOMETRY_ID),
                "eager retirement exposed a partial G2 closure to downstream translation");

        RtPersistentSceneRuntime.submit(frame(2L, 2L, 2L, 9));
        RtPersistentSceneSnapshot replacement = RtPersistentSceneRuntime.snapshot();
        check(replacement != null && replacement != accepted
                        && replacement.meshes().get(GEOMETRY_ID).revision() == 2L,
                "next complete stable IR did not atomically replace the retained closure");

        RtPersistentSceneRuntime.reset();
        check(RtPersistentSceneRuntime.snapshot() == null,
                "world reset retained a downstream scene closure");
        System.out.println("PERSISTENT_SCENE_RUNTIME_PASS atomicClosure=true");
    }

    private static RtRenderIr frame(
            long frameSequence,
            long sceneRevision,
            long geometryRevision,
            int firstByte
    ) {
        RtRenderIrSection section = new RtRenderIrSection(
                GEOMETRY_ID,
                geometryRevision,
                RtTerrainCaptureRuntime.SOLID_LAYER,
                geometryRevision,
                LAYOUT.stride(),
                1,
                0,
                0,
                ByteBuffer.wrap(new byte[]{
                        (byte) firstByte, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12
                }),
                ByteBuffer.allocate(0),
                LAYOUT,
                MATERIAL,
                RtRasterSemantic.OPAQUE,
                RtRenderIrTransform.identity()
        );
        return new RtRenderIr(frameSequence, sceneRevision, camera(), List.of(section));
    }

    private static RtRenderIrCamera camera() {
        return new RtRenderIrCamera(new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        }, 0.0D, 64.0D, 0.0D);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
