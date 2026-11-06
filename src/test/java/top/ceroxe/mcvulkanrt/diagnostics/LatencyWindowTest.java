package top.ceroxe.mcvulkanrt.diagnostics;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LatencyWindowTest {
    @Test void rollingQuantilesRetainLifetimeStallEvidence() {
        var window=new LatencyWindow(3);
        window.add(2_000_000_000L);window.add(1_000_000);window.add(2_000_000);window.add(3_000_000);
        assertEquals(4,window.count());assertEquals(2_000_000,window.percentile(.5));
        assertEquals(3_000_000,window.percentile(.99));
        assertTrue(window.markdown("submit").contains("|2000.0000|1|1|1|"));
    }
}
