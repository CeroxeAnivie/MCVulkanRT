package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;

/** Verifies explicit client lifecycle reset boundaries for bridge and WSI state. */
public final class RendererClientLifecycleSelfTest {
    private RendererClientLifecycleSelfTest() {
    }

    public static void main(String[] args) {
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        long firstGeneration = VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().lifecycleGeneration();
        if (!VulkanSurfaceFrameTransaction.stageFreshVisualSequence(7L)) {
            throw new AssertionError("fresh WSI sequence must be stageable after client reset");
        }
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        long secondGeneration = VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().lifecycleGeneration();
        if (secondGeneration <= firstGeneration) {
            throw new AssertionError("client reset must replace, not mutate, the WSI lifecycle generation");
        }
        if (!VulkanSurfaceFrameTransaction.stageFreshVisualSequence(0L)) {
            throw new AssertionError("client reset must clear the highest staged sequence");
        }
        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        System.out.println("RendererClientLifecycleSelfTest passed");
    }
}
