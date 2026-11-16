package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;

/** Preserve existing visual assertions while exercising API 8 native lighting. */
final class FrameDelivery {
    private FrameDelivery() { }
    static FrameSnapshot render(NativeTestRenderer renderer,NativeTestFrame request,Duration timeout) throws Exception {
        return renderer.render(request,timeout);
    }
    static FrameSnapshot render(NativeTestRenderer renderer,RenderFrameRequest request,Duration timeout) throws Exception {
        return renderer.render(request,timeout);
    }
}
