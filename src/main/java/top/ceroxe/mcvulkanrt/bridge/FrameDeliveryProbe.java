package top.ceroxe.mcvulkanrt.bridge;

import net.fabricmc.loader.api.FabricLoader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Delivers the composited frame through DXGI for optional frame generation. */
public final class FrameDeliveryProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger(FrameDeliveryProbe.class);
    private static final FrameGenerationRuntime RUNTIME = FrameGenerationRuntime.resolve(System.getProperties(),
            () -> FabricLoader.getInstance().getGameDir());
    public static final boolean FG_REQUESTED = RUNTIME.requested();
    private static boolean available = RUNTIME.available();
    public static boolean available() { return available; }
    private static final long RESIZE_SETTLE_NS = 180_000_000L;
    private static FrameDeliveryProbe current;
    private static final FramePresentationStats presentation = new FramePresentationStats(RUNTIME.status());

    public record Snapshot(double renderFps, double presentFps, double generatedFps, boolean sampled,
                           boolean generating, String fg, String backend) {}
    public static Snapshot stats() { return presentation.snapshot(); }
    public static boolean isGenerating() { return stats().generating(); }
    public record Totals(long focusedPresents, long generatedFrames) {}
    public static Totals totals() { return presentation.totals(); }

    private long bridge;
    private boolean failed;
    private int width;
    private int height;
    private int requestedWidth, requestedHeight;
    private long lastResize;
    private boolean openGlVisible;
    private long delivered;
    private long[] deliveryStages;
    private boolean measuredDeliveryUnavailable;

    public boolean canPresent(int width, int height) {
        return !failed && bridge != 0 && this.width == width && this.height == height
                && requestedWidth == width && requestedHeight == height;
    }

    static boolean canCapture(int width, int height) {
        return current != null && current.canPresent(width, height);
    }

    public boolean present(int texture, int width, int height, boolean vsync) {
        if (!canPresent(width, height)) return false;
        try {
            boolean fg = FrameGenerationInputs.ready(width, height);
            long started = ComponentTiming.start();
            int result = deliverFrame(texture, vsync, fg ? FrameGenerationInputs.depth() : 0,
                    fg ? FrameGenerationInputs.motion() : 0, fg ? FrameGenerationInputs.hudless() : 0,
                    fg ? FrameGenerationInputs.constants() : null);
            ComponentTiming.end("frameDelivery.present", started);
            openGlVisible = false;
            presentation.record(result, System.nanoTime());
            if (++delivered == 1 || delivered % 600 == 0) {
                LOGGER.info("DXGI frame delivery: {} frames, {}x{}", delivered, width, height);
            }
            return true;
        } catch (LinkageError | RuntimeException failure) {
            fail(failure);
            return false;
        }
    }

    private int deliverFrame(int texture, boolean vsync, int depth, int motion, int hudless, float[] constants) {
        if (!measuredDeliveryUnavailable && FrameDeliveryTiming.isRecording()) {
            if (deliveryStages == null) deliveryStages = new long[FrameDeliveryTiming.FIELD_COUNT];
            var timing = new FrameDeliveryTiming();
            try {
                int result = deliverMeasured(bridge, texture, vsync, depth, motion, hudless, constants, deliveryStages);
                timing.finish(deliveryStages);
                return result;
            } catch (UnsatisfiedLinkError missing) {
                measuredDeliveryUnavailable = true;
                LOGGER.warn("Frame delivery stage timing is unavailable in the installed native bridge");
            }
        }
        return deliver(bridge, texture, vsync, depth, motion, hudless, constants);
    }

    /** Called after the original swap, so the parent already has a frame before hiding the DXGI child. */
    public void afterOpenGlPresent(long hwnd, int width, int height, boolean sizeMismatch) {
        if (!available) return;
        try {
            if (bridge == 0) {
                Library.load();
                bridge = open(hwnd, width, height, RUNTIME.sdk().toString());
                current = this;
                this.width = requestedWidth = width;
                this.height = requestedHeight = height;
                openGlVisible = true;
                presentation.openGl(sizeMismatch ? "尺寸不匹配" : "等待交付");
                return;
            }
            long now = System.nanoTime();
            if (requestedWidth != width || requestedHeight != height) {
                requestedWidth = width;
                requestedHeight = height;
                lastResize = now;
            }
            if (!openGlVisible) {
                useOpenGl(bridge, 0, 0);
                openGlVisible = true;
            }
            boolean resizing = this.width != width || this.height != height;
            presentation.openGl(resizing ? "窗口尺寸调整" : sizeMismatch ? "尺寸不匹配" : "等待交付");
            if (resizing && now - lastResize >= RESIZE_SETTLE_NS) {
                useOpenGl(bridge, width, height);
                this.width = width;
                this.height = height;
            }
        } catch (LinkageError | RuntimeException failure) {
            fail(failure);
        }
    }

    public static void beforeInput() { markFrameStage(true); }
    public static void beforeRender() { markFrameStage(false); }

    private static void markFrameStage(boolean input) {
        FrameDeliveryProbe probe = current;
        if (!FG_REQUESTED || probe == null || probe.openGlVisible) return;
        try {
            if (input) {
                beginInput(probe.bridge);
            } else beginRender(probe.bridge);
        } catch (LinkageError | RuntimeException failure) {
            probe.fail(failure);
        }
    }

    private void fail(Throwable failure) {
        failed = true;
        available = false;
        close();
        presentation.openGl("交付失败，已回退");
        LOGGER.warn("DXGI frame delivery stopped; restoring OpenGL presentation", failure);
    }

    public void close() {
        if (current == this) current = null;
        if (bridge != 0) {
            destroy(bridge);
            bridge = 0;
        }
        openGlVisible = false;
        if (available) presentation.openGl("等待交付");
    }

    private static final class Library {
        static {
            System.load(RUNTIME.bridge().toString());
        }

        static void load() {}
    }

    private static native long open(long hwnd, int width, int height, String sdkPath);
    private static native int deliver(long bridge, int texture, boolean vsync, int depth, int motion, int hudless, float[] constants);
    private static native int deliverMeasured(long bridge, int texture, boolean vsync, int depth, int motion, int hudless,
                                              float[] constants, long[] stages);
    private static native void beginInput(long bridge);
    private static native void beginRender(long bridge);
    private static native void useOpenGl(long bridge, int resizeWidth, int resizeHeight);
    private static native void destroy(long bridge);
}
