package top.ceroxe.mcvulkanrt.renderer;

/** Verifies the capability-clamped Vulkan viewport queue request policy. */
public final class VulkanSwapchainImagePolicySelfTest {
    private static final String DEPTH_PROPERTY =
            MinecraftFramePacingPolicy.VULKAN_SWAPCHAIN_IMAGE_COUNT_PROPERTY;
    private static final String ASYNC_PRESENT_PROPERTY =
            MinecraftFramePacingPolicy.ASYNC_VULKAN_PRESENT_PROPERTY;
    private VulkanSwapchainImagePolicySelfTest() {
    }

    public static void main(String[] args) {
        String previousDepth = System.getProperty(DEPTH_PROPERTY);
        String previousAsyncPresent = System.getProperty(ASYNC_PRESENT_PROPERTY);
        try {
            asyncPresentRequiresExplicitOptIn();
            disabledModePreservesMinecraftDepth();
            highPerformanceModeUsesFiveImageTarget();
            capabilityMaximumClampsRequestedDepth();
            zeroCapabilityMaximumRemainsUnbounded();
            malformedOrNonPositivePropertyUsesSafeDefault();
            rejectsInvalidCapabilityRange();
            System.out.println("VulkanSwapchainImagePolicySelfTest passed");
        } finally {
            MinecraftFramePacingPolicy.restoreProperty(DEPTH_PROPERTY, previousDepth);
            MinecraftFramePacingPolicy.restoreProperty(ASYNC_PRESENT_PROPERTY, previousAsyncPresent);
        }
    }

    private static void asyncPresentRequiresExplicitOptIn() {
        System.clearProperty(ASYNC_PRESENT_PROPERTY);
        require(!MinecraftFramePacingPolicy.asyncVulkanPresentEnabled(),
                "dedicated WSI queue must stay disabled unless a validation run explicitly enables it");
        System.setProperty(ASYNC_PRESENT_PROPERTY, "true");
        require(MinecraftFramePacingPolicy.asyncVulkanPresentEnabled(),
                "explicit property must retain the isolated experimental path");
    }

    private static void disabledModePreservesMinecraftDepth() {
        System.setProperty(DEPTH_PROPERTY, "9");
        MinecraftFramePacingPolicy.VulkanSwapchainImageRequest request =
                MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(2, 0, false);
        require(!request.rtDepthExpansionEnabled(), "disabled mode must not expand Minecraft's queue");
        require(request.policyRequestedImages() == 3, "disabled mode must preserve Minecraft's three-image request");
        require(request.selectedMinimumImages() == 3, "disabled mode must retain a valid baseline request");
    }

    private static void highPerformanceModeUsesFiveImageTarget() {
        System.clearProperty(DEPTH_PROPERTY);
        MinecraftFramePacingPolicy.VulkanSwapchainImageRequest request =
                MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(2, 0, true);
        require(request.rtDepthExpansionEnabled(), "1000 FPS smoke must enable RT display queue expansion");
        require(request.policyRequestedImages() == 5, "default RT queue target must be five images");
        require(request.selectedMinimumImages() == 5, "unbounded capability must retain the RT target");
    }

    private static void capabilityMaximumClampsRequestedDepth() {
        System.setProperty(DEPTH_PROPERTY, "8");
        MinecraftFramePacingPolicy.VulkanSwapchainImageRequest request =
                MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(2, 4, true);
        require(request.selectedMinimumImages() == 4, "surface maximum must cap the RT request");
    }

    private static void zeroCapabilityMaximumRemainsUnbounded() {
        System.setProperty(DEPTH_PROPERTY, "7");
        MinecraftFramePacingPolicy.VulkanSwapchainImageRequest request =
                MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(3, 0, true);
        require(request.selectedMinimumImages() == 7, "zero Vulkan maximum means no capability ceiling");
    }

    private static void malformedOrNonPositivePropertyUsesSafeDefault() {
        System.setProperty(DEPTH_PROPERTY, "not-a-number");
        require(MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(2, 0, true).selectedMinimumImages() == 5,
                "malformed property must use the default RT target");
        System.setProperty(DEPTH_PROPERTY, "0");
        require(MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(2, 0, true).selectedMinimumImages() == 5,
                "non-positive property must use the default RT target");
    }

    private static void rejectsInvalidCapabilityRange() {
        boolean rejected = false;
        try {
            MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(4, 3, true);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        require(rejected, "invalid Vulkan capability range must fail before creating a swapchain");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
