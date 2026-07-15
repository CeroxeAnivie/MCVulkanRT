package top.ceroxe.mcvulkanrt.renderer.presentation.wsi;

/**
 * Tracks the WSI ownership interval that starts when a present request is
 * submitted and ends only when Vulkan later acquires that image again.
 *
 * <p>{@code vkQueuePresentKHR} returning success only confirms that the
 * request entered the present queue. It does not return the image to the
 * application. Treating that return as reusable-image credit can exhaust a
 * swapchain when a worker thread submits presents faster than the compositor
 * releases images. This ledger deliberately grants credit only at the next
 * successful {@code vkAcquireNextImageKHR} for the same image.</p>
 */
final class VulkanPresentImageLedger {
    private final long[] tokenByImage;
    private final int maximumOutstandingImages;
    private int outstandingImages;

    VulkanPresentImageLedger(int imageCount) {
        this(imageCount, imageCount - 1);
    }

    VulkanPresentImageLedger(int imageCount, int maximumOutstandingImages) {
        if (imageCount < 2) {
            throw new IllegalArgumentException("Vulkan present ledger requires at least two swapchain images");
        }
        if (maximumOutstandingImages <= 0 || maximumOutstandingImages >= imageCount) {
            throw new IllegalArgumentException("maximum outstanding WSI images must retain one acquire image");
        }
        tokenByImage = new long[imageCount];
        this.maximumOutstandingImages = maximumOutstandingImages;
    }

    int imageCount() {
        return tokenByImage.length;
    }

    int outstandingImages() {
        return outstandingImages;
    }

    /** Leaves the configured number of images outside the asynchronous present domain for WSI progress. */
    boolean hasAsyncPresentCredit() {
        return outstandingImages < maximumOutstandingImages;
    }

    long submitPresent(int imageIndex, long token) {
        requireImageIndex(imageIndex);
        if (token <= 0L) {
            throw new IllegalArgumentException("Vulkan present token must be positive");
        }
        if (!hasAsyncPresentCredit()) {
            return 0L;
        }
        if (tokenByImage[imageIndex] != 0L) {
            throw new IllegalStateException("swapchain image is submitted for present before reacquire: image=" + imageIndex);
        }
        tokenByImage[imageIndex] = token;
        outstandingImages++;
        return token;
    }

    /** Returns the token whose compositor ownership has ended, or zero for an untracked image. */
    long reacquireImage(int imageIndex) {
        requireImageIndex(imageIndex);
        long token = tokenByImage[imageIndex];
        if (token != 0L) {
            tokenByImage[imageIndex] = 0L;
            outstandingImages--;
            if (outstandingImages < 0) {
                throw new IllegalStateException("Vulkan present image credit underflow");
            }
        }
        return token;
    }

    private void requireImageIndex(int imageIndex) {
        if (imageIndex < 0 || imageIndex >= tokenByImage.length) {
            throw new IllegalArgumentException("swapchain image index is outside ledger: " + imageIndex);
        }
    }
}
