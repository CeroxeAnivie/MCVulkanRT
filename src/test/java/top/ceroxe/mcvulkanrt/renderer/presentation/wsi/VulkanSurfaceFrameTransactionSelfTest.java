package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;

/** Verifies the ownership state machine used for UE-style delayed Vulkan acquire. */
public final class VulkanSurfaceFrameTransactionSelfTest {
    private static final String DELAY_PROPERTY = MinecraftFramePacingPolicy.DELAY_VULKAN_BACKBUFFER_ACQUIRE_PROPERTY;

    private VulkanSurfaceFrameTransactionSelfTest() {
    }

    public static void main(String[] args) {
        String previousDelay = System.getProperty(DELAY_PROPERTY);
        try {
            System.setProperty(DELAY_PROPERTY, "true");
            defersOnlyCommittedVulkanFrames();
            lateSuccessClearsTheDeferredOwnership();
            lateSuccessExposesExactlyOnePresentationBoundary();
            lateFailureClearsTheDeferredOwnership();
            unavailableImageClearsWithoutReconfigureOwnership();
            unavailableImageRejectsPartialSurfaceOwnership();
            nextFrameCannotInheritDeferredOwnership();
            successfulLateAcquireRetainsTheSurfaceTransaction();
            System.out.println("VulkanSurfaceFrameTransactionSelfTest passed");
        } finally {
            restoreProperty(DELAY_PROPERTY, previousDelay);
            VulkanSurfaceFrameTransaction.resetForTest();
        }
    }

    private static void defersOnlyCommittedVulkanFrames() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(!VulkanSurfaceFrameTransaction.deferInitialAcquire(false, true),
                "a non-Vulkan surface must retain Minecraft's original early acquire");
        require(!VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "a non-Vulkan surface must not create delayed ownership");
        require(!VulkanSurfaceFrameTransaction.deferInitialAcquire(true, false),
                "RT warmup must retain Minecraft's original early acquire");
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true),
                "a committed RT Vulkan frame must defer acquire to the final copy boundary");
        require(VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "the deferred frame must explicitly own one late acquire obligation");
    }

    private static void lateSuccessClearsTheDeferredOwnership() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.recordLateAcquireAttempt();
        VulkanSurfaceFrameTransaction.recordLateAcquireSuccess();
        require(!VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "a successful late acquire must not be retried before present");
    }

    private static void lateFailureClearsTheDeferredOwnership() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.recordLateAcquireAttempt();
        VulkanSurfaceFrameTransaction.recordLateAcquireFailure();
        require(!VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "a failed late acquire must leave recovery to Minecraft's next configure frame");
    }

    private static void lateSuccessExposesExactlyOnePresentationBoundary() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.recordLateAcquireSuccess();
        require(VulkanSurfaceFrameTransaction.consumeLateAcquirePresentationBoundary(),
                "a successful late acquire must expose one mailbox copy boundary");
        require(!VulkanSurfaceFrameTransaction.consumeLateAcquirePresentationBoundary(),
                "the mailbox copy boundary must not be consumed twice by duplicate blit hooks");
    }

    private static void unavailableImageClearsWithoutReconfigureOwnership() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.recordLateAcquireAttempt();
        VulkanSurfaceFrameTransaction.recordNonBlockingLateAcquireResult(1, 0L, 1);
        require(VulkanSurfaceFrameTransaction.completeLateAcquireUnavailable(false),
                "VK_NOT_READY must complete as an explicit unacquired frame");
        require(!VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "an unavailable image must not leak deferred ownership into the next frame");
    }

    private static void unavailableImageRejectsPartialSurfaceOwnership() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.recordNonBlockingLateAcquireResult(1, 0L, 1);
        boolean rejected = false;
        try {
            VulkanSurfaceFrameTransaction.completeLateAcquireUnavailable(true);
        } catch (IllegalStateException expected) {
            rejected = true;
        }
        require(rejected, "VK_NOT_READY must never coexist with an acquired GpuSurface image");
    }

    private static void nextFrameCannotInheritDeferredOwnership() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true), "setup must defer acquire");
        VulkanSurfaceFrameTransaction.beginFrame();
        require(!VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "the next outer frame must discard an abandoned deferred acquire obligation");
    }

    private static void successfulLateAcquireRetainsTheSurfaceTransaction() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        require(VulkanSurfaceFrameTransaction.deferInitialAcquire(true, true),
                "a committed RT Vulkan frame must retain one complete MC-owned WSI transaction");
        require(VulkanSurfaceFrameTransaction.requiresLateAcquire(),
                "the final copy boundary must acquire the image that MC will present in this same frame");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void restoreProperty(String property, String previousValue) {
        if (previousValue == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, previousValue);
        }
    }
}
