package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Exercises the real event on a non-graphics JFR recording. */
public final class FrameDeliveryJfrFixture {
    public static void record() {
        if (!FrameDeliveryTiming.isRecording()) throw new AssertionError("DXGI frame timing event disabled");
        var timing = new FrameDeliveryTiming();
        timing.finish(new long[] {41, 1, 1, 0, 1000, 2000, 3000, 0, 4000, 5000, 8000000, 6000});
    }

    public static void enable() {
        System.setProperty("mcvulkanrt.componentTiming", "true");
        ComponentTiming.nameWindow("manual-fixture");
    }
}
