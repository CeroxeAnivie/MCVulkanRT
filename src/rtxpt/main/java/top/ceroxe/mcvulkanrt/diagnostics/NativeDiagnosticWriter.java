package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Writer-thread-only export of bounded native snapshots. Native clocks are kept separate. */
final class NativeDiagnosticWriter implements AutoCloseable {
    private final RotatingCsv cpu, gpu, status;
    private Set<RtxptDiagnostics.CpuEvent> previousCpu = Set.of();
    private Set<RtxptDiagnostics.GpuScope> previousGpu = Set.of();
    private long session = -1, slowTriggers = -1, poll;

    NativeDiagnosticWriter(Path directory) throws IOException {
        cpu = csv(directory.resolve("rtxpt-native-cpu.csv"));
        gpu = csv(directory.resolve("rtxpt-native-gpu.csv"));
        status = csv(directory.resolve("rtxpt-native-status.csv"));
        cpu.write("session,poll,source,sequence,revision,batch,thread,stage,start_native_ns,inclusive_ns,self_ns,items,tasks,parent,flags\n");
        gpu.write("session,poll,native_frame,queue,event,parent,name,inclusive_ms,begin_tick,end_tick,frequency,sequence,revision\n");
        status.write("session,poll,overwritten_cpu_events,slow_triggers,overwritten_slow_events,retained_frames,p50_ns,p95_ns,p99_ns,max_ns,over50ms,over100ms,over1s,gpu_enabled,gpu_interval,gpu_pending,gpu_dropped,gpu_overwritten\n");
    }
    private static RotatingCsv csv(Path path) throws IOException {
        return new RotatingCsv(path,Math.clamp(Long.getLong("mcvulkanrt.costCsvMiB",8),1,64)*1024*1024,
                Math.clamp(Integer.getInteger("mcvulkanrt.costCsvSegments",4),1,16));
    }
    void write(long currentSession,RtxptDiagnostics.Snapshot snapshot,RtxptDiagnostics.GpuSnapshot commands) throws IOException {
        if(session!=currentSession) {
            session=currentSession;previousCpu=Set.of();previousGpu=Set.of();slowTriggers=-1;
        }
        poll++;
        for(var event:snapshot.events()) if(!previousCpu.contains(event)) writeCpu("rolling",event);
        previousCpu=new HashSet<>(snapshot.events());
        if(slowTriggers!=snapshot.slowFrameTriggers()) {
            for(var event:snapshot.lastSlowFrame()) writeCpu("slow",event);
            slowTriggers=snapshot.slowFrameTriggers();
        }
        for(var scope:commands.scopes()) if(!previousGpu.contains(scope))
            gpu.write(session+","+poll+","+scope.nativeFrame()+","+scope.queue()+","+scope.event()+","+scope.parent()+","+scope.name()+","+scope.inclusiveMillis()+","+scope.beginTick()+","+scope.endTick()+","+scope.frequency()+","+scope.sequence()+","+scope.revision()+"\n");
        previousGpu=new HashSet<>(commands.scopes());
        var f=snapshot.frames();
        status.write(session+","+poll+","+snapshot.overwrittenEvents()+","+snapshot.slowFrameTriggers()+","+snapshot.overwrittenSlowFrameEvents()+","+f.samples()+","+f.p50Nanos()+","+f.p95Nanos()+","+f.p99Nanos()+","+f.maximumNanos()+","+f.over50Millis()+","+f.over100Millis()+","+f.over1Second()+","+commands.enabled()+","+commands.sampleInterval()+","+commands.pendingQueries()+","+commands.droppedQueries()+","+commands.overwrittenScopes()+"\n");
    }
    private void writeCpu(String source,RtxptDiagnostics.CpuEvent e) throws IOException {
        cpu.write(session+","+poll+","+source+","+e.sequence()+","+e.revision()+","+e.batch()+","+e.thread()+","+e.stage()+","+e.startNanos()+","+e.inclusiveNanos()+","+e.selfNanos()+","+e.items()+","+e.tasks()+","+e.parent()+","+e.flags()+"\n");
    }
    void flush() throws IOException { cpu.flush();gpu.flush();status.flush(); }
    @Override public void close() throws IOException {
        try { cpu.close(); } finally { try { gpu.close(); } finally { status.close(); } }
    }
}
