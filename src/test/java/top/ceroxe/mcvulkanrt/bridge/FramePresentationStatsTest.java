package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FramePresentationStatsTest {
    private static final int READY = 0x500;

    @Test void countsActualPresentsIncludingZero() {
        var meter = new FramePresentationStats("等待交付");
        meter.record(READY, 0);
        meter.record(READY, 500_000_000L);
        assertTrue(meter.snapshot().sampled());
        assertEquals(0.0, meter.snapshot().presentFps());
        assertEquals(2.0, meter.snapshot().renderFps());
        assertFalse(meter.snapshot().generating());

        meter.record(READY | 1, 750_000_000L);
        assertFalse(meter.snapshot().generating());
        meter.record(READY | 2, 1_000_000_000L);
        assertTrue(meter.snapshot().generating());
        assertEquals(6.0, meter.snapshot().presentFps());
        assertEquals(4.0, meter.snapshot().renderFps());
        assertEquals(2.0, meter.snapshot().generatedFps());
        assertEquals(1L, meter.totals().generatedFrames());
        meter.record(READY | 1, 1_010_000_000L);
        assertFalse(meter.snapshot().generating());
    }

    @Test void invalidDeliveryAndOpenGlClearActivityAndRateWindow() {
        for (int invalid : new int[] {0x100, 0x400, READY | (2 << 16)}) {
            var meter = new FramePresentationStats("等待交付");
            meter.record(READY | 1, 0);
            meter.record(READY | 2, 500_000_000L);
            meter.record(invalid | 2, 510_000_000L);
            assertFalse(meter.snapshot().generating());
            assertFalse(meter.snapshot().sampled());
            assertEquals(1L, meter.totals().generatedFrames());

            meter.record(READY | 2, 520_000_000L);
            assertTrue(meter.snapshot().generating());
            meter.openGl("窗口尺寸调整");
            assertFalse(meter.snapshot().sampled());
            assertFalse(meter.snapshot().generating());
            assertEquals("OpenGL", meter.snapshot().backend());
            meter.record(READY | 1, 3_000_000_000L);
            assertFalse(meter.snapshot().sampled());
            assertFalse(meter.snapshot().generating());
            assertEquals(2L, meter.totals().generatedFrames());
        }
    }
}
