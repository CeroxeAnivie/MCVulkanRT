package top.ceroxe.mcvulkanrt.bridge;

import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Delivers the composited frame through DXGI for optional frame generation. */
public final class FrameDeliveryProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger(FrameDeliveryProbe.class);
    private static final boolean HAS_BRIDGE = System.getProperty("mcvulkanrt.frameDeliveryProbe") != null;
    public static final boolean FG_REQUESTED = HAS_BRIDGE && Boolean.getBoolean("mcvulkanrt.frameGeneration")
            && System.getProperty("mcvulkanrt.frameGenerationSdk") != null;
    private static final long RESIZE_SETTLE_NS = 180_000_000L;
    private static FrameDeliveryProbe current;
    private static volatile Snapshot stats = openGlSnapshot("等待交付");
    private static long focusedPresents, generatedFrames;

    public record Snapshot(double renderFps, double presentFps, double generatedFps, String fg, String backend) {}
    public static Snapshot stats() { return stats; }
    public static boolean isGenerating() { return stats.generatedFps() > 0 && stats.fg().equals("2× 生效"); }
    public record Totals(long focusedPresents, long generatedFrames) {}
    public static Totals totals() { return new Totals(focusedPresents, generatedFrames); }

    private long bridge;
    private boolean failed;
    private int width;
    private int height;
    private int requestedWidth, requestedHeight;
    private long lastResize;
    private boolean openGlVisible;
    private long delivered;
    private long sampleStart;
    private int sampleRendered, sampleGenerated;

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
            int result = deliver(bridge, texture, vsync, fg ? FrameGenerationInputs.depth() : 0,
                    fg ? FrameGenerationInputs.motion() : 0, fg ? FrameGenerationInputs.hudless() : 0,
                    fg ? FrameGenerationInputs.constants() : null);
            ComponentTiming.end("frameDelivery.present", started);
            openGlVisible = false;
            record(result);
            if (++delivered == 1 || delivered % 600 == 0) {
                LOGGER.info("DXGI frame delivery: {} frames, {}x{}", delivered, width, height);
            }
            return true;
        } catch (LinkageError | RuntimeException failure) {
            fail(failure);
            return false;
        }
    }

    /** Called after the original swap, so the parent already has a frame before hiding the DXGI child. */
    public void afterOpenGlPresent(long hwnd, int width, int height, boolean sizeMismatch) {
        if (failed) return;
        try {
            if (bridge == 0) {
                Library.load();
                String sdk = Path.of(System.getProperty("mcvulkanrt.frameGenerationSdk")).toAbsolutePath().toString();
                bridge = open(hwnd, width, height, sdk);
                current = this;
                this.width = requestedWidth = width;
                this.height = requestedHeight = height;
                openGlVisible = true;
                showOpenGl(sizeMismatch ? "尺寸不匹配" : "等待交付");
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
            showOpenGl(resizing ? "窗口尺寸调整" : sizeMismatch ? "尺寸不匹配" : "等待交付");
            if (resizing && now - lastResize >= RESIZE_SETTLE_NS) {
                useOpenGl(bridge, width, height);
                this.width = width;
                this.height = height;
            }
        } catch (LinkageError | RuntimeException failure) {
            fail(failure);
        }
    }

    public static void beforeInput() { pacing(true); }
    public static void beforeRender() { pacing(false); }

    private static void pacing(boolean input) {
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
        close();
        showOpenGl("交付失败，已回退");
        LOGGER.warn("DXGI frame delivery stopped; restoring OpenGL presentation", failure);
    }

    public void close() {
        if (current == this) current = null;
        if (bridge != 0) {
            destroy(bridge);
            bridge = 0;
        }
        openGlVisible = false;
        if (!failed) showOpenGl("等待交付");
    }

    private static Snapshot openGlSnapshot(String fg) {
        return new Snapshot(0, 0, 0, FG_REQUESTED ? fg : "关", "OpenGL");
    }

    private void showOpenGl(String fg) {
        sampleStart = 0;
        sampleRendered = sampleGenerated = 0;
        if (!stats.backend().equals("OpenGL") || !stats.fg().equals(FG_REQUESTED ? fg : "关")) {
            stats = openGlSnapshot(fg);
        }
    }

    private void record(int result) {
        long now = System.nanoTime();
        if (sampleStart == 0) sampleStart = now;
        int actual = result & 0xff;
        int status = result >>> 16;
        boolean focused = (result & 0x400) != 0;
        boolean fgEnabled = FG_REQUESTED && (result & 0x100) != 0;
        boolean fgValid = focused && fgEnabled && status == 0;
        if (focused) focusedPresents++;
        int generated = fgValid ? Math.max(0, actual - 1) : 0;
        generatedFrames += generated;
        sampleRendered++;
        sampleGenerated += generated;
        long elapsed = now - sampleStart;
        if (elapsed < 500_000_000L) return;
        String fg = !FG_REQUESTED ? "关" : !focused ? "失焦暂停"
                : status != 0 ? "SDK 状态 0x" + Integer.toHexString(status) : !fgEnabled ? "未启用"
                : sampleGenerated > 0 ? "2× 生效" : "2× 未出帧";
        stats = new Snapshot(sampleRendered * 1e9 / elapsed, (sampleRendered + sampleGenerated) * 1e9 / elapsed,
                sampleGenerated * 1e9 / elapsed, fg, "GL → DXGI");
        sampleStart = now;
        sampleRendered = sampleGenerated = 0;
    }

    private static final class Library {
        static {
            System.load(Path.of(System.getProperty("mcvulkanrt.frameDeliveryProbe")).toAbsolutePath().toString());
        }

        static void load() {}
    }

    private static native long open(long hwnd, int width, int height, String sdkPath);
    private static native int deliver(long bridge, int texture, boolean vsync, int depth, int motion, int hudless, float[] constants);
    private static native void beginInput(long bridge);
    private static native void beginRender(long bridge);
    private static native void useOpenGl(long bridge, int resizeWidth, int resizeHeight);
    private static native void destroy(long bridge);
}
