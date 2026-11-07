package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Independent bounded v5 CPU evidence, including initialization and calls still in flight. */
final class NativeFlightRecorder implements AutoCloseable {
    private final RotatingCsv events,slowEvents,status;
    private final SlowFrameCsv slowGroups;
    private long session=-1,generation=-1,ordinal=-1,failureSession=-1;
    private final StringBuilder row=new StringBuilder(768);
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
        status.write("session,host_frame,observed_java_ns,generation,first_ordinal,next_ordinal,registration_ordinal,missed_since_registration,overwritten,active_scopes,dropped_active,poll_ns,error,overwritten_slow_groups,missed_slow_groups,missed_submissions\n");
    }
    void poll(long source,RtxptDiagnostics.Monitor monitor,long frame) throws IOException {
        if(monitor==null)return;
        long now=System.nanoTime(),begin=now;
        try {
            var snapshot=monitor.poll();long elapsed=System.nanoTime()-begin;
            if(session!=source||generation!=snapshot.generation()){
                session=source;generation=snapshot.generation();ordinal=-1;
            }
            for(var e:snapshot.events())if(e.ordinal()>ordinal){write(source,frame,now,"completed",e);ordinal=e.ordinal();}
            slowGroups.write(source,frame,snapshot,(e,trigger,root)->write(slowEvents,source,frame,now,"slow-frame",e,trigger,root));
            for(var e:snapshot.activeScopes())write(source,frame,now,"incomplete",e);
            status.write(source+","+frame+","+now+","+generation+","+snapshot.firstEventOrdinal()+","+snapshot.nextEventOrdinal()+","+snapshot.registrationOrdinal()+","+snapshot.missedSinceRegistration()+","+snapshot.overwrittenEvents()+","+snapshot.activeScopes().size()+","+snapshot.droppedActiveScopes()+","+elapsed+",,"+snapshot.overwrittenSlowFrameGroups()+","+snapshot.missedSlowFrameGroups()+","+monitor.missedSubmissions()+"\n");
        }catch(RuntimeException failure){
            if(failureSession!=source){
                failureSession=source;
                status.write(source+","+frame+","+now+",0,0,0,0,0,0,0,0,"+(System.nanoTime()-begin)+",\""+failure.toString().replace("\"","\"\"")+"\",0,0,-1\n");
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
        row.setLength(0);
        row.append(source).append(',').append(frame).append(',').append(now).append(',').append(generation).append(',').append(state)
            .append(',').append(e.ordinal()).append(',').append(e.sequence()).append(',').append(e.revision()).append(',').append(e.stage())
            .append(',').append(e.scopeId()).append(',').append(e.parentScopeId()).append(',').append(e.thread()).append(',').append(e.startNanos())
            .append(',').append(e.inclusiveNanos()).append(',').append(e.threadCpuNanos()).append(',').append(Long.toUnsignedString(e.resourceIdentity()))
            .append(',').append(e.resourceGeneration()).append(',').append(e.reason()).append(',').append(e.bytes()).append(',').append(e.attempt())
            .append(',').append(e.diagnosticLevel()).append(',').append(e.flags()).append(',').append(e.rootScopeId()).append(',').append(e.nativeFrameScopeId())
            .append(',').append(trigger).append(',').append(root).append('\n');
        target.write(row);
    }
    @Override public void close()throws IOException{
        IOException failure=null;
        for(var file:new RotatingCsv[]{events,slowEvents,status})try{file.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        try{slowGroups.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        if(failure!=null)throw failure;
    }
}
