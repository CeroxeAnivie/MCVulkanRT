package top.ceroxe.mcvulkanrt.renderer;

import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

@Tag("native")
class FrameWaitTest {
    @Test void nativeTimerWaitsAndCanBeClosedAndReopened() {
        var first=FrameWait.open();
        assumeTrue(first!=null,"High-resolution Windows waitable timer unavailable");
        try(first) {
            for(int i=0;i<8;i++) assertTrue(first.await(50_000));
        }
        first.close();
        assertFalse(first.await(50_000));
        try(var timer=FrameWait.open()) {
            assertNotNull(timer);
            long[] nativeNs=new long[100],parkNs=new long[100];
            for(int i=0;i<nativeNs.length;i++) {
                long start=System.nanoTime();assertTrue(timer.await(50_000));nativeNs[i]=System.nanoTime()-start;
                start=System.nanoTime();LockSupport.parkNanos(50_000);parkNs[i]=System.nanoTime()-start;
            }
            Arrays.sort(nativeNs);Arrays.sort(parkNs);
            assertTrue(nativeNs[0]>=50_000,"A timer must not silently omit the requested wait");
            // Performance is reported, not asserted against machine scheduling/load.
            System.out.printf("MC_FRAME_WAIT_PROBE: nativeP50=%.3fms nativeP95=%.3fms parkP50=%.3fms parkP95=%.3fms%n",
                    nativeNs[50]/1e6,nativeNs[95]/1e6,parkNs[50]/1e6,parkNs[95]/1e6);
        }
    }
}
