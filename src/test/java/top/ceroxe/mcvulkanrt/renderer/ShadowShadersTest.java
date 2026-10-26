package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class ShadowShadersTest {
    @Test void publishedProgramTracesLocalOcclusionAndReceivesUpdatedData() throws Exception {
        try (var renderer = Renderer.open(TerrainRenderer.configuration())) {
            // Camera sees a receiver at z=0. A side blocker crosses the ray to the emitter,
            // while leaving the center camera ray clear.
            var material = MaterialAsset.builder(1).doubleSided(true).build();
            var surface = MeshAsset.builder(1, new float[]{-5,-5,0, 5,-5,0, 5,5,0, -5,5,0},
                    new int[]{0,1,2, 2,3,0}, new long[]{1,1})
                    .lightmapCoordinates(new float[]{1,0, 1,0, 1,0, 1,0}).build();
            var blocker = MeshAsset.triangles(2, new float[]{-1.8f,-2,1, -.4f,-2,1, -.4f,2,1, -1.8f,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            var backFace = MeshAsset.triangles(3, new float[]{-5,-5,3, 5,-5,3, 5,5,3, -5,5,3},
                    new int[]{2,1,0, 0,3,2}, 1);
            long revision = renderer.apply(SceneTransaction.builder(1).upsert(material).upsert(surface).upsert(blocker).upsert(backFace)
                    .upsert(SceneInstance.builder(1, 1).visibilityMask(3)
                            .renderState(InstanceRenderState.builder().objectMask(1).build()).build())
                    .upsert(SceneInstance.builder(2, 2).visibilityMask(3).build())
                    .upsert(SceneInstance.builder(3, 3).visibilityMask(1).build()).build()).acceptedSceneRevision();
            var camera = CameraFrame.create(1, 32, 32,
                    new Matrix4f().setPerspective((float)Math.toRadians(65), 1, 1000, .05f, true),
                    new Matrix4f(), 0, 0, 4);
            var projection = ExactProjectionState.builder(32,32)
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
            var lights = new BlockLightIndex();
            var surfaces = new SurfaceVisibility();
            int receiverKey = surfaces.allocate();
            surfaces.begin(); surfaces.select(receiverKey, 1);
            var surfaceData = surfaces.finish();
            int[] center = new int[3];
            for (int i = 0; i < 3; i++) {
                if (i == 1) lights.set(-3, 0, 2, 15);
                if (i == 2) lights.clear();
                var data = new ResourceData(ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN));
                var request = RenderFrameRequest.builder(i + 1, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(data, surfaceData)).build();
                var frame = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
                assertEquals(revision, frame.renderedSceneRevision());
                center[i] = Byte.toUnsignedInt(frame.pixels().get((16 * 32 + 16) * 4));
            }
            assertEquals(255, center[0], "No emitters must preserve native lighting");
            assertTrue(center[1] < 100, "An actual blocker must darken the receiver: " + center[1]);
            assertEquals(255, center[2], "Removed source must not leave stale application data");
            lights.set(-3, 0, 2, 15);
            for (int i = 0; i < 2; i++) {
                surfaces.begin();
                if (i == 0) surfaces.select(receiverKey, .5f);
                var selection = RenderFrameRequest.builder(4 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaces.finish())).build();
                var frame = FrameDelivery.render(renderer, selection, Duration.ofSeconds(30));
                int value = Byte.toUnsignedInt(frame.pixels().get((16 * 32 + 16) * 4));
                assertEquals(revision, frame.renderedSceneRevision(), "Selection/fade must not revise scene geometry");
                if (i == 0) assertTrue(value > 140 && value < 180, "Half fade must preserve shadow strength: " + value);
                else assertEquals(255, value, "Hidden receiver must be ignored by the actual primary RT ray");
            }
            // Replacing geometry under a stable section identity must update the actual BLAS,
            // without rewriting the unchanged instance. Then restore it before retirement.
            var movedBlocker = MeshAsset.triangles(2, new float[]{10,-2,1, 12,-2,1, 12,2,1, 10,2,1},
                    new int[]{0,1,2, 2,3,0}, 1);
            for (int i = 0; i < 2; i++) {
                revision = renderer.apply(SceneTransaction.builder(2 + i).upsert(i == 0 ? movedBlocker : blocker)
                        .build()).acceptedSceneRevision();
                var replacement = RenderFrameRequest.builder(6 + i, 32, 32, CameraState.exactProjection(projection))
                        .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                                ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData)).build();
                var updated = FrameDelivery.render(renderer, replacement, Duration.ofSeconds(30));
                int value = Byte.toUnsignedInt(updated.pixels().get((16 * 32 + 16) * 4));
                assertEquals(revision, updated.renderedSceneRevision());
                if (i == 0) assertTrue(value > 150, "Stable-ID geometry move must uncover receiver: " + value);
                else assertTrue(value < 100, "Stable-ID geometry restore must block receiver: " + value);
            }
            revision = renderer.apply(SceneTransaction.builder(4).removeInstance(2).removeMesh(2).build()).acceptedSceneRevision();
            var request = RenderFrameRequest.builder(8, 32, 32, CameraState.exactProjection(projection))
                    .minimumSceneRevision(revision).shaderData(List.of(new ResourceData(
                            ByteBuffer.wrap(lights.pack().bytes()).order(ByteOrder.LITTLE_ENDIAN)), surfaceData)).build();
            var unblocked = FrameDelivery.render(renderer, request, Duration.ofSeconds(30));
            assertTrue(Byte.toUnsignedInt(unblocked.pixels().get((16 * 32 + 16) * 4)) > 150,
                    "Removing the actual blocker must restore direct local illumination");
            System.out.println("PUBLIC_SCENE_LOCAL_OCCLUSION_OK: " + java.util.Arrays.toString(center));
        }
    }
}
