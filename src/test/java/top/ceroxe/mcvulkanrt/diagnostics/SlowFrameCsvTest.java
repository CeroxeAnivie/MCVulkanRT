package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;
import static org.junit.jupiter.api.Assertions.*;

final class SlowFrameCsvTest {
    @TempDir Path directory;
    private static RtxptDiagnostics.CpuEvent event(long sequence,long root) {
        return new RtxptDiagnostics.CpuEvent(sequence,sequence,0,88,RtxptDiagnostics.Stage.SUBMIT,
                10,60_000_000,60_000_000,1,1,0,0,root,0,0,0,-1,-1);
    }
    private static RtxptDiagnostics.Snapshot snapshot(long generation,RtxptDiagnostics.SlowFrameGroup... groups) {
        return new RtxptDiagnostics.Snapshot(0,List.of(),new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0),
                7,0,List.of(),List.of(),0,List.of(),0,generation,Optional.of(RtxptDiagnostics.Level.DEEP),
                1,1,1,0,List.of(groups),2,1);
    }
    private static RtxptDiagnostics.SlowFrameGroup group(long trigger,long sequence,long root,boolean truncated) {
        return new RtxptDiagnostics.SlowFrameGroup(trigger,sequence,sequence,root,RtxptDiagnostics.Stage.SUBMIT,
                truncated?RtxptDiagnostics.FLAG_TRUNCATED:0,truncated?2:1,1,truncated?1:0,List.of(event(sequence,root)));
    }
    @Test void preservesEveryGroupBetweenPollsAndTracksTruncationAndSessionReset()throws Exception {
        var path=directory.resolve("groups.csv");var seen=new ArrayList<Long>();
        try(var writer=new SlowFrameCsv(path)) {
            var first=snapshot(1,group(3,20,300,false),group(4,21,400,true));
            writer.write(2,100,first,(event,trigger,root)->seen.add(trigger));
            writer.write(2,101,first,(event,trigger,root)->seen.add(trigger));
            writer.write(2,102,snapshot(1,group(4,21,400,true),group(7,25,700,false)),(event,trigger,root)->seen.add(trigger));
            writer.write(3,103,snapshot(1,group(3,20,300,false)),(event,trigger,root)->seen.add(trigger));
        }
        assertEquals(List.of(3L,4L,7L,3L),seen);
        var rows=Files.readAllLines(path);assertEquals(5,rows.size());
        assertTrue(rows.get(1).contains(",1,1,0,true,2,1,false"));
        assertTrue(rows.get(2).contains(",2,1,1,false,2,1,false"));
    }
}
