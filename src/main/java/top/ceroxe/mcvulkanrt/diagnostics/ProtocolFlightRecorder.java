package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Cost-writer-thread only: independent of render-thread progress; bounded files and native ring. */
final class ProtocolFlightRecorder implements AutoCloseable {
    private final RotatingCsv protocol,stalls;
    private long session=-1,token=-1,lastOrdinal=-1,lastStall=-1,lastFailureSession=-1;
    ProtocolFlightRecorder(Path directory) throws IOException {
        protocol=new RotatingCsv(directory.resolve("rtxpt-protocol.csv"),8*1024*1024,4);
        stalls=new RotatingCsv(directory.resolve("host-stalls.csv"),1024*1024,4);
        protocol.write("session,host_frame,observed_java_ns,token,overwritten,ordinal,kind,adapter_luid,queue,slot,generation,sequence,revision,ready_target,done_target,observed_completion,flags,error,native_tick_ms,thread,poll_ns,diagnostic_level,first_ordinal,next_ordinal,registration_ordinal,missed_since_registration\n");
        stalls.write("session,host_frame,observed_java_ns,active_frame_ns,detail,java_stack\n");
    }
    void poll(long source,RtxptDiagnostics.ProtocolMonitor monitor,long frame,long started,Thread owner) throws IOException {
        long now=System.nanoTime();
        if(monitor!=null)try {
            long begin=System.nanoTime();var snapshot=monitor.snapshot();long cost=System.nanoTime()-begin;
            if(source!=session||snapshot.token()!=token){session=source;token=snapshot.token();lastOrdinal=-1;}
            for(var e:snapshot.events())if(e.ordinal()>lastOrdinal) {
                protocol.write(source+","+frame+","+now+","+token+","+snapshot.overwritten()+","+e.ordinal()+","+e.kind()+","+e.adapterLuid()+","+e.queue()+","+e.slot()+","+e.generation()+","+e.sequence()+","+e.revision()+","+e.readyTarget()+","+e.doneTarget()+","+e.observedCompletion()+","+e.flags()+","+e.error()+","+e.tickMillis()+","+e.thread()+","+cost+","+e.diagnosticLevel()+","+snapshot.firstOrdinal()+","+snapshot.nextOrdinal()+","+snapshot.registrationOrdinal()+","+snapshot.missedSinceRegistration()+"\n");
                lastOrdinal=e.ordinal();
            }
        }catch(RuntimeException failure) {
            if(lastFailureSession!=source){lastFailureSession=source;stalls.write(source+","+frame+","+now+",0,"+quote("protocol snapshot failed: "+failure)+",\n");}
        }
        if(started!=0&&now-started>=2_000_000_000L&&frame!=lastStall&&owner!=null) {
            lastStall=frame;var info=ManagementFactory.getThreadMXBean().getThreadInfo(owner.threadId(),64);
            stalls.write(source+","+frame+","+now+","+(now-started)+","+quote(GlDrawFlight.snapshot())+","+quote(String.valueOf(info))+"\n");
        }
        protocol.flush();stalls.flush();
    }
    private static String quote(String value){return "\""+value.replace("\"","\"\"")+"\"";}
    @Override public void close() throws IOException {try(protocol){stalls.close();}}
}
