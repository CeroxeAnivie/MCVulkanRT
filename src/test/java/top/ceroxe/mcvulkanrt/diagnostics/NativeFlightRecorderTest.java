package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;
import static org.junit.jupiter.api.Assertions.*;

final class NativeFlightRecorderTest {
    @TempDir Path directory;
    @Test void pollsIncrementalEventsAndReportsSubmissionLoss()throws Exception{
        var snapshot=new RtxptDiagnostics.Snapshot(0,List.of(),new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0),
                0,0,List.of(),List.of(),0,List.of(),0,7,Optional.of(RtxptDiagnostics.Level.DEEP),1,1,1,0);
        RtxptDiagnostics.Monitor monitor=new RtxptDiagnostics.Monitor(){
            @Override public RtxptDiagnostics.Snapshot snapshot(){throw new AssertionError("Historical snapshot used");}
            @Override public RtxptDiagnostics.Snapshot poll(){return snapshot;}
            @Override public long missedSubmissions(){return 3;}
        };
        try(var writer=new NativeFlightRecorder(directory)){writer.poll(1,monitor,10);}
        var lines=Files.readAllLines(directory.resolve("rtxpt-flight-status.csv"));
        assertTrue(lines.get(0).endsWith(",missed_submissions"));
        assertTrue(lines.get(1).endsWith(",3"));
        assertEquals(lines.get(0).split(",",-1).length,lines.get(1).split(",",-1).length);
    }
    @Test void capturesActiveNativeCallBeforeOwnerReturnsAndPreservesUnsignedIdentity()throws Exception{
        var active=new RtxptDiagnostics.CpuEvent(3,4,0,88,RtxptDiagnostics.Stage.BLAS_ALLOCATE,
                10,20,20,1,1,0,RtxptDiagnostics.FLAG_ACTIVE,5,0,0,0,-1,-1,-1L,4,2,4096,3,1,0);
        var snapshot=new RtxptDiagnostics.Snapshot(8,List.of(),new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0),
                0,0,List.of(),List.of(active),0,List.of(),0,7,Optional.of(RtxptDiagnostics.Level.SUMMARY),9,9,2,7);
        try(var writer=new NativeFlightRecorder(directory)){
            writer.poll(1,()->snapshot,100);
            var csv=Files.readString(directory.resolve("rtxpt-flight-cpu.csv"));
            assertTrue(csv.contains("incomplete"));assertTrue(csv.contains("BLAS_ALLOCATE"));
            assertTrue(csv.contains("18446744073709551615"));
            assertTrue(Files.readString(directory.resolve("rtxpt-flight-status.csv")).contains(",9,9,2,7,8,1,0,"));
        }
    }
    @Test void boundsRepeatedExpiredMonitorFailures()throws Exception{
        RtxptDiagnostics.Monitor broken=()->{throw new IllegalStateException("expired token");};
        try(var writer=new NativeFlightRecorder(directory)){
            writer.poll(2,broken,1);writer.poll(2,broken,2);
        }
        assertEquals(1,Files.readString(directory.resolve("rtxpt-flight-status.csv")).split("expired token",-1).length-1);
    }
    @Test void retainsLatestSlowFrameScopesAfterTheRegularRingOverwritesThem()throws Exception{
        var slow=new RtxptDiagnostics.CpuEvent(36,4,0,88,RtxptDiagnostics.Stage.RESOURCE_STAGING,
                10,50_000_000,49_000_000,1,1,0,0,55,0,0,0,-1,-1);
        var snapshot=new RtxptDiagnostics.Snapshot(8192,List.of(),
                new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0),1,0,List.of(slow),
                List.of(),0,List.of(),0,7,Optional.of(RtxptDiagnostics.Level.DEEP),9000,17192,2,8192);
        try(var writer=new NativeFlightRecorder(directory)){
            writer.poll(3,()->snapshot,100);
            writer.poll(3,()->snapshot,101);
        }
        var rows=Files.readString(directory.resolve("rtxpt-flight-slow-cpu.csv"));
        assertEquals(1,rows.split("slow-frame",-1).length-1);
        assertTrue(rows.contains(",36,4,RESOURCE_STAGING,"));
        assertTrue(rows.contains(",55,0,"));
        assertFalse(Files.readString(directory.resolve("rtxpt-flight-cpu.csv")).contains("slow-frame"));
    }
    @Test void rollingFileRotationCannotEvictRetainedSlowFrameScopes()throws Exception{
        var slow=new RtxptDiagnostics.CpuEvent(342,95,0,88,RtxptDiagnostics.Stage.RESOURCE_STAGING,
                10,88_000_000,87_000_000,1,1,0,0,55,0,0,0,-1,-1);
        try(var writer=new NativeFlightRecorder(directory,400,1)){
            for(int sequence=342;sequence<400;sequence++){
                var event=new RtxptDiagnostics.CpuEvent(sequence,95,0,88,RtxptDiagnostics.Stage.FRAME,
                        10,1_000_000,1_000_000,1,1,0,0,sequence,0,0,0,-1,-1,0,0,0,0,0,2,sequence);
                var snapshot=new RtxptDiagnostics.Snapshot(0,List.of(event),
                        new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0),1,0,List.of(slow),
                        List.of(),0,List.of(),0,7,Optional.of(RtxptDiagnostics.Level.DEEP),sequence,sequence+1,342,0);
                writer.poll(2,()->snapshot,sequence);
            }
        }
        var slowRows=Files.readString(directory.resolve("rtxpt-flight-slow-cpu.csv"));
        assertEquals(1,slowRows.split("slow-frame",-1).length-1);
        assertTrue(slowRows.contains(",342,95,RESOURCE_STAGING,"));
        var rollingRows=Files.readString(directory.resolve("rtxpt-flight-cpu.csv"));
        assertTrue(rollingRows.contains(",399,95,FRAME,"));
        assertFalse(rollingRows.contains(",342,95,FRAME,"));
    }
}
