package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;
import static org.junit.jupiter.api.Assertions.*;

final class ProtocolFlightRecorderTest {
    @TempDir Path directory;
    private static RtxptDiagnostics.ProtocolEvent event(long ordinal){return new RtxptDiagnostics.ProtocolEvent(ordinal,1,2,3,4,5,6,7,8,9,10,11,0,12,13);}
    @Test void deduplicatesEventsAndResetsOrdinalForNewToken() throws Exception {
        try(var writer=new ProtocolFlightRecorder(directory)){
            var snapshot=new RtxptDiagnostics.ProtocolSnapshot(9,2,List.of(event(6),event(7)));
            writer.poll(1,()->snapshot,100,0,null);writer.poll(1,()->snapshot,101,0,null);
            writer.poll(2,()->new RtxptDiagnostics.ProtocolSnapshot(10,0,List.of(event(1))),102,0,null);
        }
        var lines=Files.readAllLines(directory.resolve("rtxpt-protocol.csv"));
        assertEquals(4,lines.size());assertTrue(lines.get(1).startsWith("1,100,"));
        assertTrue(lines.get(3).startsWith("2,102,"));assertTrue(lines.get(3).contains(",10,0,1,1,"));
    }
    @Test void recordsStalledHostBeforeFrameReturnsAndBoundsRepeatedFailures() throws Exception {
        RtxptDiagnostics.ProtocolMonitor broken=()->{throw new IllegalStateException("expired token");};
        try(var writer=new ProtocolFlightRecorder(directory)){
            long start=System.nanoTime()-3_000_000_000L;
            writer.poll(4,broken,200,start,Thread.currentThread());
            writer.poll(4,broken,200,start,Thread.currentThread());
            var evidence=Files.readString(directory.resolve("host-stalls.csv"));
            assertTrue(evidence.contains("expired token"));assertTrue(evidence.contains("ProtocolFlightRecorderTest"));
            assertEquals(1,evidence.split("expired token",-1).length-1);
            assertEquals(1,evidence.split("no stable active direct GL draw",-1).length-1);
        }
    }
}
