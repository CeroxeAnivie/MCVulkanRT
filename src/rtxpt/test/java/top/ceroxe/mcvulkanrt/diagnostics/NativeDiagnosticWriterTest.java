package top.ceroxe.mcvulkanrt.diagnostics;

import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;
import static org.junit.jupiter.api.Assertions.*;

final class NativeDiagnosticWriterTest {
    @TempDir Path directory;
    @Test void overlappingSnapshotsCountEventsOnceAndSessionRestartRetainsNewEvents() throws Exception {
        var event=new RtxptDiagnostics.CpuEvent(1,2,3,4,RtxptDiagnostics.Stage.TASK_WAIT,10,20,20,1,1,0,0);
        var distribution=new RtxptDiagnostics.Distribution(0,0,0,0,0,0,0,0);
        var snapshot=new RtxptDiagnostics.Snapshot(0,List.of(event),distribution,0,0,List.of());
        var scope=new RtxptDiagnostics.GpuScope(1,"graphics",1,0,"Frame",1.5,10,20,1000,1,2);
        var gpu=new RtxptDiagnostics.GpuSnapshot(0,0,0,16,true,List.of(scope));
        try(var writer=new NativeDiagnosticWriter(directory)) {
            writer.write(1,snapshot,gpu);writer.write(1,snapshot,gpu);writer.write(2,snapshot,gpu);
        }
        var cpuRows=Files.readAllLines(directory.resolve("rtxpt-native-cpu.csv"));
        var gpuRows=Files.readAllLines(directory.resolve("rtxpt-native-gpu.csv"));
        assertEquals(3,cpuRows.size());assertEquals(3,gpuRows.size());
        assertTrue(cpuRows.get(1).startsWith("1,1,rolling,"));
        assertTrue(cpuRows.get(2).startsWith("2,3,rolling,"));
        assertEquals(4,Files.readAllLines(directory.resolve("rtxpt-native-status.csv")).size());
    }
}
