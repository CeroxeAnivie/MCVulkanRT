package top.ceroxe.mcvulkanrt.diagnostics;

import java.io.IOException;
import java.nio.file.Path;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Writer-owned group cursor. A slow group's identity does not depend on polling frequency. */
final class SlowFrameCsv implements AutoCloseable {
    @FunctionalInterface interface EventWriter {
        void write(RtxptDiagnostics.CpuEvent event, long trigger, long root) throws IOException;
    }
    private final RotatingCsv groups;
    private long session=-1,generation=-1,trigger=-1,legacyTriggers=-1;
    private boolean grouped;
    SlowFrameCsv(Path path) throws IOException {
        groups=new RotatingCsv(path,1024*1024,4);
        groups.write("session,poll,generation,trigger_id,sequence,revision,root_scope_id,trigger_stage,flags,expected_events,retained_events,dropped_events,complete,overwritten_groups,missed_groups,legacy\n");
    }
    void write(long source,long poll,RtxptDiagnostics.Snapshot snapshot,EventWriter output) throws IOException {
        if(session!=source||generation!=snapshot.generation()) {
            session=source;generation=snapshot.generation();trigger=legacyTriggers=-1;grouped=false;
        }
        for(var group:snapshot.slowFrameGroups()) {
            grouped=true;
            if(group.triggerOrdinal()<=trigger)continue;
            // Write evidence before advancing the cursor; an I/O failure must not acknowledge it.
            for(var event:group.events())output.write(event,group.triggerOrdinal(),group.rootScopeId());
            groups.write(source+","+poll+","+generation+","+group.triggerOrdinal()+","+group.sequence()+","+group.revision()+","+group.rootScopeId()+","+group.triggerStage()+","+group.flags()+","+group.expectedEvents()+","+group.retainedEvents()+","+group.droppedEvents()+","+group.complete()+","+snapshot.overwrittenSlowFrameGroups()+","+snapshot.missedSlowFrameGroups()+",false\n");
            trigger=group.triggerOrdinal();
        }
        // Old providers have only lastSlowFrame. Preserve it, but never claim group completeness.
        if(!grouped&&snapshot.slowFrameGroups().isEmpty()&&snapshot.slowFrameTriggers()!=legacyTriggers) {
            for(var event:snapshot.lastSlowFrame())output.write(event,0,0);
        }
        legacyTriggers=snapshot.slowFrameTriggers();
    }
    void flush() throws IOException {groups.flush();}
    @Override public void close() throws IOException {groups.close();}
}
