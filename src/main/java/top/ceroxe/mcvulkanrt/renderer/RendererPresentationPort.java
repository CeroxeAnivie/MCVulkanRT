package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;

/** Commands that transfer or retain visible-frame ownership. */
public interface RendererPresentationPort {
    boolean tryReplaceLevelRender(RenderTarget mainRenderTarget);
    boolean presentDeferredMinecraftVulkanFrame(RenderTarget mainRenderTarget);
    boolean retainRtOwnershipAfterBridgeFailure(RenderTarget mainRenderTarget, String failureStage);
}
