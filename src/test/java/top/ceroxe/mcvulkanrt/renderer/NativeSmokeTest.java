package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.mcvulkanrt.bridge.CameraFrame;
import org.joml.Matrix4f;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class NativeSmokeTest {
    @Test void publishedRendererRunsAgainstMinecraftLwjgl() throws Exception {
        try (Renderer renderer = Renderer.open(RendererConfig.builder().temporalRendering(TemporalRenderingOptions.disabled()).build())) {
            var material = MaterialAsset.builder(1).baseColorRgba8(0xff0000ff)
                    .shadingModel(MaterialAsset.ShadingModel.UNLIT).doubleSided(true).build();
            var mesh = MeshAsset.triangles(1, new float[]{-5, -5, 0, 5, -5, 0, 0, 5, 0}, new int[]{0, 1, 2}, 1);
            long revision = renderer.apply(SceneTransaction.builder(1).upsert(material).upsert(mesh).build()).acceptedSceneRevision();
            CameraFrame capture = CameraFrame.create(1, 32, 32,
                    new Matrix4f().setPerspective((float)Math.toRadians(65), 1, 1000, .05f, true),
                    new Matrix4f().rotationZ(.1f), 0, 0, 2);
            var exact = ExactProjectionState.builder(32, 32)
                    .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                    .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                    .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                    .cameraToWorld(capture.cameraToWorld()).clipFromView(capture.projection()).build();
            var request = RenderFrameRequest.builder(1, 32, 32, CameraState.exactProjection(exact))
                    .minimumSceneRevision(revision).primitiveBatch(FramePrimitiveBatch.of(List.of(PrimitiveInstance.builder(1).build()))).build();
            var frame = FrameDelivery.render(renderer, request, Duration.ofSeconds(20));
            assertEquals(1, frame.frameSequence());
            assertEquals(revision, frame.renderedSceneRevision());
            int center = (16 * 32 + 16) * 4;
            var pixels = frame.pixels();
            assertTrue(Byte.toUnsignedInt(pixels.get(center)) > 150);
            assertTrue(Byte.toUnsignedInt(pixels.get(center + 1)) < 40);
            // Consume repeated slots before retirement, without a public immutable frame snapshot.
            for (long sequence = 2; sequence <= 4; sequence++) {
                var next = RenderFrameRequest.builder(sequence, 32, 32, CameraState.exactProjection(exact))
                        .minimumSceneRevision(revision).primitiveBatch(request.primitiveBatch()).build();
                assertTrue(FrameDelivery.present(renderer, next, Duration.ofSeconds(20), (view, width, height) -> {
                    assertTrue(view.isDirect());
                    assertTrue(view.isReadOnly());
                    assertEquals(32, width); assertEquals(32, height);
                    assertEquals(pixels.remaining(), view.remaining());
                    assertEquals(pixels, view);
                    return true;
                }));
                assertTrue(renderer.pollFrame().isEmpty(), "Scoped upload must consume its completion");
            }
            System.out.println("Published 5.0.0 native RT frame verified with Minecraft runtime: " + renderer.health());
        }
    }
}
