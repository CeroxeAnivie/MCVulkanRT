package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe.Snapshot;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe.Totals;

/** One native delivery result follows each DXGI Present and Streamline state query. */
final class FramePresentationStats {
    private static final int FG_ENABLED = 0x100, FOCUSED = 0x400;
    private static final long SAMPLE_NANOS = 500_000_000L;
    private static final String DXGI = "GL → DXGI";

    private enum Mode {
        READY("等待生成帧"), BACKGROUND("失焦暂停"), INELIGIBLE("当前画面未启用"), SDK_ERROR("SDK 暂不可用");
        final String label;
        Mode(String label) { this.label = label; }
    }

    private Mode mode;
    private long sampleStart, focusedPresents, generatedFrames;
    private int rendered, presented, generated;
    private volatile Snapshot snapshot;

    FramePresentationStats(String initialStatus) { openGl(initialStatus); }

    Snapshot snapshot() { return snapshot; }
    String state() {
        if (snapshot.generating()) return "generating";
        if (mode == null) return "waiting";
        return switch (mode) {
            case READY -> "ready";
            case BACKGROUND -> "background";
            case INELIGIBLE -> "ineligible";
            case SDK_ERROR -> "sdkError";
        };
    }
    Totals totals() { return new Totals(focusedPresents, generatedFrames); }

    void openGl(String reason) {
        if (mode == null && snapshot != null && snapshot.fg().equals(reason)) return;
        mode = null;
        snapshot = new Snapshot(0, 0, 0, false, false, reason, "OpenGL");
    }

    void record(int result, long now) {
        boolean focused = (result & FOCUSED) != 0;
        Mode next = !focused ? Mode.BACKGROUND : (result >>> 16) != 0 ? Mode.SDK_ERROR
                : (result & FG_ENABLED) == 0 ? Mode.INELIGIBLE : Mode.READY;
        int actual = result & 0xff;
        int extra = next == Mode.READY ? Math.max(0, actual - 1) : 0;
        if (focused) focusedPresents++;
        generatedFrames += extra;
        boolean generating = extra > 0;
        String label = generating ? "2× 插帧中" : next.label;

        if (mode != next) {
            // Use this first presentation as the interval boundary. Its preceding frame time is unknown.
            mode = next;
            sampleStart = now;
            rendered = presented = generated = 0;
            snapshot = new Snapshot(0, 0, 0, false, generating, label, DXGI);
            return;
        }

        rendered++;
        presented += actual;
        generated += extra;
        long elapsed = now - sampleStart;
        if (elapsed >= SAMPLE_NANOS) {
            double perSecond = 1e9 / elapsed;
            snapshot = new Snapshot(rendered * perSecond, presented * perSecond, generated * perSecond,
                    true, generating, label, DXGI);
            sampleStart = now;
            rendered = presented = generated = 0;
        } else if (snapshot.generating() != generating) {
            snapshot = new Snapshot(snapshot.renderFps(), snapshot.presentFps(), snapshot.generatedFps(),
                    snapshot.sampled(), generating, label, DXGI);
        }
    }
}
