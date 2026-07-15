package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

/** Verifies that only a later acquire, never present submission completion, returns WSI image credit. */
public final class VulkanPresentImageLedgerSelfTest {
    private VulkanPresentImageLedgerSelfTest() {
    }

    public static void main(String[] args) {
        retainsCreditUntilTheSameImageIsReacquired();
        reservesOneImageForSwapchainForwardProgress();
        canUseAConservativeSingleImageValidationLane();
        rejectsDuplicateImageSubmissionBeforeReacquire();
        System.out.println("VulkanPresentImageLedgerSelfTest passed");
    }

    private static void retainsCreditUntilTheSameImageIsReacquired() {
        VulkanPresentImageLedger ledger = new VulkanPresentImageLedger(5);
        require(ledger.submitPresent(2, 41L) == 41L, "initial present must consume one image credit");
        require(ledger.outstandingImages() == 1, "present return cannot release image credit");
        require(ledger.reacquireImage(3) == 0L, "an unrelated untracked image must not release credit");
        require(ledger.outstandingImages() == 1, "only the same image acquire may release credit");
        require(ledger.reacquireImage(2) == 41L, "same-image acquire must return the submitted token");
        require(ledger.outstandingImages() == 0, "same-image acquire must return exactly one credit");
    }

    private static void reservesOneImageForSwapchainForwardProgress() {
        VulkanPresentImageLedger ledger = new VulkanPresentImageLedger(5);
        for (int image = 0; image < 4; image++) {
            require(ledger.submitPresent(image, image + 1L) != 0L, "reserve policy must admit four of five images");
        }
        require(!ledger.hasAsyncPresentCredit(), "one image must remain outside asynchronous ownership");
        require(ledger.submitPresent(4, 5L) == 0L, "reserve image must reject async enqueue until a tracked image reacquires");
        require(ledger.reacquireImage(1) == 2L, "reacquire must release a tracked token");
        require(ledger.submitPresent(4, 5L) == 5L, "released credit must admit the next image");
    }

    private static void canUseAConservativeSingleImageValidationLane() {
        VulkanPresentImageLedger ledger = new VulkanPresentImageLedger(5, 1);
        require(ledger.submitPresent(0, 1L) == 1L, "single-image validation lane must accept its first token");
        require(ledger.submitPresent(1, 2L) == 0L, "unreacquired token must block every later async present");
        require(ledger.reacquireImage(0) == 1L, "the original image acquire must return validation credit");
        require(ledger.submitPresent(1, 2L) == 2L, "returned validation credit must admit the next token");
    }

    private static void rejectsDuplicateImageSubmissionBeforeReacquire() {
        VulkanPresentImageLedger ledger = new VulkanPresentImageLedger(3);
        require(ledger.submitPresent(0, 1L) == 1L, "first image submission must succeed");
        boolean rejected = false;
        try {
            ledger.submitPresent(0, 2L);
        } catch (IllegalStateException expected) {
            rejected = true;
        }
        require(rejected, "an image must not be presented twice before Vulkan reacquires it");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
