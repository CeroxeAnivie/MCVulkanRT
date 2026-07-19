package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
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
            synchronousWsiConfirmationConsumesTheStagedSequenceOnce();
            failedPresentDoesNotConfirmOrLeakTheStagedSequence();
            enqueueFailureRetainsTheSequenceForSynchronousFallback();
            asyncPresentConfirmsOnlySuccessfulVulkanResults();
            clientLifecycleRejectsStaleAsyncConfirmation();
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

    private static void synchronousWsiConfirmationConsumesTheStagedSequenceOnce() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(7L);

        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot()
                        .frameRate().uniquePresentations() == 0L,
                "main-target copy must not count before WSI present succeeds");
        require(VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation(),
                "successful synchronous WSI present must confirm its fresh sequence");
        require(!VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation(),
                "duplicate synchronous confirmation must not count the same outer frame twice");
        VulkanSurfaceFrameTransaction.beginFrame();
        require(!VulkanSurfaceFrameTransaction.stageFreshVisualSequence(7L),
                "a cached redraw of an already confirmed sequence must not enter WSI staging");
        require(!VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation(),
                "a cached redraw must leave the synchronous WSI mailbox empty");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot()
                        .frameRate().uniquePresentations() == 1L,
                "one WSI-confirmed sequence must produce exactly one visual-progress sample");
    }

    private static void failedPresentDoesNotConfirmOrLeakTheStagedSequence() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(8L);

        // A throwing synchronous present never calls the confirmation boundary.
        VulkanSurfaceFrameTransaction.beginFrame();
        require(!VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation(),
                "a failed prior present must not leak its staged sequence into the next frame");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot()
                        .frameRate().uniquePresentations() == 0L,
                "a failed WSI present must not advance confirmed visual progress");
    }

    private static void enqueueFailureRetainsTheSequenceForSynchronousFallback() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(9L);

        // An enqueue rejection deliberately does not transfer the staged lifecycle token.
        require(VulkanSurfaceFrameTransaction.confirmSynchronousWsiPresentation(),
                "async enqueue failure must leave the sequence for Minecraft's synchronous fallback");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().queuedVisualSequences() == 0L,
                "a rejected async enqueue must not claim queued ownership");
    }

    private static void asyncPresentConfirmsOnlySuccessfulVulkanResults() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(10L);
        VulkanSurfaceFrameTransaction.markStagedVisualTokenQueued(
                VulkanSurfaceFrameTransaction.stagedVisualToken()
        );
        require(VulkanPresentScheduler.confirmVisualPresentationForResult(VK10.VK_SUCCESS, 10L),
                "VK_SUCCESS must confirm the queued visual sequence");
        require(!VulkanPresentScheduler.confirmVisualPresentationForResult(VK10.VK_SUCCESS, 10L),
                "duplicate async success must be de-duplicated by frame sequence");

        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(11L);
        VulkanSurfaceFrameTransaction.markStagedVisualTokenQueued(
                VulkanSurfaceFrameTransaction.stagedVisualToken()
        );
        require(VulkanPresentScheduler.confirmVisualPresentationForResult(
                        KHRSwapchain.VK_SUBOPTIMAL_KHR, 11L
                ), "VK_SUBOPTIMAL_KHR still presents and must confirm visual progress");

        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(12L);
        VulkanSurfaceFrameTransaction.markStagedVisualTokenQueued(
                VulkanSurfaceFrameTransaction.stagedVisualToken()
        );
        require(!VulkanPresentScheduler.confirmVisualPresentationForResult(
                        KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR, 12L
                ), "failed async present must not confirm visual progress");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot()
                        .frameRate().uniquePresentations() == 2L,
                "only successful and suboptimal async presents may advance progress");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().queuedVisualSequences() == 3L,
                "every accepted async token must retain queued ownership even if WSI later fails");
    }

    private static void clientLifecycleRejectsStaleAsyncConfirmation() {
        VulkanSurfaceFrameTransaction.resetForTest();
        VulkanSurfaceFrameTransaction.beginFrame();
        VulkanSurfaceFrameTransaction.stageFreshVisualSequence(13L);
        VulkanSurfaceFrameTransaction.QueuedVisualToken staleToken =
                VulkanSurfaceFrameTransaction.stagedVisualToken();
        VulkanSurfaceFrameTransaction.markStagedVisualTokenQueued(staleToken);
        long previousGeneration = staleToken.lifecycleGeneration();

        VulkanSurfaceFrameTransaction.resetClientLifecycle();
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().lifecycleGeneration()
                        > previousGeneration,
                "client reset must publish a strictly newer WSI ownership generation");
        require(!VulkanSurfaceFrameTransaction.confirmQueuedWsiPresentation(staleToken),
                "an old present worker must not publish progress into a new client generation");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot()
                        .frameRate().uniquePresentations() == 0L,
                "stale async completion must leave the new generation visually empty");
        require(VulkanSurfaceFrameTransaction.wsiVisualProgressSnapshot().queuedVisualSequences() == 0L,
                "stale queued ownership must remain attributed to its retired generation");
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
