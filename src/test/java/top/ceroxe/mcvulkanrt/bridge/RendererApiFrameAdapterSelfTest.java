package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.runtime.FrameFacts;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.api.LightmapState;
import top.ceroxe.mcvulkanrt.renderer.api.DistanceFogState;

/** Exact camera projection and lightmap admission gate for the public frame adapter. */
public final class RendererApiFrameAdapterSelfTest {
    private RendererApiFrameAdapterSelfTest() {
    }

    public static void main(String[] arguments) {
        LightmapState lightmap = new LightmapState(7L, new int[LightmapState.ENTRY_COUNT]);
        DistanceFogState fog = new DistanceFogState(
                0.1F, 0.2F, 0.3F, 0.75F,
                -8.0F, 12.0F, 48.0F, 64.0F
        );
        FrameFacts facts = RendererApiFrameAdapter.adapt(frame(1.0F, 2.0F), lightmap, fog);
        require(facts != null, "complete frame facts were rejected");
        require(facts.camera().tanHalfFovX() == 1.0F && facts.camera().tanHalfFovY() == 0.5F,
                "projection matrix terms were not converted to FOV tangents");
        require(facts.lightmap() == lightmap, "adapter replaced the authoritative lightmap generation");
        require(facts.fog() == fog, "adapter replaced the authoritative fog generation");
        require(RendererApiFrameAdapter.adapt(frame(0.0F, 2.0F), lightmap, fog) == null,
                "missing horizontal projection must not use a guessed FOV");
        require(RendererApiFrameAdapter.adapt(frame(1.0F, 2.0F), null, fog) == null,
                "frame must wait for an observed source lightmap");
        require(RendererApiFrameAdapter.adapt(frame(1.0F, 2.0F), lightmap, null) == null,
                "frame must wait for observed source fog");
        System.out.println("RendererApiFrameAdapterSelfTest passed");
    }

    private static RendererFrameState frame(float projection00, float projection11) {
        return new RendererFrameState(
                9L, true, 1920, 1080,
                10.0D, 64.0D, -3.0D,
                0.0F, 0.0F,
                0.0F, 0.0F, -1.0F,
                1.0F, 0.0F, 0.0F,
                0.0F, 1.0F, 0.0F,
                projection00, projection11, 0.0F, 0.0F, 0.0F, 0.0F,
                false, true
        );
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
