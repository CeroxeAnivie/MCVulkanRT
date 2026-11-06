package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Independent bounded v5 CPU evidence, including initialization and calls still in flight. */
final class NativeFlightRecorder implements AutoCloseable {
    private final RotatingCsv events,slowEvents,status;
    private final SlowFrameCsv slowGroups;
    private long session=-1,generation=-1,ordinal=-1,failureSession=-1;
    NativeFlightRecorder(Path directory) throws IOException {
        this(directory,8*1024*1024,4);
    }
    NativeFlightRecorder(Path directory,long rollingLimit,int rollingSegments) throws IOException {
        events=new RotatingCsv(directory.resolve("rtxpt-flight-cpu.csv"),rollingLimit,rollingSegments);
        slowEvents=new RotatingCsv(directory.resolve("rtxpt-flight-slow-cpu.csv"),32*1024*1024,8);
        status=new RotatingCsv(directory.resolve("rtxpt-flight-status.csv"),1024*1024,4);
        slowGroups=new SlowFrameCsv(directory.resolve("rtxpt-flight-slow-groups.csv"));
        String header="session,host_frame,observed_java_ns,generation,source,ordinal,sequence,revision,stage,scope_id,parent_scope_id,thread,start_native_ns,wall_inclusive_ns,thread_cpu_ns,resource_identity,resource_generation,reason,bytes,attempt,diagnostic_level,flags,root_scope_id,native_frame_scope_id,trigger_id,trigger_root_scope_id\n";
        events.write(header);
        slowEvents.write(header);
        status.write("session,host_frame,observed_java_ns,generation,first_ordinal,next_ordinal,registration_ordinal,missed_since_registration,overwritten,active_scopes,dropped_active,poll_ns,error,overwritten_slow_groups,missed_slow_groups\n");
    }
    void poll(long source,RtxptDiagnostics.Monitor monitor,long frame) throws IOException {
        if(monitor==null)return;
        long now=System.nanoTime(),begin=now;
        try {
            var snapshot=monitor.snapshot();long elapsed=System.nanoTime()-begin;
            if(session!=source||generation!=snapshot.generation()){
                session=source;generation=snapshot.generation();ordinal=-1;
            }
            for(var e:snapshot.events())if(e.ordinal()>ordinal){write(source,frame,now,"completed",e);ordinal=e.ordinal();}
            slowGroups.write(source,frame,snapshot,(e,trigger,root)->write(slowEvents,source,frame,now,"slow-frame",e,trigger,root));
            for(var e:snapshot.activeScopes())write(source,frame,now,"incomplete",e);
            status.write(source+","+frame+","+now+","+generation+","+snapshot.firstEventOrdinal()+","+snapshot.nextEventOrdinal()+","+snapshot.registrationOrdinal()+","+snapshot.missedSinceRegistration()+","+snapshot.overwrittenEvents()+","+snapshot.activeScopes().size()+","+snapshot.droppedActiveScopes()+","+elapsed+",,"+snapshot.overwrittenSlowFrameGroups()+","+snapshot.missedSlowFrameGroups()+"\n");
        }catch(RuntimeException failure){
            if(failureSession!=source){
                failureSession=source;
                status.write(source+","+frame+","+now+",0,0,0,0,0,0,0,0,"+(System.nanoTime()-begin)+",\""+failure.toString().replace("\"","\"\"")+"\",0,0\n");
            }
        }
        events.flush();slowEvents.flush();slowGroups.flush();status.flush();
    }
    private void write(long source,long frame,long now,String state,RtxptDiagnostics.CpuEvent e)throws IOException{
        write(events,source,frame,now,state,e);
    }
    private void write(RotatingCsv target,long source,long frame,long now,String state,RtxptDiagnostics.CpuEvent e)throws IOException{
        write(target,source,frame,now,state,e,0,0);
    }
    private void write(RotatingCsv target,long source,long frame,long now,String state,RtxptDiagnostics.CpuEvent e,long trigger,long root)throws IOException{
        target.write(source+","+frame+","+now+","+generation+","+state+","+e.ordinal()+","+e.sequence()+","+e.revision()+","+e.stage()+","+e.scopeId()+","+e.parentScopeId()+","+e.thread()+","+e.startNanos()+","+e.inclusiveNanos()+","+e.threadCpuNanos()+","+Long.toUnsignedString(e.resourceIdentity())+","+e.resourceGeneration()+","+e.reason()+","+e.bytes()+","+e.attempt()+","+e.diagnosticLevel()+","+e.flags()+","+e.rootScopeId()+","+e.nativeFrameScopeId()+","+trigger+","+root+"\n");
    }
    @Override public void close()throws IOException{
        IOException failure=null;
        for(var file:new RotatingCsv[]{events,slowEvents,status})try{file.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        try{slowGroups.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        if(failure!=null)throw failure;
    }
}
